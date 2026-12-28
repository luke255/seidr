package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Playlist
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenListsTest {
    private fun list(name: String, owner: String?) = Playlist("1", name, owner = owner)

    @Test fun `somebody's told until one of their own is there`() {
        assertTrue(HiddenLists.newTo(emptyList(), "sam"))
        assertTrue(HiddenLists.newTo(listOf(list("Mornings", "sam"), list("Seidr: Wrapped! 2026 (sam)", "sam"), list("Seidr: Listening", "ann")), "sam"))
        for (name in listOf("Seidr: Listening", "Seidr: Profile", "Seidr: Settings", "Seidr: Queue"))
            assertFalse(name, HiddenLists.newTo(listOf(list("Mornings", "ann"), list(name, "Sam")), " sam"))
        // A server that doesn't say whose they are.
        assertFalse(HiddenLists.newTo(listOf(list("Seidr: Profile", null)), "sam"))
    }
}
