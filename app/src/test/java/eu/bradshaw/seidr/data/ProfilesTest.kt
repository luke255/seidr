package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Playlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilesTest {
    private fun p(name: String, kidOf: String? = null, guest: Boolean = false, pool: String = "main", url: String = "http://music") =
        Profile(pool, url, name, "pw", kidOf, guest)

    @Test fun `the same person at another address is the same account`() {
        val all = ProfileRules.put(listOf(p("Luke")), p("luke ", url = "http://elsewhere"))
        assertEquals(listOf("http://elsewhere"), all.map { it.url })
    }

    @Test fun `the server's spelling is only for show`() {
        val luke = p("luke"); val spelled = luke.copy(spelling = "Luke")
        assertEquals("luke", luke.name)
        assertEquals("Luke", spelled.name)
        assertEquals(luke.id, spelled.id)
        assertEquals(luke.config, spelled.config)
    }

    @Test fun `a playlist is mine however my name is typed`() {
        fun by(owner: String?) = eu.bradshaw.seidr.data.api.Playlist("1", owner = owner)
        assertTrue(by("Luke").ownedBy("luke "))
        assertTrue(by(null).ownedBy("luke"))
        assertFalse(by("Vikki").ownedBy("luke"))
        assertFalse(by("Vikki").ownedBy(null))
    }

    @Test fun `the same name on another server is someone else`() {
        assertEquals(2, ProfileRules.put(listOf(p("luke")), p("luke", pool = "s2")).size)
        assertNotEquals(p("luke").key, p("luke", pool = "s2").key)
    }

    @Test fun `a grown-up's kids and guest are theirs alone`() {
        val luke = p("Luke"); val sam = p("Sam")
        val all = listOf(luke, sam, p("jake", kidOf = "luke"), p("Guest", kidOf = "LUKE", guest = true), p("mia", kidOf = "sam"), p("elsewhere", kidOf = "luke", pool = "s2"))
        assertEquals(listOf("jake", "Guest"), ProfileRules.under(all, luke).map { it.username })
        assertEquals(emptyList<Profile>(), ProfileRules.under(all, all[2]))
    }

    @Test fun `grown-ups come first and the guest last`() {
        val all = listOf(p("Guest", kidOf = "luke", guest = true), p("jake", kidOf = "luke"), p("luke"), p("sam"))
        assertEquals(listOf("luke", "sam", "jake", "Guest"), ProfileRules.shown(all).map { it.username })
    }

    @Test fun `a server is known by its address, however it's written`() {
        val known = mapOf(ProfileRules.urlKey("http://Music.lan:4533/") to "main")
        assertEquals("main", ProfileRules.poolByUrl(known, "http://music.lan:4533"))
        assertNull(ProfileRules.poolByUrl(known, "https://music.example"))
    }

    @Test fun `accounts that couldn't be read come back beside whoever signed in meanwhile`() {
        fun p(name: String, password: String = "x") = Profile(url = "http://s", username = name, password = password)
        val before = listOf(p("ann", "old"), p("bob"), p("cat"))
        val all = ProfileRules.recovered(listOf(p("ann", "new")), before, removed = setOf(p("cat").id))
        assertEquals(listOf("ann", "bob"), all.map { it.username })
        assertEquals("new", all[0].password)
    }

    @Test fun `a new server gets a pool nobody has`() {
        assertEquals("main", ProfileRules.newPool(emptySet()))
        assertEquals("s2", ProfileRules.newPool(setOf("main")))
        assertEquals("s3", ProfileRules.newPool(setOf("main", "s2")))
    }

    @Test fun `most of a sample has to be there`() {
        assertFalse(ProfileRules.sameServer(0, 0))
        assertTrue(ProfileRules.sameServer(1, 1))
        assertFalse(ProfileRules.sameServer(5, 2))
        assertTrue(ProfileRules.sameServer(5, 3))
    }
}

class LockRulesTest {
    @Test fun `what counts as a code`() {
        assertTrue(LockRules.valid(LockKind.PIN, "0420"))
        assertFalse(LockRules.valid(LockKind.PIN, "123"))
        assertFalse(LockRules.valid(LockKind.PIN, "UDLR"))
        assertTrue(LockRules.valid(LockKind.BUTTONS, "UUDD"))
        assertTrue(LockRules.valid(LockKind.BUTTONS, "U"))
        assertFalse(LockRules.valid(LockKind.BUTTONS, ""))
        assertTrue(LockRules.valid(LockKind.BUTTONS, "UDLR".repeat(10)))
        assertTrue(LockRules.valid(LockKind.BUTTONS, "U1r+"))
        assertFalse(LockRules.valid(LockKind.BUTTONS, "UUD "))
    }

    @Test fun `wrong tries earn longer and longer waits`() {
        assertEquals(listOf(0L, 0L, 0L, 0L, 30_000L, 0L), (1..6).map(LockRules::waitAfter))
        assertEquals(60_000L, LockRules.waitAfter(10))
        assertEquals(15 * 60_000L, LockRules.waitAfter(500))
    }

    @Test fun `the same code hashes the same only with the same salt`() {
        val a = ByteArray(16) { 1 }; val b = ByteArray(16) { 2 }
        assertTrue(LockRules.hash("1234", a).contentEquals(LockRules.hash("1234", a)))
        assertFalse(LockRules.hash("1234", a).contentEquals(LockRules.hash("1234", b)))
        assertFalse(LockRules.hash("1234", a).contentEquals(LockRules.hash("1235", a)))
    }

    @Test fun `the same name on a second server has settings of its own`() {
        val first = Profile(url = "http://a", username = "Sam", password = "x")
        val second = first.copy(pool = "s2", url = "http://b")
        assertEquals("sam", first.userKey)
        assertEquals("s2|sam", second.userKey)
        // Their playlists there are still their own.
        val name = ProfileRules.nameInUse(second.config, null)
        assertTrue(Playlist(id = "p", name = "n", owner = "Sam").ownedBy(name))
        assertEquals(setOf("t"), WrappedRules.extras(listOf(Playlist(id = "t", name = WrappedRules.nameFor(2026, "sam"), comment = WrappedRules.UNFINISHED, owner = "Sam")), name!!))
        assertNull(ProfileRules.ownName(first, "theme:sam"))
        assertEquals("theme:s2|sam", ProfileRules.ownName(second, "theme:sam"))
        assertEquals("clean_mode:s2|sam:for_kids", ProfileRules.ownName(second, "clean_mode:sam:for_kids"))
        assertEquals("s2|sam", ProfileRules.ownName(second, "sam"))
        assertEquals("s2|sam/list", ProfileRules.ownName(second, "sam/list"))
        for (other in listOf("theme:samuel", "theme:s2|sam", "wifi_only", "x/sam", "listening_owed:s2|sam")) assertNull(other, ProfileRules.ownName(second, other))
    }
}
