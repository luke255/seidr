package eu.bradshaw.seidr.data

import android.util.Log
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.connect.Forgotten
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.isNotFound
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.DownloadState
import eu.bradshaw.seidr.data.db.Pools
import eu.bradshaw.seidr.playback.QueueStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What `PlaybackService` does around a switch, while it's running. Main thread. */
interface PlaybackHandover {
    /** Something is playing (here, or on a device this one controls). */
    val playing: Boolean
    /** Pauses what plays here. What another device plays carries on. */
    fun hush()
    /** Saves the queue for the account it's for, lets go of other devices, and goes quiet. */
    fun park()
    /** Brings back the queue of the account now in use, paused. */
    fun resume()
}

/**
 * Who is using the app: the accounts signed in on this device
 * (`Settings.profiles`), switching between them, and when to ask.
 *
 * A switch puts everything of one person's away before anything of the next
 * one's loads: the queue, the library, live events, and the login itself, in
 * that order and in one go on the main thread. Work already under way finishes
 * as the login it began with (`SubsonicClient`) or is dropped (`Library`).
 */
class Accounts(private val graph: Graph) {
    private val settings get() = graph.settings
    private val tv = eu.bradshaw.seidr.ui.isTv(graph.app)
    val locks = Locks(graph.app)

    /** Set by `PlaybackService` while it runs. */
    @Volatile var playback: PlaybackHandover? = null

    /**
     * Asking who's listening. [canCancel]: Back leaves things as they were (the
     * Switch account button), rather than leaving the app. [unlock]: go straight
     * to this account's lock.
     */
    data class Asking(val canCancel: Boolean, val unlock: String? = null)

    private val _asking = MutableStateFlow<Asking?>(null)
    /** The account picker is up; nothing of anyone's shows behind it. */
    val asking: StateFlow<Asking?> = _asking.asStateFlow()

    /** Someone chose + on the picker: nobody is in use, and Login shows. */
    private var adding = false

    // --- When to ask -----------------------------------------------------------

    /** Whether opening the app asks who it is, rather than carrying on as the last person: TVs do, unless changed. */
    fun asks(choice: Boolean? = settings.askWho.value) = choice ?: tv

    private var awayAt: Long? = null

    fun leaving() { awayAt = android.os.SystemClock.elapsedRealtime() }

    /** Left with no playing in the background: whoever was here is done, so it's quiet, and asks again. */
    private var done = false

    /** The app's off screen, and it isn't only the screensaver. Main thread. */
    fun left() {
        if (settings.playsInBackground.value) return
        playback?.hush()
        done = true
    }

    /** The app came to the front: for the first time, or after a while away, it may need to ask. */
    fun opening() {
        val away = awayAt?.let { android.os.SystemClock.elapsedRealtime() - it }
        val wasDone = done.also { done = false }
        // Another device's music is what's here, whatever was up when they left ([askMeanwhile]).
        if (graph.guest.value != null) _asking.value = null
        if (_asking.value != null || graph.guest.value != null || (away != null && away < AWAY_MS && !wasDone)) return
        val all = settings.profiles.value
        val p = settings.active.value
        when {
            all.isEmpty() -> {}
            p == null -> guestGone()
            locks.of(p.id) != null -> _asking.value = Asking(canCancel = false, unlock = if (asks() && all.size > 1) null else p.id)
            // Someone's in the middle of something: whoever opened the app is them.
            playback?.playing == true -> {}
            asks() && all.size > 1 -> _asking.value = Asking(canCancel = false)
        }
    }

    /** The Switch account button. */
    fun ask() { _asking.value = Asking(canCancel = true) }

    /** Back from another device's music playing here: who's listening? It plays on until someone says. Main thread. */
    fun askMeanwhile() { if (graph.guest.value != null && settings.profiles.value.isNotEmpty()) _asking.value = Asking(canCancel = false) }

    /** And back to it. */
    fun backToGuest() { if (graph.guest.value != null) _asking.value = null }

    fun cancelAsking() { if (_asking.value?.canCancel == true) _asking.value = null }

    /** [p] was picked (and unlocked). Main thread. */
    fun pick(p: Profile) {
        switchTo(p)
        _asking.value = null
    }

    /** + on the picker: Login, with everyone still signed in. Main thread. */
    fun add() {
        adding = true
        switchTo(null)
        _asking.value = null
    }

    /** Back from Login to the picker, if there's anyone on it. */
    fun stopAdding(): Boolean {
        if (settings.profiles.value.isEmpty()) return false
        adding = false
        _asking.value = Asking(canCancel = false)
        return true
    }

    /**
     * Someone's music is about to play here with the login it came with, which takes nobody
     * being in use: whoever was is put away, queue and all. Main thread.
     */
    fun makeWay() {
        if (settings.active.value != null) switchTo(null)
        adding = false
        _asking.value = null
    }

    /** It's over: whoever wants the device next says who they are. Main thread. */
    fun guestGone() {
        if (settings.active.value == null && settings.profiles.value.isNotEmpty() && !adding) _asking.value = Asking(canCancel = false)
    }

    // --- A forgotten code --------------------------------------------------------

    /** The server's playlists as [p] sees them, or as last seen: they say whose each device is ([DeviceKeys]). */
    suspend fun listing(p: Profile): List<Playlist> = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(LISTING_MS) { graph.client.strictFor(p.config).getPlaylists().ok().playlists?.playlist.orEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: graph.client.seenPlaylists(p.config)
    }

    /** Whether whoever's using this device may take a lock off on another. Main thread. */
    fun mayAllow(): LockReset.May =
        LockReset.mayAllow(settings.active.value, asking = _asking.value != null, anyones = LockReset.anyones(asksByItself = tv, settings.askWho.value))

    /**
     * Whether [pass] is [p]'s password: the one kept here or, if it's since changed, what the server says. Null: it couldn't
     * be asked. Wrong ones count under [tries], and add up to a wait.
     */
    suspend fun isPassword(p: Profile, pass: String, tries: String): Boolean? {
        if (locks.waitUntil(tries) != null) return false
        val ok = pass == p.password || (Account.accepted(graph, graph.app, p.config.copy(password = pass)) ?: return null)
        if (ok) locks.forgive(tries) else locks.wrong(tries)
        return ok
    }

    /** Another device has taken the lock off for [f], if that's still being waited for. Main thread. */
    fun takeLockOff(f: Forgotten): Boolean {
        if (graph.connect.forgotten !== f) return false
        locks.remove(f.profile.id)
        f.takenOff()
        return true
    }

    // --- Switching ---------------------------------------------------------------

    /** Puts [p] in use; null for nobody. Main thread. */
    fun switchTo(p: Profile?) {
        val now = settings.active.value
        if (p != null && p.id == now?.id && p.config == now.config) return
        leave()
        settings.activate(p)
        if (p != null) arrive()
    }

    private fun leave() {
        playback?.park()
        graph.live.reset()
        if (settings.active.value != null) graph.listening.leave()
        graph.library.clear()
        graph.bad.clear()
        graph.listening.clear()
    }

    private fun arrive() {
        val p = settings.active.value ?: return
        adding = false
        // The last one's server may have been out of reach; this one's hasn't been tried.
        graph.status.reportSuccess()
        graph.kids.loginChanged()
        graph.lyricsOffsets.ownerChanged()
        graph.playlistPictures.loginChanged()
        graph.folderStore.loginChanged()
        graph.smart.loginChanged()
        playback?.resume()
        graph.sync.schedulePeriodic()
        graph.live.start()
        graph.connect.startDiscovery() // held back while signed out
        // On the app scope: the screen that asked for this is on its way out.
        graph.scope.launch {
            graph.library.loadCachedPlaylists()
            // Downloads kept from before anyone owned them.
            if (p.pool == Pools.MAIN && p.kidOf == null) runCatching { graph.logins.lock.withLock { graph.db.offline().adopt(p.id) } }
            graph.sync.request()
            runCatching { graph.library.refreshStarred() }
            runCatching { graph.library.refreshStock() }
            refresh(p)
        }
    }

    /** Brings [p]'s name and picture up to date with the server, quietly. */
    suspend fun refresh(p: Profile) {
        try {
            val name = graph.client.strictFor(p.config).getUser(p.username).ok().user?.username?.trim()
            if (name != null && name != p.name && name.equals(p.username.trim(), ignoreCase = true)) withContext(Dispatchers.Main) {
                // As it is now: it may have changed, or signed out, meanwhile.
                settings.profile(p.id)?.let { settings.saveProfile(it.copy(spelling = name)) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "couldn't check a name: $e")
        }
        graph.settingsSync.sync(p)
        graph.avatars.refreshQuietly(p)
    }

    /** [refresh] for everyone signed in here. */
    suspend fun refreshAll() { for (p in settings.profiles.value) refresh(p) }

    // --- Signing in and out -------------------------------------------------------

    /** Signs in with a config `Account.probe` accepted, and puts it in use. */
    suspend fun signIn(config: ServerConfig) {
        val pool = withContext(Dispatchers.IO) { poolFor(config) }
        withContext(Dispatchers.Main) {
            val was = settings.profile(Profile.idOf(pool, config.username))
            // Logging in again with the password doesn't turn a kid's account here into a grown-up's.
            val p = Profile(pool, config.url, config.username, config.password,
                kidOf = config.kidOf ?: was?.kidOf, guest = if (config.kidOf != null) config.guest else was?.guest == true, spelling = was?.spelling)
            settings.saveProfile(p)
            graph.client.adopt(p.config)
            switchTo(p)
            _asking.value = null
            // Bad: playlists of this login's own mean it reports problems (from another
            // device, say), so Reporting comes on. Only at sign-in: turning it off sticks.
            if (p.kidOf == null && !settings.badReports.value) graph.scope.launch {
                val me = p.username.trim()
                val own = runCatching { graph.library.fetchAllPlaylists() }.getOrNull().orEmpty()
                    .filter { it.owner == null || it.owner.trim().equals(me, ignoreCase = true) }
                if (BadReports.find(own).isNotEmpty() && settings.active.value?.id == p.id) settings.setBadReports(true)
            }
        }
    }

    /**
     * Whose downloads [config]'s server shares. Known by its address, or else by
     * what's on it: the same server goes by different addresses at home and away,
     * and two of them mustn't mean two copies of every file. So: does it have the
     * files downloaded from a server used before, or the playlists seen there?
     */
    private suspend fun poolFor(config: ServerConfig): String {
        val known = settings.knownPools
        ProfileRules.poolByUrl(known, config.url)?.let { return it }
        val api = graph.client.strictFor(config)
        val downloads = graph.db.offline().allDownloads().filter { it.state == DownloadState.DONE && it.size > 0 }.groupBy { it.pool }
        val profiles = settings.profiles.value.groupBy { it.pool }
        val used = known.values.toSet() + downloads.keys + profiles.keys
        val mine by lazy {
            kotlinx.coroutines.runBlocking { runCatching { api.getPlaylists().ok().playlists?.playlist }.getOrNull() }.orEmpty().associate { it.id to it.name }
        }
        for (pool in used) {
            val sample = downloads[pool].orEmpty().shuffled().take(SAMPLE)
            val found = sample.count { d ->
                try {
                    api.getSong(d.trackId).ok().song?.size == d.size
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!e.isNotFound) Log.i(TAG, "couldn't check a download: $e")
                    false
                }
            }
            if (ProfileRules.sameServer(sample.size, found)) return pool
            if (sample.isEmpty() && profiles[pool].orEmpty().any { p -> graph.client.seenPlaylists(p.config).any { mine[it.id] == it.name } }) return pool
        }
        return ProfileRules.newPool(used)
    }

    /**
     * Signs [p] out of this device, and the kids and guest added under them. Their
     * downloads go, except files someone else here wants. Main thread.
     */
    fun signOut(p: Profile) {
        val going = ProfileRules.under(settings.profiles.value, p) + p
        if (going.any { it.id == settings.active.value?.id }) {
            leave()
            settings.activate(null)
        }
        for (g in going) forget(g)
        if (settings.profiles.value.isEmpty()) {
            graph.sync.cancelAll()
            settings.forgetLastLogin()
        } else if (settings.active.value == null) _asking.value = Asking(canCancel = false)
    }

    /** Takes a kid or the guest off this device. Main thread. */
    fun removeKid(username: String) {
        val me = settings.active.value ?: return
        settings.profile(Profile.idOf(me.pool, username))?.takeIf { it.kidOf != null }?.let(::forget)
    }

    private fun forget(p: Profile) {
        settings.removeProfile(p.id)
        locks.remove(p.id)
        graph.logins.forget(p.id)
        graph.avatars.forget(p)
        graph.settingsSync.forget(p)
        graph.featured.forget(p.userKey)
        // Signed in again meanwhile, it's back with the next sync.
        graph.scope.launch { graph.settingsSync.takeBackDevice(p) }
        graph.lyricsOffsets.clear(p.id)
        graph.connect.forget(p.config)
        QueueStore(graph.app, p.key).clear()
        QueueStore(graph.app, "${p.key}-earlier").clear()
        graph.scope.launch {
            graph.forgetResponses(p)
            graph.logins.letGo()
        }
    }

    private companion object {
        const val TAG = "Accounts"
        /** Away this long, and whoever comes back may be someone else. */
        const val AWAY_MS = 5 * 60_000L
        /** Somebody's waiting at the other device: what the server last said will do. */
        const val LISTING_MS = 6_000L
        /** Downloads to look for on a server that might be one used before. */
        const val SAMPLE = 5
    }
}
