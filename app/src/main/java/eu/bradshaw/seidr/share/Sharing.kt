package eu.bradshaw.seidr.share

import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.Listener
import eu.bradshaw.seidr.data.ListeningRules
import eu.bradshaw.seidr.data.Output
import eu.bradshaw.seidr.data.api.Playlist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Shared queues, as the screens see them (how it works: `ShareRules.kt`; who
 * does it: [ShareSession], in PlaybackService).
 */
class Sharing(private val graph: Graph) {
    /** Someone whose queue could be joined: they're playing, on a device that can share. */
    data class Someone(val user: String, val deviceId: String, val device: String, val kind: String, val output: Output?, val songId: String)

    /** Asking to join this device's queue. [session] says which visit it is. */
    @kotlinx.serialization.Serializable
    data class Request(val session: String, val user: String, val kid: Boolean)

    /** The queue this device has joined. */
    data class Joined(
        val user: String,
        /** Everyone else in it, besides [user] and this one. */
        val others: List<String> = emptyList(),
        /** A kid: may only add songs, and take out their own. */
        val limited: Boolean = false,
    )

    /** Whether anyone else on the server uses Seiðr and shares what they play: without them there's nobody to listen with. */
    val othersHere = combine(graph.library.allPlaylists, graph.settings.server) { lists, me ->
        me != null && lists.orEmpty().any { ListeningRules.isStatusList(it.name) && it.owner != null && !ShareRules.same(it.owner, me.username) }
    }.distinctUntilChanged()

    /** Lists that say where a queue went: they go by themselves, once everyone's had time to read them. */
    internal val moved: MutableSet<ShareBox> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    internal val _requests = MutableStateFlow<List<Request>>(emptyList())
    /** Waiting for an answer, here or where this device's music plays. */
    val requests: StateFlow<List<Request>> = _requests.asStateFlow()

    internal val _members = MutableStateFlow<List<Member>>(emptyList())
    /** In this device's queue, wherever it plays. */
    val members: StateFlow<List<Member>> = _members.asStateFlow()

    internal val _joined = MutableStateFlow<Joined?>(null)
    val joined: StateFlow<Joined?> = _joined.asStateFlow()

    internal val _asking = MutableStateFlow<Someone?>(null)
    /** Whose answer this device is waiting for. */
    val asking: StateFlow<Someone?> = _asking.asStateFlow()

    internal val _refused = MutableStateFlow<Pair<String, String>?>(null)
    /** Why asking didn't work: whose device, and what to say. Only while [shown]; otherwise it's a toast. */
    val refused: StateFlow<Pair<String, String>?> = _refused.asStateFlow()

    internal val _near = MutableStateFlow<List<Someone>>(emptyList())
    /** People near enough to join over Bluetooth, signal or not, while something [look]s. */
    val near: StateFlow<List<Someone>> = _near.asStateFlow()

    /** How many screens are looking, and how many of them [look] hard. */
    internal val looking = MutableStateFlow(0 to 0)
    /** On while a screen shows who could be joined; [hard] if that's all it's for: found sooner, for more battery. */
    fun look(on: Boolean, hard: Boolean) {
        val n = if (on) 1 else -1
        looking.update { (all, h) -> all + n to h + if (hard) n else 0 }
    }

    /** How many dialogs that show [refused] are up: a toast would be behind them. */
    internal var shown = 0
        set(value) { field = value; if (value == 0) _refused.value = null }

    /** Null until PlaybackService is up. */
    @Volatile internal var session: ShareSession? = null

    /** A kid in someone else's queue. */
    val limited: Boolean get() = _joined.value?.limited == true

    /** Not for the guest account, nor while looking at a kid's screens. */
    val allowed: Boolean get() = graph.settings.server.value != null && !graph.readOnly

    /** [l], if their queue could be joined by someone near them. */
    fun someone(l: Listener): Someone? =
        l.deviceId?.takeIf { l.joinable && allowed }?.let { Someone(l.user, it, l.device, l.deviceKind.orEmpty(), l.output, l.songId) }

    /** Everyone whose queue could be joined from near them, whatever they're playing: a kid may join one they can't see the song of. */
    fun everyone(lists: List<Playlist>): List<Someone> {
        val me = graph.settings.server.value?.username ?: return emptyList()
        return ListeningRules.listeners(me, lists, emptyList(), System.currentTimeMillis(), graph.connect.deviceId).mapNotNull(::someone).distinctBy { it.deviceId }
    }

    private fun with(block: ShareSession.() -> Unit) {
        graph.scope.launch(Dispatchers.Main) {
            session?.block() ?: graph.connect.run { tell(str(R.string.connect_playback_not_ready)) }
        }
    }

    fun ask(someone: Someone) = with { ask(someone) }
    fun stopAsking() = with { stopAsking() }
    fun answer(session: String, letIn: Boolean) = with { answer(session, letIn) }
    /** Takes someone out of this device's queue. */
    fun remove(session: String) = with { removeByHand(session) }
    /** Everyone out of this device's queue, or this device out of the one it joined. */
    fun leave() = with { leaveByHand() }

    /** Something changed on the server (`LiveEvents`). */
    fun nudged(): Boolean = session?.nudged() == true
}
