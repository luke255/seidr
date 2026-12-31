package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Playlist
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderRulesTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun nd(id: String, rules: String?, comment: String? = FolderRules.MARK) = NdPlaylist(id, id, "luke", false, rules?.let(::json), false, comment)
    private fun list(id: String, name: String, owner: String = "luke") = Playlist(id, name, owner = owner)

    // Decades > 90s > Alt, Grunge; Decades > 80s; Gym at the top.
    private val lists = listOf(
        list("d", "Decades"), list("90", "Decades - 90s"), list("alt", "Decades - 90s - Alt"), list("gr", "Decades - 90s - Grunge"),
        list("80", "Decades - 80s"), list("gym", "Gym"),
    )
    private val listed = mapOf("d" to listOf("90", "80"), "90" to listOf("alt", "gr"))
    private val tree = FolderTree(lists, listed)

    @Test fun `only a marked playlist of playlists is a folder`() {
        val rules = """{"any":[{"inPlaylist":{"id":"a"}},{"inPlaylist":{"id":"b"}}]}"""
        assertEquals(listOf("a", "b"), FolderRules.children(nd("f", rules)))
        assertNull(FolderRules.children(nd("f", rules, comment = "")))
        assertNull(FolderRules.children(nd("f", null)))
        assertNull(FolderRules.children(nd("f", """{"all":[{"inPlaylist":{"id":"a"}}]}""")))
    }

    @Test fun `a plain folder is a folder that isn't played`() {
        val rules = """{"any":[{"inPlaylist":{"id":"alt"}}]}"""
        assertEquals(listOf("alt"), FolderRules.children(nd("f", rules, FolderRules.PLAIN)))
        val t = FolderTree(lists.map { if (it.id == "90") it.copy(comment = FolderRules.mark(combined = false)) else it }, listed)
        assertTrue(t.isPlain("90"))
        assertFalse(t.isPlain("d"))
        assertFalse(t.isPlain("alt"))
        assertEquals("Decades › 90s", t.path("alt"))
    }

    @Test fun `a folder the server has no cover for borrows one from what's in it`() {
        val t = FolderTree(lists.map { it.copy(coverArt = if (it.id == "alt") "pl-alt" else null) }, listed)
        assertEquals("pl-alt", t.cover("90"))
        assertEquals("pl-alt", t.cover("d"))
        val own = FolderTree(lists.map { it.copy(coverArt = "pl-" + it.id) }, listed)
        assertEquals("pl-d", own.cover("d"))
    }

    @Test fun `one with no picture chosen for it has its nearest folder's`() {
        val all = lists.map { it.copy(coverArt = "pl-" + it.id) }
        val top = FolderTree(all, listed, setOf("d"))
        assertEquals(listOf("pl-d", "pl-d", "pl-d", "pl-gym"), listOf("d", "90", "alt", "gym").map(top::cover))
        assertNull(top.picture("gym"))
        val near = FolderTree(all, listed, setOf("d", "90", "80"))
        assertEquals(listOf("pl-90", "pl-80"), listOf("alt", "80").map(near::picture))
        assertEquals("pl-alt", FolderTree(all, listed, setOf("d", "alt")).cover("alt"))
        assertEquals(all.map { it.id }.toSet() - "gym", top.pictured)
        assertEquals("pl-alt", FolderTree(all, listed).cover("alt"))
    }

    @Test fun `a row of what was played has that, not its folder`() {
        val last = mapOf("alt" to 5L)
        assertEquals(listOf("d", "alt", "gym"), tree.shelf(lists, last).map { it.id })
        assertEquals(listOf("alt", "d", "gym"), PlaylistSort.RECENT.sort(tree.shelf(lists, last), last).map { it.id })
    }

    @Test fun `rules round trip, and an edit leaves the rest alone`() {
        assertEquals(json("""{"any":[{"inPlaylist":{"id":"a"}}]}"""), FolderRules.of(listOf("a")))
        val mixed = json("""{"any":[{"inPlaylist":{"id":"a"}},{"is":{"loved":true}},{"inPlaylist":{"id":"b"}}],"sort":"title","new":1}""")
        assertEquals(json("""{"any":[{"inPlaylist":{"id":"a"}},{"is":{"loved":true}},{"inPlaylist":{"id":"b"}},{"inPlaylist":{"id":"c"}}],"sort":"title","new":1}"""),
            FolderRules.add(mixed, "c"))
        assertEquals(mixed, FolderRules.add(mixed, "a"))
        assertEquals(json("""{"any":[{"is":{"loved":true}},{"inPlaylist":{"id":"b"}}],"sort":"title","new":1}"""), FolderRules.remove(mixed, "a"))
        assertEquals(json("""{"any":[{"inPlaylist":{"id":"x"}},{"inPlaylist":{"id":"y"}},{"is":{"loved":true}},{"inPlaylist":{"id":"b"}}],"sort":"title","new":1}"""),
            FolderRules.replace(mixed, "a", listOf("x", "y", "b")))
    }

    @Test fun `rules never end up empty`() {
        val one = FolderRules.of(listOf("a"))
        assertEquals(one, FolderRules.remove(one, "a"))
    }

    @Test fun `the tree, its names and its paths`() {
        assertEquals("90", tree.parent("alt"))
        assertNull(tree.parent("d"))
        assertEquals("Alt", tree.short("alt"))
        assertEquals("Decades › 90s", tree.path("alt"))
        assertNull(tree.path("gym"))
        assertEquals(listOf("90", "alt", "gr", "80"), tree.descendants("d"))
        assertEquals("Decades - 90s - ", tree.prefixIn("90"))
    }

    @Test fun `a name is only shortened by its own folder's`() {
        val t = FolderTree(listOf(list("f", "Rock"), list("a", "AC - DC - Live"), list("b", "Rock - Live"), list("c", "Rock - Loud")), mapOf("f" to listOf("a", "c")))
        assertEquals("AC - DC - Live", t.short("a"))
        assertEquals("Rock - Live", t.short("b"))
        assertEquals("Loud", t.short("c"))
    }

    @Test fun `loops, strangers and missing playlists are left out`() {
        val t = FolderTree(
            listOf(list("a", "A"), list("b", "B"), list("s", "S"), list("x", "X", owner = "holly")),
            mapOf("a" to listOf("b", "a", "gone", "x"), "b" to listOf("a"), "s" to listOf("s")),
        )
        assertEquals(1, listOf("a", "b").count { t.parent(it) == null })
        assertNull(t.parent("x"))
        assertNull(t.parent("s"))
        listOf("a", "b", "s").forEach { t.descendants(it); t.ancestors(it) }
    }

    @Test fun `in two folders, the one it's named after has it`() {
        val t = FolderTree(listOf(list("f", "One"), list("g", "Two"), list("p", "Two - P")), mapOf("f" to listOf("p"), "g" to listOf("p")))
        assertEquals("g", t.parent("p"))
        assertTrue(t.children("f").isEmpty())
        assertEquals(setOf("f", "g"), t.holders("p").toSet())
    }

    @Test fun `renaming a folder renames everything in it`() {
        assertEquals(
            listOf("90" to "Decades - Nineties", "alt" to "Decades - Nineties - Alt", "gr" to "Decades - Nineties - Grunge"),
            tree.renames("90", "Decades - Nineties"),
        )
        assertTrue(tree.renames("90", "Decades - 90s").isEmpty())
    }

    @Test fun `folders left with nothing go, up to one that has something`() {
        assertTrue(tree.emptied("alt").isEmpty())
        val t = FolderTree(lists, mapOf("d" to listOf("90"), "90" to listOf("alt")))
        assertEquals(listOf("90", "d"), t.emptied("alt"))
        // Moving it up a level leaves something in the outer one.
        assertEquals(listOf("90"), t.emptied("alt", to = "d"))
        assertTrue(t.emptied("gym").isEmpty())
    }

    @Test fun `a playlist already deleted still empties its folder, unless something else is there`() {
        val gone = lists.filter { it.id != "alt" }
        assertEquals(listOf("90"), FolderTree(gone, mapOf("d" to listOf("90", "80"), "90" to listOf("alt"))).emptied("alt", "90"))
        assertTrue(FolderTree(gone, listed).emptied("alt", "90").isEmpty())
    }

    @Test fun `nothing goes inside itself`() {
        assertFalse(tree.canMove("d", "90"))
        assertFalse(tree.canMove("d", "d"))
        assertFalse(tree.canMove("alt", "gym"))
        assertTrue(tree.canMove("90", "d"))
        assertTrue(tree.canMove("gym", "90"))
    }

    @Test fun `a folder is as recent as what's in it`() {
        val last = tree.lastPlayed(mapOf("alt" to 5L, "80" to 9L, "90" to 7L))
        assertEquals(9L, last["d"])
        assertEquals(7L, last["90"])
        assertNull(last["gym"])
    }

    @Test fun `a folder's songs come from the playlists under it`() {
        fun of(text: String) = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
        val rules = mutableMapOf<String, kotlinx.serialization.json.JsonObject?>("alt" to null, "80" to null, "gym" to null)
        rules["d"] = FolderRules.of(listOf("90", "80"))
        rules["90"] = FolderRules.of(listOf("alt", "d", "gone"))
        assertEquals(setOf("gym"), FolderRules.madeOf(rules, "gym"))
        assertEquals(setOf("80", "alt", "gone"), FolderRules.madeOf(rules, "d"))
        // A smart one is its own.
        rules["80"] = of("""{"any":[{"is":{"loved":true}}],"limit":5}""")
        assertEquals(setOf("80", "alt", "gone"), FolderRules.madeOf(rules, "d"))
        // What these have now says nothing of later.
        for (unsure in listOf(
            """{"all":[{"notInPlaylist":{"id":"alt"}}]}""",
            """{"any":[{"inPlaylist":{"id":"alt"}},{"is":{"loved":true}}]}""",
            """{"any":[{"inPlaylist":{"id":"alt"}}],"limit":5}""",
            """{"any":[{"inPlaylist":{"id":"alt"}}],"limitPercent":5}""",
            """{"all":[{"is":{"loved":true}}],"sort":"random"}""",
        )) {
            rules["80"] = of(unsure)
            assertEquals(unsure, null, FolderRules.madeOf(rules, "80"))
            assertEquals(unsure, null, FolderRules.madeOf(rules, "d"))
        }
    }

    /** Linux's folders.rs has the same case. */
    @Test fun `picking a playlist goes through the folders`() {
        val lists = listOf(list("f", "Rock"), list("a", "Rock - Live"), list("g", "Rock - Old"), list("b", "Rock - Old - 70s"), list("e", "Smart"), list("s", "Smart - One"), list("z", "Gym"))
        val t = FolderTree(lists, mapOf("f" to listOf("a", "g"), "g" to listOf("b"), "e" to listOf("s")))
        fun rows(vararg open: String) = t.rows(lists.map { it.id }, setOf("a", "b", "z"), open.toSet()).joinToString(" ") { "${it.id}${it.depth}${if (it.folder) "+" else ""}" }
        // Nothing in Smart can be picked, so it isn't there.
        assertEquals("f0+ z0", rows())
        assertEquals("f0+ a1 g1+ z0", rows("f"))
        assertEquals("f0+ a1 g1+ b2 z0", rows("f", "g"))
        assertEquals("f0+ z0", rows("g"))
    }
}
