package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Playlist
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The same cases as Linux's `featured` tests: the two read each other's entries. */
class FeaturedRulesTest {
    private val today = LocalDate.of(2026, 12, 10)
    private val now = 1_800_000_000_000L
    private val day = 24 * 60 * 60_000L
    private fun list(id: String, owner: String = "luke", public: Boolean = true) = Playlist(id, id, owner = owner, public = public)
    private fun said(vararg s: Pair<String, Any>): Map<String, JsonElement> = s.associate { (k, v) -> k to if (v is Long) JsonPrimitive(v) else JsonPrimitive(v as String) }
    private fun wrapped(year: Int, final: Boolean = true) = Wrapped(year, Playlist("w$year", "Wrapped! $year"), WrappedStats(final = final))

    private fun items(
        lists: List<Playlist>, said: Map<String, Map<String, JsonElement>>, hidden: Set<String> = emptySet(),
        wrapped: List<Wrapped> = emptyList(), played: Set<Int> = emptySet(), news: List<Announcement> = emptyList(), on: LocalDate = today,
    ) = FeaturedRules.items(lists, said, hidden, wrapped, played, news, on, now)

    @Test fun `a season has both its days in it`() {
        val yule = Season.parse("11-25/12-25")!!
        assertEquals("11-25/12-25", yule.toString())
        assertNull(yule.began(LocalDate.of(2026, 11, 24)))
        assertEquals(2026, yule.began(LocalDate.of(2026, 11, 25)))
        assertEquals(2026, yule.began(LocalDate.of(2026, 12, 25)))
        assertNull(yule.began(LocalDate.of(2026, 12, 26)))
    }

    @Test fun `a season over New Year is one season`() {
        val winter = Season.parse("12-20/01-06")!!
        assertEquals(2026, winter.began(LocalDate.of(2026, 12, 31)))
        assertEquals(2026, winter.began(LocalDate.of(2027, 1, 6)))
        assertNull(winter.began(LocalDate.of(2027, 1, 7)))
    }

    @Test fun `what isn't a season is none`() {
        for (s in listOf(null, "", "12-25", "13-01/01-01", "02-30/03-01", "1-1/2-2", "11-25/12-25 ")) assertNull(s, Season.parse(s))
        assertEquals(2027, Season.parse("02-29/03-01")!!.began(LocalDate.of(2027, 3, 1)))
    }

    @Test fun `hidden, a season is back the next year`() {
        val said = mapOf("luke" to said("season.yule" to "11-25/12-25"))
        val one = items(listOf(list("yule")), said).single()
        assertEquals(listOf("season:yule:2026"), one.hides)
        assertEquals(emptyList<Featured>(), items(listOf(list("yule")), said, one.hides.toSet()))
        assertEquals(1, items(listOf(list("yule")), said, one.hides.toSet(), on = today.plusYears(1)).size)
        assertEquals(emptyList<Featured>(), items(listOf(list("yule")), said, on = LocalDate.of(2026, 7, 1)))
    }

    @Test fun `only its owner says what a playlist is`() {
        val said = mapOf("mallory" to said("season.yule" to "11-25/12-25", "featured.yule" to now + day))
        assertEquals(emptyList<Featured>(), items(listOf(list("yule")), said))
        assertEquals(1, items(listOf(list("yule", owner = "Mallory")), said).size)
    }

    @Test fun `a week of being featured ends, and is never longer`() {
        fun until(at: Long, public: Boolean = true) = items(listOf(list("mix", public = public)), mapOf("luke" to said("featured.mix" to at))).size
        assertEquals(1, until(now + 7 * day))
        assertEquals(0, until(now))
        assertEquals(0, until(now + 30 * day))
        assertEquals("nobody else can open it", 0, until(now + day, public = false))
    }

    @Test fun `featured and in season, it's there once and hidden once`() {
        val said = mapOf("luke" to said("season.a" to "12-01/12-31", "featured.a" to now + day, "season.b" to "12-01/12-31", "featured.c" to now + 2 * day))
        val got = items(listOf(list("a"), list("b"), list("c")), said)
        assertEquals(listOf("c", "a", "b"), got.map { it.key })
        assertEquals(listOf("featured:a:${now + day}", "season:a:2026"), got[1].hides)
        assertEquals(listOf("c", "b"), items(listOf(list("a"), list("b"), list("c")), said, got[1].hides.toSet()).map { it.key })
    }

    @Test fun `this season's Wrapped! comes first, until February`() {
        val news = Announcement("n", 0, 0, Audience())
        val said = mapOf("luke" to said("featured.a" to now + day))
        val got = items(listOf(list("a")), said, wrapped = listOf(wrapped(2026), wrapped(2025)), news = listOf(news))
        assertEquals(listOf("wrapped", "news", "a"), got.map { it.key })
        assertTrue((got[0] as Featured.Year).banner)
        assertFalse((items(emptyList(), said, wrapped = listOf(wrapped(2026)), played = setOf(2026)).single() as Featured.Year).banner)
        assertEquals(1, items(emptyList(), said, wrapped = listOf(wrapped(2026)), on = LocalDate.of(2027, 1, 31)).size)
        assertEquals(0, items(emptyList(), said, wrapped = listOf(wrapped(2026)), on = LocalDate.of(2027, 2, 1)).size)
        assertEquals(0, items(emptyList(), said, setOf("wrapped:2026"), listOf(wrapped(2026))).size)
        assertEquals("still being counted", 0, items(emptyList(), said, wrapped = listOf(wrapped(2026, final = false))).size)
        assertEquals(0, items(emptyList(), said, setOf("news:n"), news = listOf(news)).size)
    }

    @Test fun `everyone's come from their profiles, and one's own from here`() {
        fun profile(owner: String, name: String, value: String) = Playlist("p$owner", "Seidr: Profile", owner = owner, public = true,
            comment = SyncedRules.encode(SyncedComment(SyncedDoc(set = mapOf(name to SyncedValue(JsonPrimitive(value), 5), "theme" to SyncedValue(JsonPrimitive("red"), 5))))))
        val got = FeaturedRules.everyones(listOf(profile("Alice", "season.a", "01-01/01-02"), profile("luke", "season.b", "01-01/01-02")), "Luke",
            said("season.c" to "02-02/02-03", "hide.x" to "y"))
        assertEquals(mapOf("alice" to said("season.a" to "01-01/01-02"), "luke" to said("season.c" to "02-02/02-03")), got)
    }

    @Test fun `an announcement is for who it says`() {
        val anyone = Reader(admin = false, kid = false, guest = false, tv = false, since = 0)
        fun Audience.has(r: Reader) = includes(r, today)
        assertTrue(Audience().has(anyone))
        assertFalse(Audience().has(anyone.copy(kid = true)))
        assertTrue(Audience(kids = true).has(anyone.copy(kid = true)))
        assertFalse(Audience(kids = true).has(anyone.copy(guest = true)))
        assertFalse(Audience(admins = true).has(anyone))
        assertTrue(Audience(admins = true).has(anyone.copy(admin = true)))
        assertFalse(Audience(tv = false).has(anyone.copy(tv = true)))
        assertFalse(Audience(tv = true).has(anyone))
        assertTrue(Audience(until = today).has(anyone))
        assertFalse(Audience(until = today.minusDays(1)).has(anyone))
        // 1.22.1, then 1.23.0's first beta and 1.23.0 itself.
        assertTrue(Audience(hadBefore = "1.23.0").has(anyone.copy(since = 1_220_199)))
        assertFalse(Audience(hadBefore = "1.23.0").has(anyone.copy(since = 1_230_001)))
        assertFalse(Audience(hadBefore = "1.23.0").has(anyone.copy(since = 1_230_099)))
    }

    @Test fun `every announcement has its own id, and a version that reads`() {
        assertEquals(Announcements.ALL.size, Announcements.ALL.map { it.id }.toSet().size)
        for (a in Announcements.ALL) a.audience.includes(Reader(admin = true, kid = false, guest = false, tv = false, since = 0), today)
    }

    @Test fun `the Wrapped folder has them all, and is as recent as the latest played`() {
        assertNull(WrappedRules.folder(emptyList()))
        val years = listOf(wrapped(2026), wrapped(2025))
        assertEquals(2, WrappedRules.folder(years)!!.songCount)
        assertEquals(mapOf("w2025" to 7L, "x" to 9L, WrappedRules.FOLDER to 7L), WrappedRules.lastPlayed(mapOf("w2025" to 7L, "x" to 9L), years))
        assertEquals(mapOf("x" to 9L), WrappedRules.lastPlayed(mapOf("x" to 9L), years))
    }
}
