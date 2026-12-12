package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.StockRules.Play
import eu.bradshaw.seidr.data.StockRules.Played
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StockRulesTest {
    private val day = 24 * 60 * 60_000L
    private val now = 2_000 * day
    private fun ago(days: Int) = now - days * day
    private fun ids(l: List<Played>) = l.map { it.songId }

    @Test fun `most played first, then the one played last`() {
        val songs = listOf(Played("old", 5, ago(9)), Played("top", 9, ago(400)), Played("new", 5, ago(1)), Played("unknown", 5, null))
        assertEquals(listOf("top", "new", "old", "unknown"), ids(StockRules.rank(songs)))
    }

    @Test fun `anthems need a second play, whenever it was`() {
        assertTrue(StockRules.fits(Stock.ANTHEMS, Played("a", 2, ago(3000)), now))
        assertTrue(StockRules.fits(Stock.ANTHEMS, Played("a", 2, null), now))
        assertFalse(StockRules.fits(Stock.ANTHEMS, Played("a", 1, ago(1)), now))
    }

    @Test fun `hot counts only the last three months, and needs two plays in them`() {
        val log = listOf(
            Play("twice", ago(1)), Play("twice", ago(80)),
            Play("thrice", ago(50)), Play("thrice", ago(51)), Play("thrice", ago(52)),
            Play("once", ago(2)),
            // Plenty of plays, but only one is recent.
            Play("faded", ago(3)), Play("faded", ago(91)), Play("faded", ago(92)), Play("faded", ago(93)),
        )
        assertEquals(listOf("thrice", "twice"), ids(StockRules.hot(log, now)))
        assertEquals(listOf(3L, 2L), StockRules.hot(log, now).map { it.plays })
        assertTrue(StockRules.hot(emptyList(), now).isEmpty())
    }

    @Test fun `rediscover is songs once played a lot and left for six months`() {
        fun fits(plays: Long, last: Long?) = StockRules.fits(Stock.REDISCOVER, Played("a", plays, last), now)
        assertTrue(fits(5, ago(182)))
        assertFalse("played since", fits(50, ago(181)))
        assertFalse("never a favourite", fits(4, ago(900)))
        assertFalse("nobody knows when", fits(50, null))
    }

    @Test fun `the ranking is read until nothing further down could get in`() {
        val full = (1..50).map { Played("s$it", 10, ago(it)) }
        // Others level with the last one in may still be to come, and one of them played more lately.
        assertFalse(StockRules.settled(Stock.ANTHEMS, full, lowest = 10))
        assertTrue(StockRules.settled(Stock.ANTHEMS, full, lowest = 9))
        assertFalse(StockRules.settled(Stock.ANTHEMS, full.drop(1), lowest = 9))
        // Nothing with so few plays belongs, however short the list.
        assertTrue(StockRules.settled(Stock.ANTHEMS, emptyList(), lowest = 1))
        assertTrue(StockRules.settled(Stock.REDISCOVER, emptyList(), lowest = 4))
        assertFalse(StockRules.settled(Stock.REDISCOVER, emptyList(), lowest = 5))
    }

    @Test fun `keys and source ids stay what they were saved as`() {
        assertEquals(listOf("loved", "anthems", "hot", "rediscover"), Stock.entries.map { it.key })
        assertEquals(listOf("starred:starred", "stock:anthems", "stock:hot", "stock:rediscover"), Stock.entries.map { it.sourceId })
        assertEquals(Stock.HOT, Stock.of("hot"))
        assertEquals(null, Stock.of("63dB76KZZUxZzUtrTZgoAM"))
    }

    @Test fun `stars from a newer version are left out, not mistaken`() {
        val stars = Star.ofStock(mapOf("loved" to "2026-01-01T00:00:00Z", "someday" to "2026-01-02T00:00:00Z"))
        assertEquals(listOf(Star.OfStock(Stock.LOVED, "2026-01-01T00:00:00Z")), stars)
    }
}
