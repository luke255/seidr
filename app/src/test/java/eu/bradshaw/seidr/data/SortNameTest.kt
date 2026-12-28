package eu.bradshaw.seidr.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** Linux's `sort_name.rs` has the same cases. */
class SortNameTest {
    @After fun restore() = SortName.listen(null)

    @Test fun theIsIgnored() {
        assertEquals("Beatles", SortName.title("The Beatles"))
        assertEquals("Beatles", SortName.title("the  Beatles"))
        assertEquals("Perfect Circle", SortName.title("A Perfect Circle"))
        assertEquals("Fabulosos Cadillacs", SortName.title("Los Fabulosos Cadillacs"))
        assertEquals("90s", SortName.playlist("The 90s"))
    }

    @Test fun onlyAWholeWordWithSomethingAfterIt() {
        for (same in listOf("Theory of a Deadman", "Thea", "The", "A", "Abba", "")) assertEquals(same, SortName.title(same))
        assertEquals("The", SortName.title("The The"))
        assertEquals("The ", SortName.playlist("The "))
    }

    @Test fun punctuationInFrontIsIgnoredButNotForPlaylists() {
        assertEquals("And Justice for All", SortName.title("...And Justice for All"))
        assertEquals("What's the Story", SortName.title("(What's the Story"))
        assertEquals("Burbs", SortName.title("The 'Burbs"))
        assertEquals("Wall", SortName.title("“The Wall"))
        assertEquals("!!!", SortName.title("!!!"))
        assertEquals("\$uicideboy\$", SortName.title("\$uicideboy\$"))
        assertEquals("!First", SortName.playlist("!First"))
    }

    @Test fun theServersOwnListWins() {
        SortName.listen("Die Der Das")
        assertEquals("Ärzte", SortName.title("Die Ärzte"))
        assertEquals("The Beatles", SortName.title("The Beatles"))
        SortName.listen("")
        assertEquals("The Beatles", SortName.title("The Beatles"))
    }

    @Test fun sorts() {
        assertEquals(listOf("ABBA", "The Beatles", "Cher", "Los Lobos"), listOf("Los Lobos", "Cher", "The Beatles", "ABBA").sortedWith(titleOrder { it }))
    }
}
