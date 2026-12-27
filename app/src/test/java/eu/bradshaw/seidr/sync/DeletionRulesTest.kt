package eu.bradshaw.seidr.sync

import eu.bradshaw.seidr.sync.DeletionRules.Answer
import eu.bradshaw.seidr.sync.DeletionRules.DAY_MS
import eu.bradshaw.seidr.sync.DeletionRules.Held
import eu.bradshaw.seidr.sync.DeletionRules.Theirs
import eu.bradshaw.seidr.sync.DeletionRules.Wanted
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeletionRulesTest {
    private val now = 100 * DAY_MS
    private fun songs(from: Int, until: Int) = (from until until).mapTo(HashSet()) { "s$it" }

    /** One playlist of [size] songs, all here, that would lose the first [lose]. */
    private fun judge(
        size: Int, lose: Int, byHand: Set<String> = emptySet(), lately: Set<String> = emptySet(), held: Held? = null,
        failed: Set<String> = emptySet(), nobody: Boolean = false, at: Long = now, here: Set<String> = songs(0, size),
    ) = DeletionRules.judge(listOf(Wanted.Change("p", emptySet(), songs(0, lose))),
        Theirs(mapOf("p" to songs(0, size)), mapOf("p" to "Mix"), here, mapOf("p" to byHand), lately, held, failed, nobody, at))

    private fun DeletionRules.Verdict.went() = changes.sumOf { it.remove.size }

    @Test fun `a few, or fewer than half, just go`() {
        assertEquals(29, judge(30, 29).went())
        assertEquals(49, judge(49, 49).went())
        assertEquals(50, judge(100, 50).went()) // Exactly half.
        assertEquals(songs(0, 50), judge(100, 50).lost)
    }

    @Test fun `most of them are asked about, and nothing goes`() {
        val v = judge(100, 60)
        assertEquals(0, v.went())
        assertEquals(setOf("p"), v.waiting)
        assertEquals(Held(songs(0, 60), listOf("Mix"), now), v.held)
        assertEquals(emptySet<String>(), v.lost)
    }

    @Test fun `what went lately counts, so it can't go bit by bit`() {
        assertEquals(30, judge(60, 30).went())
        assertEquals(0, judge(60, 30, lately = songs(100, 140)).went())
    }

    @Test fun `what one list lost counts when another lets go of it later`() {
        // "p" has lost 40, and half of those were still in "q", though taken out of it here.
        val left = songs(0, 20) + songs(40, 60)
        val v = DeletionRules.judge(listOf(Wanted.Change("q", emptySet(), left)),
            Theirs(mapOf("p" to emptySet(), "q" to left), emptyMap(), left, mapOf("q" to songs(0, 20)), lately = songs(0, 40), now = now))
        assertEquals(songs(40, 60), v.held?.songs)
    }

    @Test fun `what they took out themselves isn't asked about`() {
        assertEquals(60, judge(100, 60, byHand = songs(0, 60)).went())
        assertNull(judge(100, 60, byHand = songs(0, 60)).held)
        // Only those: the rest is asked about.
        assertEquals(10, judge(100, 70, byHand = songs(0, 10)).went())
    }

    @Test fun `songs without a file here aren't lost`() {
        assertEquals(60, judge(100, 60, here = emptySet()).went())
    }

    @Test fun `keep holds for a day, and only for the same songs`() {
        val kept = Held(songs(0, 60), listOf("Mix"), now, Answer.KEEP, now)
        assertEquals(Answer.KEEP, judge(100, 60, held = kept, at = now + DAY_MS - 1).held?.answer)
        assertNull(judge(100, 60, held = kept, at = now + DAY_MS).held!!.answer)
        assertNull(judge(100, 61, held = kept).held!!.answer)
        assertEquals(0, judge(100, 60, held = kept, at = now + DAY_MS).went())
    }

    @Test fun `delete goes, for those songs or fewer`() {
        val yes = Held(songs(0, 60), listOf("Mix"), now, Answer.DELETE, now)
        assertEquals(60, judge(100, 60, held = yes).went())
        assertNull(judge(100, 60, held = yes).held)
        assertEquals(55, judge(100, 55, held = yes).went())
        assertEquals(0, judge(100, 61, held = yes).went())
    }

    @Test fun `with nobody to ask it waits a day`() {
        val first = judge(100, 60, nobody = true)
        assertEquals(0, first.went())
        assertEquals(0, judge(100, 60, nobody = true, held = first.held, at = now + DAY_MS - 1).went())
        assertEquals(60, judge(100, 60, nobody = true, held = first.held, at = now + DAY_MS).went())
        // A clock put back starts the wait again.
        assertEquals(now - DAY_MS, judge(100, 60, nobody = true, held = first.held, at = now - DAY_MS).held!!.since)
    }

    @Test fun `the server having them again withdraws it, unless something couldn't be asked`() {
        val asked = Held(songs(0, 60), listOf("Mix"), now)
        assertNull(judge(100, 0, held = asked).held)
        val unsure = DeletionRules.judge(emptyList(),
            Theirs(mapOf("p" to songs(0, 100)), mapOf("p" to "Mix"), songs(0, 100), held = asked, failed = setOf("p"), now = now))
        assertEquals(asked, unsure.held)
    }

    @Test fun `a song another playlist still wants isn't lost, and a playlist that's gone is`() {
        val claims = mapOf("p" to songs(0, 60), "q" to songs(0, 60))
        fun of(vararg w: Wanted) = DeletionRules.judge(w.toList(), Theirs(claims, emptyMap(), songs(0, 60), now = now))
        assertEquals(listOf("p"), of(Wanted.Gone("p")).gone)
        assertEquals(emptyList<String>(), of(Wanted.Gone("p"), Wanted.Gone("q")).gone)
        // Moved to the other in the same pass.
        val moved = DeletionRules.judge(listOf(Wanted.Gone("p"), Wanted.Change("q", songs(0, 60), emptySet())),
            Theirs(mapOf("p" to songs(0, 60), "q" to emptySet()), emptyMap(), songs(0, 60), now = now))
        assertEquals(listOf("p"), moved.gone)
    }
}
