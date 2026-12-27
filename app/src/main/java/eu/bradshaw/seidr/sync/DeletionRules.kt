package eu.bradshaw.seidr.sync

import kotlinx.serialization.Serializable

/**
 * Whether a pass may take away what it wants to. A server whose music isn't mounted, or that was
 * reinstalled empty, gives the same wrong answer however often it's asked. So a pass that would take
 * most of somebody's downloads takes none of them, and asks. Pure, so it's unit-tested
 * (`DeletionRulesTest`); the Linux app has the same rule.
 */
object DeletionRules {
    /** Fewer than this are never asked about. */
    const val MANY = 50
    const val DAY_MS = 24L * 60 * 60 * 1000

    @Serializable enum class Answer { DELETE, KEEP }

    /** What a pass would have taken away, and hasn't. Kept until it's been answered, or the server has them again. */
    @Serializable
    data class Held(
        val songs: Set<String>,
        /** The names of the playlists and albums they'd go from. */
        val from: List<String> = emptyList(),
        val since: Long,
        /** Null: it's to be asked. */
        val answer: Answer? = null,
        val answeredAt: Long = 0,
    )

    /** What a pass would like to do to one source, going by replies that were believed. */
    sealed interface Wanted {
        val source: String
        data class Change(override val source: String, val add: Set<String>, val remove: Set<String>) : Wanted
        /** The server no longer has it. */
        data class Gone(override val source: String) : Wanted
    }

    /** How things are for the person whose pass it is. */
    class Theirs(
        /** What each of their sources claims. */
        val claims: Map<String, Set<String>>,
        val names: Map<String, String>,
        /** Songs whose file is here. */
        val here: Set<String>,
        /** By source: songs they took out of it on this device themselves. */
        val byHand: Map<String, Set<String>> = emptyMap(),
        /** What passes took from them in the last day without asking. */
        val lately: Set<String> = emptySet(),
        val held: Held? = null,
        /** Sources that couldn't be fetched: what's held of theirs may still be missing. */
        val failed: Set<String> = emptySet(),
        /** A kid's or the guest's: it waits a day instead. */
        val nobodyToAsk: Boolean = false,
        val now: Long,
    )

    data class Verdict(
        val changes: List<Wanted.Change>,
        val gone: List<String>,
        /** Sources that keep something they should have lost: to be fetched whole again next time. */
        val waiting: Set<String>,
        val held: Held?,
        /** Songs that go now, unasked: they count towards the next question. */
        val lost: Set<String>,
    )

    fun judge(wanted: List<Wanted>, t: Theirs): Verdict {
        fun claims(source: String) = t.claims[source].orEmpty()
        fun byHand(source: String, song: String) = song in t.byHand[source].orEmpty()

        // What nothing of theirs would claim any more, though the file's here, and which they didn't see to themselves.
        val after = t.claims.mapValuesTo(HashMap()) { it.value }
        val taken = HashSet<String>()
        for (w in wanted) when (w) {
            is Wanted.Change -> {
                w.remove.filterNotTo(taken) { byHand(w.source, it) }
                after[w.source] = after[w.source].orEmpty() - w.remove + w.add
            }
            is Wanted.Gone -> {
                claims(w.source).filterNotTo(taken) { byHand(w.source, it) }
                after -= w.source
            }
        }
        // What they took out of a source is on its way out of it, so it doesn't make up for another's loss.
        val still = after.flatMapTo(HashSet()) { (source, songs) -> songs.filterNot { byHand(source, it) } }
        val mine = t.claims.values.flatMapTo(HashSet()) { c -> c.filter { it in t.here } }
        val losing = mine.filterTo(HashSet()) { it !in still && it in taken }
        val lately = t.lately.count { it !in mine }
        // One list lost those, and another that they were taken out of is only now letting go of them.
        val late = t.lately.count { it in mine && it !in still && it !in losing }
        val going = losing.size + lately + late
        val most = going >= MANY && going * 2 > mine.size + lately

        // With a source missing from the count, what's held is held on to, but for songs that have turned up.
        val unsure = t.failed.isNotEmpty()
        val there = after.filterKeys { it !in t.failed }.values.flatMapTo(HashSet()) { it }
        val before = t.held?.let { h -> h.copy(songs = h.songs - there) }
            ?.takeIf { it.songs.isNotEmpty() && (unsure || (most && losing.isNotEmpty())) }
        val keptBack = before != null && losing.any { it in before.songs }
        var held = before
        var hold = false
        if (losing.isNotEmpty() && (most || keptBack)) {
            val q = question(losing, before, t, unsure).let { it.copy(from = from(wanted, it.songs, t)) }
            val may = if (t.nobodyToAsk) q.since <= t.now - DAY_MS else q.answer == Answer.DELETE
            // While something's unsure the rest of what was agreed to may still have to go.
            held = q.takeIf { !may || unsure }
            hold = !may
        }

        val changes = mutableListOf<Wanted.Change>()
        val gone = mutableListOf<String>()
        val waiting = mutableSetOf<String>()
        for (w in wanted) when (w) {
            is Wanted.Change -> {
                // One with no file here has nothing to lose.
                val remove = if (hold) w.remove.filterTo(HashSet()) { byHand(w.source, it) || it !in t.here } else w.remove
                if (remove.size != w.remove.size) waiting += w.source
                changes += w.copy(remove = remove)
            }
            // Unless they deleted it here.
            is Wanted.Gone -> if (hold && claims(w.source).let { c -> c.isEmpty() || c.any { !byHand(w.source, it) } }) waiting += w.source else gone += w.source
        }
        return Verdict(changes, gone, waiting, held, lost = if (most || keptBack) emptySet() else losing)
    }

    /** The question as it is now, with the answer it's had if that still holds. */
    private fun question(losing: Set<String>, before: Held?, t: Theirs, unsure: Boolean): Held {
        if (before == null) return Held(losing, since = t.now)
        // Fewer than were agreed to, or waited for, are agreed to. A clock that's been put back starts the wait again.
        val covered = before.songs.containsAll(losing)
        val same = if (unsure) covered else losing == before.songs
        val holds = when (before.answer) {
            null -> false
            Answer.DELETE -> covered
            Answer.KEEP -> same && t.now - before.answeredAt in 0 until DAY_MS
        }
        return Held(
            songs = if (unsure) losing + before.songs else losing,
            since = if (covered && before.since <= t.now) before.since else t.now,
            answer = before.answer.takeIf { holds },
            answeredAt = if (holds) before.answeredAt else 0,
        )
    }

    private fun from(wanted: List<Wanted>, songs: Set<String>, t: Theirs): List<String> {
        val names = wanted.filter { w ->
            when (w) {
                is Wanted.Change -> w.remove
                is Wanted.Gone -> t.claims[w.source].orEmpty()
            }.any { it in songs }
        }.mapNotNull { t.names[it.source] }
        // Those that couldn't be asked this time are still among them.
        return (names + if (t.failed.isEmpty()) emptyList() else t.held?.from.orEmpty()).distinct()
    }
}
