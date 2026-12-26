package eu.bradshaw.seidr.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenQueueTest {
    private fun e(song: String, slot: Int = 0) = QueueEntry("$song|$slot", song, song, "", "")
    private fun keys(vararg songs: String) = songs.map { "$it|0" }

    /** Hides [bad] from [songs] the way PlaybackService does; returns what's left and the hidden entries. */
    private fun hide(songs: List<String>, bad: Set<String>): Pair<List<String>, List<HiddenEntry>> {
        val k = songs.map { "$it|0" }
        val plan = HiddenQueue.hide(k, bad)
        val hidden = plan.map { (i, prev, next) -> HiddenEntry(e(songs[i]), prev, next) }
        val gone = plan.map { it.first }.toSet()
        return k.filterIndexed { i, _ -> i !in gone } to hidden
    }

    @Test fun hidesBadSongsWithTheirNeighbours() {
        val (left, hidden) = hide(listOf("a", "x", "b", "y", "z", "c"), setOf("x", "y", "z"))
        assertEquals(keys("a", "b", "c"), left)
        assertEquals(listOf("a|0" to "b|0", "b|0" to "c|0", "b|0" to "c|0"), hidden.map { it.prevKey to it.nextKey })
    }

    @Test fun fixedSongsGoBackInOrder() {
        val (left, hidden) = hide(listOf("a", "x", "y", "b"), setOf("x", "y"))
        val r = HiddenQueue.restore(left, hidden, emptySet())
        assertEquals(keys("a", "x", "y", "b"), r.keys)
        assertEquals(emptyList<HiddenEntry>(), r.hidden)
    }

    @Test fun oneFixedAtATimeStillLandsInOrder() {
        val (left, hidden) = hide(listOf("a", "x", "y", "b"), setOf("x", "y"))
        val first = HiddenQueue.restore(left, hidden, setOf("x"))
        assertEquals(keys("a", "y", "b"), first.keys)
        val second = HiddenQueue.restore(first.keys, first.hidden, emptySet())
        assertEquals(keys("a", "x", "y", "b"), second.keys)
    }

    @Test fun fallsBackToTheNextNeighbour() {
        val (left, hidden) = hide(listOf("a", "x", "b"), setOf("x"))
        val r = HiddenQueue.restore(left - "a|0", hidden, emptySet())
        assertEquals(keys("x", "b"), r.keys)
    }

    @Test fun firstInQueueGoesBackFirst() {
        val (left, hidden) = hide(listOf("x", "y", "a"), setOf("x", "y"))
        assertEquals(keys("x", "y", "a"), HiddenQueue.restore(left, hidden, emptySet()).keys)
    }

    @Test fun aReplacedQueueDropsTheOldHiddenEntries() {
        val (_, hidden) = hide(listOf("a", "x", "b"), setOf("x"))
        val newQueue = keys("p", "q")
        assertEquals(newQueue, HiddenQueue.restore(newQueue, hidden, emptySet()).keys)
        assertEquals(emptyList<HiddenEntry>(), HiddenQueue.restore(newQueue, hidden, setOf("x")).hidden)
    }

    @Test fun stillBadStaysHidden() {
        val (left, hidden) = hide(listOf("a", "x", "b"), setOf("x"))
        val r = HiddenQueue.restore(left, hidden, setOf("x"))
        assertEquals(left, r.keys)
        assertEquals(hidden, r.hidden)
    }

    @Test fun aWhollyBadQueueOnlyReturnsToAnEmptyQueue() {
        val (left, hidden) = hide(listOf("x"), setOf("x"))
        assertEquals(keys("x"), HiddenQueue.restore(left, hidden, emptySet()).keys)
        assertEquals(keys("p"), HiddenQueue.restore(keys("p"), hidden, emptySet()).keys)
    }

    @Test fun anEntryThatCameBackWhileHiddenIsRestoredOnce() {
        val songs = listOf("a", "x", "b", "y", "c")
        val (left, hidden) = hide(songs, setOf("x", "y"))
        // The whole queue's put back behind its back, and hidden again.
        val twice = HiddenQueue.add(songs.map { "$it|0" }, hidden, hide(songs, setOf("x", "y")).second)
        assertEquals(2, twice.size)
        assertEquals(keys("a", "x", "b", "y", "c"), HiddenQueue.restore(left, twice, emptySet()).keys)
        // Or it's still there as they're restored; and a list saved by an older version.
        assertEquals(keys("a", "x", "b", "y", "c"), HiddenQueue.restore(keys("a", "x", "b", "y", "c"), hidden, emptySet()).keys)
        assertEquals(keys("a", "x", "b", "y", "c"), HiddenQueue.restore(left, hidden + hidden, emptySet()).keys)
    }

    /** [hide] again, on a queue that's lost some already. */
    private fun more(left: List<String>, hidden: List<HiddenEntry>, bad: String): Pair<List<String>, List<HiddenEntry>> {
        val (l, h) = hide(left.map(::songIdOf), setOf(bad))
        return l to HiddenQueue.add(left, hidden, h)
    }

    @Test fun oneWhoseNeighbourIsHiddenTooStillGoesBack() {
        // The first reported, then the next; and the same from the end. Only the first of the two is fixed.
        for ((first, then) in listOf("a" to "b", "d" to "c", "b" to "c", "c" to "b")) {
            val (l1, h1) = hide(listOf("a", "b", "c", "d"), setOf(first))
            val (l2, h2) = more(l1, h1, then)
            val r = HiddenQueue.restore(l2, h2, setOf(then))
            assertEquals("$first, $then", keys("a", "b", "c", "d") - "$then|0", r.keys)
            assertEquals("$first, $then", keys("a", "b", "c", "d"), HiddenQueue.restore(r.keys, r.hidden, emptySet()).keys)
        }
    }

    @Test fun aQueueHiddenWholeDoesntComeBackIntoALaterOne() {
        val (left, first) = hide(listOf("a", "b"), setOf("a", "b"))
        assertEquals(emptyList<String>(), left)
        // Another is started, and that's hidden whole too.
        val kept = HiddenQueue.ofThis(keys("x", "y"), first)
        val all = HiddenQueue.add(keys("x", "y"), kept, hide(listOf("x", "y"), setOf("x", "y")).second)
        assertEquals(keys("x", "y"), HiddenQueue.restore(emptyList(), all, emptySet()).keys)
        // Still there while nothing's taken its place.
        assertEquals(first, HiddenQueue.ofThis(emptyList(), first))
    }

    @Test fun aQueueHiddenWholeComesBackAPieceAtATime() {
        val (_, hidden) = hide(listOf("a", "b", "c"), setOf("a", "b", "c"))
        val r = HiddenQueue.restore(emptyList(), hidden, setOf("a", "c"))
        assertEquals(keys("b"), r.keys)
        assertEquals(keys("a", "b", "c"), HiddenQueue.restore(r.keys, HiddenQueue.ofThis(r.keys, r.hidden), emptySet()).keys)
    }

    @Test fun anyOrderOfHidingAndFixingEndsUpAsItWas() {
        val random = java.util.Random(3)
        repeat(2_000) { n ->
            val songs = (0 until 1 + random.nextInt(7)).map { "s$it" }
            var left = songs.map { "$it|0" }
            var hidden = emptyList<HiddenEntry>()
            val bad = mutableSetOf<String>()
            fun hideNow() {
                val plan = HiddenQueue.hide(left, bad)
                hidden = HiddenQueue.add(left, HiddenQueue.ofThis(left, hidden), plan.map { (i, p, q) -> HiddenEntry(e(songIdOf(left[i])), p, q) })
                left = left - plan.map { left[it.first] }.toSet()
            }
            repeat(3) { bad += songs.filter { random.nextInt(3) == 0 }; hideNow() }
            // A few at a time, then all.
            while (bad.isNotEmpty()) {
                bad -= bad.filter { random.nextInt(2) == 0 }.toSet()
                val r = HiddenQueue.restore(left, hidden, bad)
                left = r.keys
                hidden = r.hidden
                assertEquals("$n", songs.filter { it !in bad }.map { "$it|0" }, left)
                hideNow()
            }
        }
    }

    /** As PlaybackService does: out, then in, at the same place. */
    private fun run(old: List<String>, new: List<String>, current: String?): List<String> {
        val q = old.toMutableList()
        val edits = HiddenQueue.edits(old, new, current)
        assertTrue(edits.size <= 3)
        val next = old.drop(old.indexOf(current) + 1).firstOrNull { it in new }.takeIf { current != null }
        for (e in edits) {
            assertTrue(q.subList(e.from, e.to).none { it == current || it == next })
            q.subList(e.from, e.to).clear()
            q.addAll(e.from, new.subList(e.newFrom, e.newTo))
        }
        return q
    }

    @Test fun anyNumberOfSongsTakesThreeEdits() {
        val random = java.util.Random(7)
        repeat(500) {
            val all = (0 until random.nextInt(60)).map { "s$it|0" }
            val some = all.filter { random.nextInt(3) > 0 }
            val current = some.takeIf { it.isNotEmpty() }?.let { it[random.nextInt(it.size)] }
            assertEquals(some, run(all, some, current))
            assertEquals(all, run(some, all, current))
        }
        assertEquals(emptyList<HiddenQueue.Edit>(), HiddenQueue.edits(keys("a", "b"), keys("a", "b"), "a|0"))
        // What's next stays as it is, already loaded, when only something later changes.
        assertEquals(listOf(HiddenQueue.Edit(3, 4, 3, 3)), HiddenQueue.edits(keys("a", "b", "c", "x", "d"), keys("a", "b", "c", "d"), "b|0"))
    }
}
