package eu.bradshaw.seidr.data

import android.util.Log
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.data.api.NowPlayingEntry
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.NotSubsonicException
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Listening now: what other people on the server are playing, and telling
 * them what this device plays (rules in [ListeningRules]). On unless the
 * user opts out (Settings → Library). A kid's login always shares (it has no
 * switch: their grown-ups see what they play); a guest's never does.
 * Opting out also stops the server's own now-playing reports.
 */
class Listening(private val graph: Graph) {
    /** This device shares: signed in, and a kid or not opted out; or playing for someone who does. */
    val sharing: StateFlow<Boolean> =
        combine(graph.settings.shareListening, graph.settings.server, graph.guest) { on, s, g -> if (s == null) g != null && !g.private else !s.guest && (s.isKid || on) }
            .stateIn(graph.scope, SharingStarted.Eagerly, false)

    /**
     * Whether to tell the server what's playing now (Navidrome's list, and any
     * scrobbling service it forwards to).
     */
    fun reportsNowPlaying(): Boolean = sharing.value

    private val serverNow = MutableStateFlow<List<NowPlayingEntry>>(emptyList())
    private val tick = MutableStateFlow(0L)
    // Kept until it's read: news during a fetch means another.
    private val poke = Channel<Unit>(Channel.CONFLATED)

    /** Something on screen shows [others], so it's being kept fresh. */
    @Volatile private var watched = false

    /** Fetch again soon (a status list changed, say). False if nothing needs it. */
    fun refreshSoon(): Boolean = watched.also { if (it) poke.trySend(Unit) }

    /**
     * Everyone else listening, playing first, with each song's details. Polled
     * while something on screen shows it; empty offline or signed out.
     */
    val others: StateFlow<List<Listener>> = channelFlow {
        launch {
            watched = true
            while (isActive) {
                refresh()
                tick.value = System.currentTimeMillis()
                withTimeoutOrNull(POLL_MS) { poke.receive() }
                delay(GATHER_MS) // several devices' news often comes together
            }
        }
        combine(graph.library.allPlaylists, serverNow, tick) { lists, now, _ -> lists to now }
            .collectLatest { (lists, now) -> send(build(lists.orEmpty(), now)) }
    }.onCompletion { watched = false }.stateIn(graph.scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private suspend fun refresh() {
        if (graph.settings.server.value == null || !graph.status.online.value) { serverNow.value = emptyList(); return }
        runCatching { graph.library.fetchAllPlaylists() }
        serverNow.value = try {
            graph.client.strict.getNowPlaying().ok().nowPlaying?.entry.orEmpty()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    private suspend fun build(lists: List<eu.bradshaw.seidr.data.api.Playlist>, server: List<NowPlayingEntry>): List<Listener> {
        val login = graph.settings.server.value ?: return emptyList()
        if (!graph.status.online.value) return emptyList()
        // A kid (or an admin browsing as one) sees everyone, but of a song they may not play only what they'd see elsewhere.
        val kid = graph.kids.current
        return ListeningRules.listeners(login.username, lists, server, System.currentTimeMillis(), graph.connect.deviceId).map { l ->
            // Couldn't be looked up: they're listening all the same.
            val song = l.song ?: song(l.songId)
            l.copy(song = if (kid == null || song == null) song else kid.heard(song))
        }
    }

    private val songs = object : LinkedHashMap<String, Song>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Song>?) = size > 200
    }

    /** Not filtered for a kid: [build] does that, with the rules as they are by then. */
    private suspend fun song(id: String): Song? {
        synchronized(songs) { songs[id] }?.let { return it }
        return graph.library.anySong(id)?.also { s -> synchronized(songs) { songs[id] = s } }
    }

    // --- This device's status ---------------------------------------------------

    private val writeLock = Mutex()
    private val lists = StatusLists()
    private val looks by lazy { Looks(graph.scope, writeLock, lists, graph.connect.deviceId) }
    /** What this device last wrote; null before the first write. */
    private var sent: DeviceStatus? = null
    /** The latest wanted, kept to retry once the server's back. */
    @Volatile private var wanted: DeviceStatus? = null

    private val prefs = graph.app.getSharedPreferences("device", android.content.Context.MODE_PRIVATE)
    /** [owed] for someone whose music plays here: gone when their login is. */
    private var owedForGuest: String? = null
    /**
     * They went private, and the server hasn't been told yet: the song it may still name (or ""),
     * for each account, so it's told once it's back or at the next start.
     */
    private var owed: String?
        get() = graph.settings.active.value?.let { prefs.getString("listening_owed:${it.id}", null) } ?: owedForGuest
        set(song) {
            val p = graph.settings.active.value
            if (p == null) owedForGuest = song
            else if (song != null || prefs.contains("listening_owed:${p.id}")) prefs.edit().putString("listening_owed:${p.id}", song).apply()
        }

    /** Takes the list down if that's still owed from before. */
    private suspend fun settle() { if (owed != null) withdraw() }

    /** Tells everyone this device's state. Same song, same state and a position where it's expected: nothing's sent. */
    suspend fun publish(status: DeviceStatus) {
        if (!sharing.value) return
        wanted = status
        if (!graph.status.online.value) return
        writeLock.withLock {
            // They may have gone private while this waited.
            if (!sharing.value) return
            owed = null
            val was = sent
            if (unchanged(was, status)) return
            val login = graph.login ?: return
            // Nothing played yet (a queue restored at start, say) is no reason to make a list.
            val create = status.state != DeviceStatus.STOP || sent != null
            val api = graph.client.strictFor(login)
            if (attempt { lists.write(api, login.username, create) { list, now -> ListeningRules.withDevice(list, graph.connect.deviceId, status, now) } }) {
                sent = status
                looks.after(api, status) { sharing.value && graph.status.online.value && graph.login == login }
                (status.song ?: was?.song)?.let { announce(it, status) }
            }
        }
    }

    /** Servers that won't take a playback report, by address: asked once. */
    private val silent = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * The server's own now playing, which other apps show. Each report also goes out to
     * every open app as `nowPlayingCount` (see [LiveEvents]), so this comes after the list
     * is written. Not so for a stop: the server takes one user's devices for one player,
     * and ignores that this one stopped while another plays.
     */
    private suspend fun announce(songId: String, status: DeviceStatus) {
        val login = graph.login ?: return
        val state = when (status.state) { DeviceStatus.PLAY -> "playing"; DeviceStatus.PAUSE -> "paused"; else -> "stopped" }
        if (login.url !in silent) try {
            graph.client.strict.reportPlayback(songId, status.position.coerceAtLeast(0), state).ok()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: NotSubsonicException) {
            // Some servers send their web page for a call they haven't got.
            silent += login.url
        } catch (e: java.io.IOException) {
            Log.i("Listening", "couldn't announce: $e")
        } catch (e: Exception) {
            // It hasn't got the call, rather than being out of reach.
            silent += login.url
        }
        if (status.state == DeviceStatus.STOP || login.url in silent) lists.id?.let { HiddenLists.ring(graph.client.strict, it) }
    }

    private fun unchanged(a: DeviceStatus?, b: DeviceStatus): Boolean {
        if (a == null) return false
        fun key(s: DeviceStatus) = s.copy(position = 0, at = 0, until = 0)
        if (key(a) != key(b)) return false
        val expected = if (a.state == DeviceStatus.PLAY) a.position + (b.at - a.at) else a.position
        return b.state == DeviceStatus.STOP || abs(b.position - expected) < 5_000
    }

    /**
     * Private: that goes for all their devices, so the whole list is deleted. Two of them each taking
     * just itself off it would put the other back. And the server's own now playing is told it's over.
     */
    private suspend fun withdraw() = writeLock.withLock {
        val login = graph.login?.takeIf { !it.guest } ?: return@withLock
        // Back on meanwhile. [sharing] may be a moment behind a change of account.
        if (sharing.value) return@withLock
        wanted = null
        looks.stop()
        val song = sent?.takeIf { it.state != DeviceStatus.STOP }?.song ?: owed.orEmpty()
        // Before it's tried: the app may be gone by the time it could be.
        owed = song
        if (!graph.status.online.value || !attempt { lists.takeDown(graph.client.strict, login.username) }) return@withLock
        sent = null
        owed = null
        if (song.isNotEmpty()) {
            val now = System.currentTimeMillis()
            announce(song, DeviceStatus(graph.connect.name, graph.connect.kind, state = DeviceStatus.STOP, at = now, until = now))
        }
    }

    /** Whether the server has it. */
    private suspend fun attempt(work: suspend () -> Boolean): Boolean = try {
        work()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.i("Listening", "couldn't update the status list: $e")
        false
    }

    /**
     * This account is about to be put away: nothing plays here for it any more.
     * Sent as that account, however soon the next one is in use.
     */
    fun leave() {
        val login = graph.login ?: return
        if (!sharing.value || sent == null) return
        val api = graph.client.strictFor(login)
        val looking = looks.stop()
        graph.scope.launch {
            // It may be saying what played, which isn't to come after this.
            looking?.join()
            val now = System.currentTimeMillis()
            val stopped = DeviceStatus(graph.connect.name, graph.connect.kind, state = DeviceStatus.STOP, at = now, until = now)
            runCatching {
                val id = StatusLists().find(api, login.username) ?: return@launch
                val pl = api.getPlaylist(id).ok().playlist ?: return@launch
                api.updatePlaylist(id, comment = ListeningRules.encode(ListeningRules.withDevice(ListeningRules.parse(pl.comment), graph.connect.deviceId, stopped, now))).ok()
            }
        }
    }

    fun clear() {
        serverNow.value = emptyList()
        synchronized(songs) { songs.clear() }
    }

    private companion object {
        /** In case no word comes: the server may not be Navidrome. */
        const val POLL_MS = 30_000L
        const val GATHER_MS = 300L
    }

    // Last in the class: this runs at once on other threads, and must find everything above set up.
    init {
        graph.scope.launch {
            graph.status.online.collect { online -> if (online) { wanted?.let { publish(it) }; settle(); writeLock.withLock { looks.start() } } }
        }
        // Opted out: the list goes.
        graph.scope.launch {
            sharing.drop(1).collect { on -> if (!on) withdraw() }
        }
        graph.scope.launch {
            combine(graph.settings.server, graph.guest) { s, g -> s ?: g?.config }.distinctUntilChanged().drop(1).collect {
                writeLock.withLock { looks.stop(); lists.forget(); sent = null; wanted = null; owedForGuest = null }
                settle()
            }
        }
    }
}

/**
 * Each device writes the whole list, so one that had read it before this one wrote puts back what was there.
 * So it's looked at again a moment later, and said again if need be: [LOOKS] times at most for each piece of news,
 * as a server may not keep it as it was written. [lock] is held by whoever calls [after] and [start].
 */
internal class Looks(
    private val scope: CoroutineScope,
    private val lock: Mutex,
    private val lists: StatusLists,
    private val device: String,
    private val afterMs: Long = AFTER_MS,
) {
    private class News(val api: SubsonicApi, val status: DeviceStatus, val still: () -> Boolean) { var left = LOOKS }

    @Volatile private var news: News? = null
    @Volatile private var job: Job? = null

    /** [status] has just been written. [still]: it may be said again. */
    fun after(api: SubsonicApi, status: DeviceStatus, still: () -> Boolean) {
        news = News(api, status, still)
        start()
    }

    /** Looks, if that's still owed (the server was out of reach, say). */
    fun start() {
        job?.cancel()
        val n = news?.takeIf { it.left > 0 } ?: return
        job = scope.launch {
            while (n.left > 0) {
                delay(afterMs)
                lock.withLock {
                    if (news !== n || !n.still()) return@launch
                    n.left--
                    try {
                        if (!lists.sayAgain(n.api, device, n.status)) n.left = 0
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.i("Listening", "couldn't look again: $e")
                        return@launch
                    }
                }
            }
        }
    }

    /** What was said last isn't to be said again. Returns what may be doing so right now. */
    fun stop(): Job? {
        news = null
        return job?.also { it.cancel() }
    }

    companion object {
        /** By now another device has written what it was going to. */
        const val AFTER_MS = 2_000L
        const val LOOKS = 3
    }
}

/** A user's `Seidr: Listening` list on the server. */
internal class StatusLists {
    /** Once found or made. */
    @Volatile var id: String? = null
        private set

    fun forget() { id = null }

    /** Read, change, write back; [create] the list if there's none. True once the server has it (or there's no list to change). */
    suspend fun write(api: SubsonicApi, me: String, create: Boolean, change: (StatusList?, Long) -> StatusList): Boolean {
        for (attempt in 0..1) {
            val at = id ?: (find(api, me) ?: if (create) api.createPlaylist(ListeningRules.NAME, emptyList()).ok().playlist?.id else null) ?: return true
            val pl = try {
                api.getPlaylist(at).ok().playlist
            } catch (e: SubsonicException) {
                if (e.code == NOT_FOUND) null else throw e
            }
            if (pl == null) { id = null; continue }
            id = at
            val list = change(ListeningRules.parse(pl.comment), System.currentTimeMillis())
            api.updatePlaylist(at, comment = ListeningRules.encode(list), public = if (pl.public) null else true).ok()
            return true
        }
        return false
    }

    /**
     * Says [status] again if the list no longer does. True if it had to. A list that's gone stays gone:
     * they went private on another device.
     */
    suspend fun sayAgain(api: SubsonicApi, device: String, status: DeviceStatus): Boolean {
        val at = id ?: return false
        try {
            val pl = api.getPlaylist(at).ok().playlist ?: return false
            val list = ListeningRules.parse(pl.comment)
            if (ListeningRules.stands(list, device, status)) return false
            currentCoroutineContext().ensureActive()
            // Once it's on its way, whoever stops this can wait for it.
            withContext(NonCancellable) {
                api.updatePlaylist(at, comment = ListeningRules.encode(ListeningRules.withDevice(list, device, status, System.currentTimeMillis()))).ok()
            }
        } catch (e: SubsonicException) {
            if (e.code == NOT_FOUND) return false
            throw e
        }
        HiddenLists.ring(api, at)
        return true
    }

    /** Deletes it, looked up afresh. Nothing's read back, so whichever of their devices is last, it stays gone. */
    suspend fun takeDown(api: SubsonicApi, me: String): Boolean {
        id = null
        for (list in mine(api, me)) try {
            api.deletePlaylist(list.id).ok()
        } catch (e: SubsonicException) {
            // Another of their devices was first.
            if (e.code != NOT_FOUND) throw e
        }
        return true
    }

    private suspend fun mine(api: SubsonicApi, me: String) = api.getPlaylists().ok().playlists?.playlist.orEmpty()
        .filter { ListeningRules.isStatusList(it.name) && it.owner.equals(me, ignoreCase = true) }
        .sortedBy { it.created.orEmpty() }

    /** Two devices making one at once leaves two: the oldest is kept. */
    suspend fun find(api: SubsonicApi, me: String): String? {
        val own = mine(api, me)
        for (extra in own.drop(1)) runCatching { api.deletePlaylist(extra.id).ok() }
        return own.firstOrNull()?.id
    }

    private companion object {
        /** Subsonic's "the requested data was not found". */
        const val NOT_FOUND = 70
    }
}
