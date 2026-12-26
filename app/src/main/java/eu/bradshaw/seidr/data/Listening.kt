package eu.bradshaw.seidr.data

import android.util.Log
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.data.api.NowPlayingEntry
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.NotSubsonicException
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.channels.Channel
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    /** This user's status list, once found or made. */
    @Volatile private var statusId: String? = null
    /** What this device last wrote; null before the first write. */
    private var sent: DeviceStatus? = null
    /** The latest wanted, kept to retry once the server's back. */
    @Volatile private var wanted: DeviceStatus? = null

    init {
        graph.scope.launch {
            graph.status.online.drop(1).collect { online -> if (online) wanted?.let { publish(it) } }
        }
        // Opted out (or signed out): take this device off the list.
        graph.scope.launch {
            sharing.drop(1).collect { on -> if (!on) withdraw() }
        }
        graph.scope.launch {
            combine(graph.settings.server, graph.guest) { s, g -> s ?: g?.config }.distinctUntilChanged().drop(1).collect { writeLock.withLock { statusId = null; sent = null; wanted = null } }
        }
    }

    /** Tells everyone this device's state. Same song, same state and a position where it's expected: nothing's sent. */
    suspend fun publish(status: DeviceStatus) {
        if (!sharing.value) return
        wanted = status
        if (!graph.status.online.value) return
        writeLock.withLock {
            val was = sent
            if (unchanged(was, status)) return
            val login = graph.login ?: return
            // Nothing played yet (a queue restored at start, say) is no reason to make a list.
            val create = status.state != DeviceStatus.STOP || sent != null
            if (write(login.username, create) { list, now -> ListeningRules.withDevice(list, graph.connect.deviceId, status, now) }) {
                sent = status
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
        if (status.state == DeviceStatus.STOP || login.url in silent) statusId?.let { HiddenLists.ring(graph.client.strict, it) }
    }

    private fun unchanged(a: DeviceStatus?, b: DeviceStatus): Boolean {
        if (a == null) return false
        fun key(s: DeviceStatus) = s.copy(position = 0, at = 0, until = 0)
        if (key(a) != key(b)) return false
        val expected = if (a.state == DeviceStatus.PLAY) a.position + (b.at - a.at) else a.position
        return b.state == DeviceStatus.STOP || abs(b.position - expected) < 5_000
    }

    /** Removes this device from the list; the list goes once no device is on it. */
    private suspend fun withdraw() = writeLock.withLock {
        wanted = null
        val login = graph.login ?: return@withLock
        if (write(login.username, create = false, removeIfEmpty = true) { list, now -> ListeningRules.withDevice(list, graph.connect.deviceId, null, now) }) sent = null
    }

    /** Read, change, write back; [create] the list if there's none. True once the server has it (or there's no list to change). */
    private suspend fun write(me: String, create: Boolean, removeIfEmpty: Boolean = false, change: (StatusList?, Long) -> StatusList): Boolean {
        val api = graph.client.strict
        return try {
            for (attempt in 0..1) {
                val id = statusId ?: (if (create) findOrCreate(api, me) else find(api, me)) ?: return true
                val pl = try {
                    api.getPlaylist(id).ok().playlist
                } catch (e: SubsonicException) {
                    if (e.code == NOT_FOUND) null else throw e
                }
                if (pl == null) { statusId = null; continue }
                statusId = id
                val list = change(ListeningRules.parse(pl.comment), System.currentTimeMillis())
                if (removeIfEmpty && list.devices.isEmpty()) {
                    api.deletePlaylist(id).ok()
                    statusId = null
                } else {
                    api.updatePlaylist(id, comment = ListeningRules.encode(list), public = if (pl.public) null else true).ok()
                }
                return true
            }
            false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("Listening", "couldn't update the status list: $e")
            false
        }
    }

    /** The user's status list. Two devices making one at once leaves two: the oldest is kept. */
    private suspend fun find(api: SubsonicApi, me: String): String? {
        val own = api.getPlaylists().ok().playlists?.playlist.orEmpty()
            .filter { ListeningRules.isStatusList(it.name) && it.owner.equals(me, ignoreCase = true) }
            .sortedBy { it.created.orEmpty() }
        for (extra in own.drop(1)) runCatching { api.deletePlaylist(extra.id).ok() }
        return own.firstOrNull()?.id
    }

    private suspend fun findOrCreate(api: SubsonicApi, me: String): String? =
        find(api, me) ?: api.createPlaylist(ListeningRules.NAME, emptyList()).ok().playlist?.id

    /**
     * This account is about to be put away: nothing plays here for it any more.
     * Sent as that account, however soon the next one is in use.
     */
    fun leave() {
        val login = graph.login ?: return
        if (!sharing.value || sent == null) return
        val api = graph.client.strictFor(login)
        graph.scope.launch {
            val now = System.currentTimeMillis()
            val stopped = DeviceStatus(graph.connect.name, graph.connect.kind, state = DeviceStatus.STOP, at = now, until = now)
            runCatching {
                val id = find(api, login.username) ?: return@launch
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
        /** Subsonic's "the requested data was not found". */
        const val NOT_FOUND = 70
    }
}
