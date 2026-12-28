package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.NowPlayingEntry
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.share.ShareRules
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What one device is playing, as it tells everyone else: an entry in its
 * user's status list (see [ListeningRules]). Times are the device's clock.
 */
@Serializable
data class DeviceStatus(
    @SerialName("n") val name: String,
    /** A Connect `Peer.KIND_…`. */
    @SerialName("k") val kind: String,
    /** Where the sound goes, when it isn't the device's own speaker or screen. */
    @SerialName("o") val output: Output? = null,
    @SerialName("s") val song: String? = null,
    /** The playlist it's playing from, if it is one. Only its id: a private one's name isn't shared. */
    @SerialName("p") val playlist: String? = null,
    @SerialName("st") val state: String = STOP,
    /** Milliseconds into the song at [at]. */
    @SerialName("pos") val position: Long = 0,
    @SerialName("at") val at: Long = 0,
    /** When it stops counting: the song's end while playing (a device that vanishes drops out), or a while after a pause. */
    @SerialName("u") val until: Long = 0,
    /** The [ShareRules.VERSION] its queue can be joined with; 0: it can't be. */
    @SerialName("j") val join: Int = 0,
) {
    companion object {
        const val PLAY = "play"
        const val PAUSE = "pause"
        const val STOP = "stop"
    }
}

/**
 * [kind] is one of [ListeningRules]' `OUT_…`, or for a Cast device its Connect
 * `Peer.KIND_…` (speaker, group, tv), with its [name].
 */
@Serializable
data class Output(@SerialName("k") val kind: String, @SerialName("n") val name: String? = null)

/** A status list's comment: each of the user's devices, by Connect device id. */
@Serializable
data class StatusList(val v: Int = 1, val devices: Map<String, DeviceStatus> = emptyMap())

/** Someone else listening, from Seiðr's status lists or the server's now-playing list. */
data class Listener(
    /** Their username, as the server has it. */
    val user: String,
    val songId: String,
    /** The song's details, once known. */
    val song: Song?,
    /** The device's name; for another app, the app's (its player name). */
    val device: String,
    /** The device's Connect kind; null for another app. */
    val deviceKind: String?,
    val output: Output?,
    val playlistId: String?,
    val paused: Boolean,
    /** Milliseconds into the song at [at]; null when the server's list is all there is. */
    val position: Long?,
    val at: Long,
    /** Who else is in their queue, controlling it too (shared queues). */
    val with: List<String> = emptyList(),
    /** Its Connect id; null for another app. */
    val deviceId: String? = null,
    /** Whether its queue can be joined (`share`). */
    val joinable: Boolean = false,
) {
    val isApp: Boolean get() = deviceKind == null

    /** How far into the song they are now. */
    fun positionAt(now: Long): Long? = position?.let { if (paused) it else it + (now - at).coerceAtLeast(0) }
}

/**
 * The rules for sharing what's playing (pure, tested). Navidrome's
 * `getNowPlaying` gives each user's song but no device, playlist or pause,
 * so each Seiðr user who shares keeps a public playlist, [NAME], whose comment
 * is a [StatusList]. Everyone's comes in with the playlist listing. Its songs
 * are never used; `Library` hides it.
 */
object ListeningRules {
    const val NAME = "Seidr: Listening"

    /** Seiðr's client name (`c`), which the server's now-playing list reports as the player. */
    const val CLIENT = "seidr"

    const val OUT_HEADPHONES = "headphones"
    const val OUT_BLUETOOTH = "bluetooth"
    const val OUT_CAR = "car"

    /** A paused device stays listed this long. */
    const val PAUSED_MS = 10 * 60_000L
    /** Room for a slow next track, past the end of the current one. */
    const val GRACE_MS = 60_000L
    /** A device's entry is dropped from its list once it's been over this long. */
    const val KEEP_MS = 24 * 60 * 60_000L

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun isStatusList(name: String) = name.trim() == NAME

    fun parse(comment: String?): StatusList? =
        comment?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(StatusList.serializer(), it) }.getOrNull() }

    fun encode(list: StatusList): String = json.encodeToString(StatusList.serializer(), list)

    /** How long [state] counts for, from [now]: the rest of the song while playing. */
    fun until(state: String, now: Long, positionMs: Long, durationMs: Long): Long = when (state) {
        DeviceStatus.PLAY -> now + (if (durationMs > 0) (durationMs - positionMs).coerceAtLeast(0) else PAUSED_MS) + GRACE_MS
        DeviceStatus.PAUSE -> now + PAUSED_MS
        else -> now
    }

    /** [list] with this device's entry set to [status] (or removed, for null), and long-gone ones dropped. */
    fun withDevice(list: StatusList?, deviceId: String, status: DeviceStatus?, now: Long): StatusList {
        val kept = list?.devices.orEmpty().filter { (id, s) -> id != deviceId && s.until > now - KEEP_MS }
        return StatusList(devices = if (status == null) kept else kept + (deviceId to status))
    }

    /** Whether [list] still says [status] of this device. One that's stopped needn't be in it. */
    fun stands(list: StatusList?, deviceId: String, status: DeviceStatus): Boolean {
        val there = list?.devices?.get(deviceId)
        return if (status.state == DeviceStatus.STOP) there == null || there.state == DeviceStatus.STOP else there?.at == status.at
    }

    /**
     * Everyone else listening at [now], playing first. [lists] is the playlist
     * listing (status lists are found in it by name, owned by whoever they
     * describe); [server] is the server's now-playing list, which adds other
     * apps. A Seiðr device's report there is left out when its user's status
     * list is newer: that covers it, pause and stop included. [here] is this device's
     * id: what someone else last played on it is nobody else listening.
     */
    fun listeners(me: String?, lists: List<Playlist>, server: List<NowPlayingEntry>, now: Long, here: String? = null): List<Listener> {
        val self = me?.trim()?.lowercase()
        fun mine(user: String) = user.trim().lowercase() == self
        val statuses = lists.filter { isStatusList(it.name) && it.owner != null && !mine(it.owner) }
            .groupBy { it.owner!!.trim().lowercase() }
        val rooms = ShareRules.rooms(lists, now)
        val out = mutableListOf<Listener>()
        val latest = mutableMapOf<String, Long>()
        for ((user, own) in statuses) {
            val owner = own.first().owner!!.trim()
            for (pl in own) {
                for ((id, s) in parse(pl.comment)?.devices.orEmpty()) {
                    latest[user] = maxOf(latest[user] ?: 0L, s.at)
                    val song = s.song ?: continue
                    if (s.state == DeviceStatus.STOP || s.until <= now || id == here) continue
                    out += Listener(owner, song, null, s.name, s.kind, s.output, s.playlist, s.state == DeviceStatus.PAUSE, s.position, s.at,
                        rooms.find { (who, r) -> ShareRules.same(who, owner) && r.device == id }?.second?.people.orEmpty(), id, s.join == ShareRules.VERSION)
                }
            }
        }
        for (e in server) {
            if (e.username.isBlank() || mine(e.username)) continue
            val reported = now - e.minutesAgo * 60_000L
            // The server keeps an entry long after the song's over; minutes are all it says.
            val length = if (e.duration > 0) e.duration * 1000L else PAUSED_MS
            if (reported + length + GRACE_MS < now - 60_000L) continue
            val seidr = e.playerName.equals(CLIENT, ignoreCase = true)
            if (seidr && (latest[e.username.trim().lowercase()] ?: -1L) >= reported - 60_000L) continue
            out += Listener(e.username.trim(), e.id, e.song(), e.playerName?.takeIf { it.isNotBlank() } ?: CLIENT,
                null, null, null, paused = false, position = null, at = reported)
        }
        return out.sortedWith(compareBy<Listener> { it.paused }.thenByDescending { it.at })
    }

    /** A Home card: one person, with everything they're playing ([all], the one to show first), or everyone sharing a queue ([people]). */
    data class Card(val all: List<Listener>) {
        val first: Listener get() = all.first()
        /** Whoever's queue it is, then those who joined. */
        val people: List<String> get() = (listOf(first.user) + first.with).distinctBy { it.trim().lowercase() }
    }

    /** One card for each person, in [listeners]' order. Someone who's joined another's queue is on that one's card. */
    fun cards(listeners: List<Listener>): List<Card> {
        fun key(user: String) = user.trim().lowercase()
        val joined = listeners.flatMap { it.with }.map(::key).toSet()
        return listeners.groupBy { key(it.user) }.filterKeys { k -> k !in joined || listeners.any { key(it.user) == k && it.with.isNotEmpty() } }
            // Their shared queue, if they have one, is what the card's about; then what's playing, and Seiðr, which says more than other apps.
            .map { (_, own) -> Card(own.sortedWith(compareBy({ it.with.isEmpty() }, { it.paused }, { it.isApp }))) }
    }
}
