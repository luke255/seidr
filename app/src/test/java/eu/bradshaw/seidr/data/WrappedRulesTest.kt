package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class WrappedRulesTest {
    private val today = LocalDate.of(2026, 12, 3)

    private val full = """{"wrapped":1,"year":2026,"from":"2026-01-01","to":"2026-11-30","final":true,"minutes":21600,"plays":6000,
        "songs":900,"artists":250,"genres":48,
        "topSongs":[{"title":"One","artist":"A","plays":8,"id":"s1"},{"title":"Two","artist":"B","plays":7,"id":"s2"}],
        "topArtists":[{"id":"a1","name":"A","plays":97,"minutes":380},{"id":"a2","name":"B","plays":80}],
        "topAlbums":[{"id":"al1","name":"Alb","artist":"A","plays":60}],
        "topGenres":[{"name":"Rock","plays":210}],
        "months":[1810,1650,2040,1720,1900,2210,2350,2080,1760,1930,2150,0],
        "topDay":{"date":"2026-07-18","minutes":312}}"""

    private fun pl(name: String = "Seidr: Wrapped! 2026 (sam)", comment: String? = full, owner: String? = "sam") =
        Playlist("p", name, comment = comment, owner = owner)

    private fun stats(json: String) = WrappedRules.stats("""{"wrapped":1,$json}""", 2026)

    @Test fun readsAWholeOne() {
        val w = WrappedRules.read(pl(), today)!!
        assertEquals(2026, w.year)
        assertEquals("Wrapped! 2026", w.name)
        val s = w.stats
        assertEquals(21600L, s.minutes)
        assertEquals(48L, s.genres)
        assertEquals(WrappedTop("s1", "One", "A", 8), s.topSongs[0])
        assertEquals(LocalDate.of(2026, 7, 18) to 312L, s.topDay)
        // December isn't covered, so it has no bar.
        assertEquals(YearMonth.of(2026, 1) to 1810L, s.months.first())
        assertEquals(YearMonth.of(2026, 11) to 2150L, s.months.last())
        assertEquals(WrappedPage.entries, WrappedRules.pages(s))
    }

    @Test fun onlyTheNamedOwnersCounts() {
        assertNotNull(WrappedRules.read(pl(owner = "SAM"), today))
        assertNull(WrappedRules.read(pl(owner = "alex"), today))
        // A server that doesn't say who owns what shows only the login's own.
        assertNotNull(WrappedRules.read(pl(owner = null), today))
    }

    @Test fun otherNamesAndYearsToComeAreOrdinary() {
        for (n in listOf("Wrapped! 2026 (sam)", "Seidr: Wrapped! 26 (sam)", "Seidr: Wrapped! 2026", "Seidr: Wrapped! 2026 ()",
            "My Seidr: Wrapped! 2026 (sam)", "Seidr: Wrapped! 2027 (sam)", "Seidr: Wrapped! 0000 (sam)")) assertNull(n, WrappedRules.read(pl(n), today))
        assertNotNull(WrappedRules.read(pl("Seidr: Wrapped! 2026 (sam (work))", owner = "sam (work)"), today))
    }

    @Test fun unreadableStatsLeaveAnOrdinaryPlaylist() {
        for (c in listOf(null, "", "Your 2026: 50 plays", "{", "[]", "{}", "null", """{"wrapped":1}""", """{"wrapped":2,"minutes":5}""",
            """{"minutes":5}""", """{"wrapped":1,"minutes":0,"topSongs":[]}""", """{"wrapped":{},"minutes":5}""",
            """{"wrapped":1,"minutes":5,"x":"${"a".repeat(70_000)}"}""", "{\"a\":".repeat(10_000))) {
            assertNull(c?.take(60), WrappedRules.read(pl(comment = c), today))
        }
    }

    @Test fun aBadFieldDropsOnlyItsPage() {
        val s = stats(""""minutes":"lots","final":"maybe","genres":-3,"topSongs":{"a":1},"topArtists":[7,null,{"id":"x"},{"name":"  "},{"name":"A","plays":"12"}],
            "topAlbums":"none","topGenres":[{"name":"Rock","plays":null}],"months":[1,2,3],"topDay":{"date":"3rd Feb","minutes":9},"from":"2025-01-01","to":5""")!!
        assertNull(s.minutes)
        assertNull(s.genres)
        assertTrue(s.final)
        assertEquals(listOf(WrappedTop(null, "A", null, 12)), s.topArtists)
        assertEquals(listOf(WrappedTop(null, "Rock")), s.topGenres)
        assertNull(s.topDay)
        assertNull(s.from)
        assertNull(s.to)
        assertEquals(listOf(WrappedPage.INTRO, WrappedPage.GENRES, WrappedPage.ARTISTS, WrappedPage.SUMMARY), WrappedRules.pages(s))
    }

    @Test fun oddNumbersAndTextAreTamed() {
        assertEquals(21600L, stats(""""minutes":"21600.7"""")!!.minutes)
        assertNull(stats(""""minutes":1e300"""))
        assertNull(stats(""""minutes":"NaN""""))
        val s = stats(""""topSongs":[${(1..9).joinToString(",") { """{"title":"T\n$it${"x".repeat(500)}"}""" }}]""")!!
        assertEquals(5, s.topSongs.size)
        assertTrue(s.topSongs.all { it.name.length <= 200 && '\n' !in it.name })
    }

    @Test fun monthsNeedTwelveAndMoreThanOneWithAny() {
        val zeros = "0,".repeat(10)
        assertNull(stats(""""months":[${zeros}5,0]"""))
        assertEquals(12, stats(""""months":[${zeros}5,6]""")!!.months.size)
        assertNull(stats(""""months":[${zeros}5,-6]"""))
        // Dates the wrong way round say nothing.
        assertEquals(12, stats(""""from":"2026-11-30","to":"2026-01-02","months":[${zeros}5,6]""")!!.months.size)
    }

    @Test fun currentUntilTheEndOfJanuary() {
        assertTrue(WrappedRules.isCurrent(2026, LocalDate.of(2027, 1, 31)))
        assertFalse(WrappedRules.isCurrent(2026, LocalDate.of(2027, 2, 1)))
    }

    @Test fun provisionalNumbersSaySo() {
        assertFalse(stats(""""final":false,"minutes":5""")!!.final)
        assertTrue(stats(""""minutes":5""")!!.final)
    }

    @Test fun topSongsFallBackToThePlaylistsFirst() {
        val w = WrappedRules.read(pl(comment = """{"wrapped":1,"minutes":5}"""), today)!!
        val s = WrappedRules.statsFor(w, (1..7).map { Song("s$it", "T$it", artist = "A$it") }, null)
        assertEquals((1..5).map { WrappedTop("s$it", "T$it", "A$it") }, s.topSongs)
        assertTrue(WrappedPage.TOP_SONG in WrappedRules.pages(s))
    }

    @Test fun aKidSeesOnlyWhatsApproved() {
        val w = WrappedRules.read(pl(), today)!!
        val rules = KidRules(KidLists(approved = listOf(KidSong("s2", "al9", listOf("a2")))))
        val s = WrappedRules.statsFor(w, emptyList(), rules)
        assertEquals(listOf("s2"), s.topSongs.map { it.id })
        assertEquals(listOf("a2"), s.topArtists.map { it.id })
        assertTrue(s.topAlbums.isEmpty())
    }

    @Test fun displayNameLeavesOthersAlone() {
        assertEquals("Wrapped! 2026", WrappedRules.displayName("Seidr: Wrapped! 2026 (sam)"))
        assertEquals("Mix", WrappedRules.displayName("Mix"))
    }
}
