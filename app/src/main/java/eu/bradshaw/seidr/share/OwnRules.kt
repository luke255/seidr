package eu.bradshaw.seidr.share

import eu.bradshaw.seidr.data.upTo
import eu.bradshaw.seidr.connect.Peer
import eu.bradshaw.seidr.data.ListeningRules
import eu.bradshaw.seidr.data.api.Playlist
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/*
 * One queue per person, whichever of their devices they pick up.
 *
 * Each device writes only in a private list of its own on the server, named as shared
 * queues' are ([ShareRules.NAME], so versions that don't know this hide it too) and told
 * from them by [OwnRules.PREFIX]. It says one of two things:
 *
 *   Hold   the queue's here: what's in it, what's playing, when it was last chosen
 *   Ask    this device shows another's, and what it wants done there
 *
 * Only one hold counts ([OwnRules.decide]): one that's playing before one that isn't, then
 * whoever pressed play last. Any other device that was playing stops, and takes its note
 * away. Nobody's in charge: they all read the same notes and come to the same answer, and
 * one that was out of reach does when it's back.
 *
 * The notes also go straight to devices on the same Wi-Fi (`ConnectMessage.Own`).
 */

/** The queue's at this device, and plays here (or on a speaker it looks after: [through]). */
@Serializable
data class Hold(
    /** When play was last pressed, or something picked, by this device's clock. */
    val chosen: Long,
    val state: SharedState,
    /** It can be controlled there until then: the song's end and a bit while it plays, a while after a pause. After that it's only where they left off. */
    val until: Long,
    val through: Peer? = null,
    /** Other people in it, who go where it goes. */
    val members: List<Member> = emptyList(),
    /** The last op done, by [OwnAsk.session]. */
    val acks: Map<String, Long> = emptyMap(),
) {
    fun live(now: Long) = now < until
    fun playing(now: Long) = live(now) && state.play && state.playback != ENDED && state.playback != IDLE

    /** How far into the song it is at [now]. */
    fun positionAt(now: Long): Long {
        val on = if (playing(now)) (now - state.at).coerceAtLeast(0) else 0
        return (state.positionMs + on).let { if (state.durationMs > 0) it.coerceAtMost(state.durationMs) else it }
    }

    private companion object {
        // Player.STATE_…
        const val IDLE = 1
        const val ENDED = 4
    }
}

/** What another of this person's devices wants done at [to]. */
@Serializable
data class OwnAsk(
    val to: String,
    /** One visit: ops are numbered within it. */
    val session: String,
    val ops: List<NumberedOp> = emptyList(),
    /** Changes now and then, so the other knows it's still being watched. */
    val beat: Long = 0,
)

@Serializable
data class OwnNote(
    val device: String,
    val name: String,
    val kind: String,
    /** Goes up with every note: one that went straight over may be ahead of the server's. */
    val rev: Long,
    val hold: Hold? = null,
    val ask: OwnAsk? = null,
    val v: Int = OwnRules.VERSION,
)

object OwnRules {
    const val VERSION = 1
    const val PREFIX = "seidr-own1:"
    /** What's carried of a long queue: around the song that's playing. Everyone's listing has it, so not thousands. */
    const val BEFORE = 50
    const val AFTER = 450
    const val MAX_SET = AFTER
    /** A device showing this queue that's said nothing for this long has gone. */
    const val WATCHED_MS = 3 * 60_000L
    private const val MAX_BYTES = 4_000_000

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun encode(note: OwnNote): String {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(json.encodeToString(OwnNote.serializer(), note).toByteArray()) }
        return PREFIX + Base64.getEncoder().encodeToString(out.toByteArray())
    }

    fun isOne(comment: String?) = comment?.trim()?.startsWith(PREFIX) == true

    fun decode(comment: String?): OwnNote? {
        if (!isOne(comment)) return null
        return runCatching {
            val body = comment!!.trim().removePrefix(PREFIX)
            val bytes = GZIPInputStream(Base64.getDecoder().decode(body).inputStream()).use { it.upTo(MAX_BYTES + 1) }
            if (bytes.size > MAX_BYTES) null else json.decodeFromString(OwnNote.serializer(), bytes.decodeToString()).takeIf { it.v == VERSION }
        }.getOrNull()
    }

    /** [user]'s devices' notes in a listing, with the id of the list each is in. Nobody else's count, whatever they say. */
    fun notes(lists: List<Playlist>, user: String): List<Pair<String, OwnNote>> =
        lists.filter { ShareRules.isShareList(it.name) && ShareRules.same(it.owner, user) }.mapNotNull { p -> decode(p.comment)?.let { p.id to it } }

    /** How long a hold counts as live from [now]. */
    fun until(playing: Boolean, pausedAt: Long, now: Long, positionMs: Long, durationMs: Long): Long =
        if (playing) now + (if (durationMs > 0) (durationMs - positionMs).coerceAtLeast(0) else ListeningRules.PAUSED_MS) + ListeningRules.GRACE_MS
        else pausedAt + ListeningRules.PAUSED_MS

    enum class Where {
        /** Someone's looking at it. */
        SCREEN,
        /** In the car, whatever's pressed is meant for the car. */
        CAR,
        AWAY,
    }

    /** This device's own queue. */
    data class Mine(val device: String, val chosen: Long, val playing: Boolean, val where: Where)

    sealed interface Verdict {
        /** The queue's here, or nowhere. */
        data object Lead : Verdict
        /** Show [note]'s, and control it there. */
        data class Follow(val note: OwnNote) : Verdict
        /** Have [note]'s queue here, paused where it's got to, for whoever presses play. */
        data class Copy(val note: OwnNote) : Verdict
        /** It's elsewhere, and nobody's looking. */
        data object Quiet : Verdict
    }

    /** The one hold of [notes] that counts. */
    fun best(notes: Collection<OwnNote>, now: Long): OwnNote? = notes.filter { it.hold != null }
        .maxWithOrNull(compareBy({ it.hold!!.playing(now) }, { it.hold!!.chosen }, { it.device }))

    /**
     * The [notes] that count against a queue [chosen] here. With [sentHere], it came from another device and was
     * chosen after every queue there was, which may not have been heard to let go: only one chosen since is another.
     * Else a pause here would send the music back to where a note still says it's playing.
     */
    fun rivals(chosen: Long, sentHere: Boolean, notes: Collection<OwnNote>): List<OwnNote> =
        notes.filter { n -> !sentHere || n.hold == null || n.hold.chosen > chosen }

    fun decide(me: Mine, notes: Collection<OwnNote>, now: Long): Verdict {
        val best = best(notes.filter { it.device != me.device }, now) ?: return Verdict.Lead
        val theirs = best.hold!!
        val lead = when {
            me.playing != theirs.playing(now) -> me.playing
            me.chosen != theirs.chosen -> me.chosen > theirs.chosen
            // Copied from there, and not played since: the same queue, so it's only a matter of where it can be reached.
            !me.playing -> !theirs.live(now)
            else -> me.device > best.device
        }
        return when {
            lead -> Verdict.Lead
            me.where == Where.AWAY -> Verdict.Quiet
            me.where == Where.CAR || !theirs.live(now) -> Verdict.Copy(best)
            else -> Verdict.Follow(best)
        }
    }

    /** The other people in a queue that's moved from [from] to [to] went with it: that device has them all. */
    fun took(from: List<Member>, to: Hold): Boolean = from.isNotEmpty() && from.all { m -> to.members.any { it.session == m.session } }
}
