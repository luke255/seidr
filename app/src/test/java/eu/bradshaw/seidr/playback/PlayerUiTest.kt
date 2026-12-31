package eu.bradshaw.seidr.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Song radio from the song that's playing. */
class PlayerUiTest {
    private fun list(songs: String, name: String) = songs.mapIndexed { i, c -> QueueEntry("$c|$name", "$c", "$c", "", "", ctxIndex = i, ctxName = name) }
    private fun added(songs: String) = songs.map { QueueEntry("$it|added", "$it", "$it", "", "", user = true) }
    private fun List<QueueEntry>.says() = joinToString("") { it.songId }

    @Test fun `what's playing plays on into what begins with it`() {
        val old = list("abcdef", "Album")
        val ui = PlayerUi(queue = old.take(4) + added("xy") + old.drop(4), index = 3)
        val next = ui.carryingOn(list("dqrs", "Radio"))!!
        assertEquals("dxyqrs", next.says())
        assertEquals(old[3], next[0])
        // Numbered on from its place, so undoing a shuffle puts them after it, in order.
        assertEquals(listOf(4, 5, 6), next.drop(3).map { it.ctxIndex })
        assertEquals("Radio", PlayerUi(queue = next, index = 0).contextName)
        assertEquals("Radio", PlayerUi(queue = next, index = 5).contextName)
    }

    @Test fun `one that was added by hand can begin it`() {
        val next = PlayerUi(queue = list("ab", "Album").take(1) + added("xy") + list("ab", "Album").drop(1), index = 1).carryingOn(list("xqr", "Radio"))!!
        assertEquals("xyqr", next.says())
        assertEquals(listOf(1, 2), next.drop(2).map { it.ctxIndex })
    }

    @Test fun `another song's starts afresh`() {
        assertNull(PlayerUi(queue = list("abc", "Album"), index = 1).carryingOn(list("aqr", "Radio")))
        assertNull(PlayerUi().carryingOn(list("aqr", "Radio")))
    }
}
