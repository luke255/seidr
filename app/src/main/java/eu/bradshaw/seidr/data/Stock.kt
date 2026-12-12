package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.db.SourceType

/**
 * The built-in playlists. They aren't on the server: Loved is the starred
 * songs, the others are worked out from this login's own plays ([StockRules],
 * [StockSource]). [key] is theirs everywhere one is kept (stars, last played,
 * the car), so it never changes; real playlist ids never look like these.
 */
enum class Stock(val key: String) {
    LOVED("loved"),
    /** The most played, ever. */
    ANTHEMS("anthems"),
    /** The most played lately. */
    HOT("hot"),
    /** Played a lot once, but not for a long while. */
    REDISCOVER("rediscover");

    /** Its download source's id. */
    val sourceId: String get() = if (this == LOVED) SourceType.STARRED_ID else SourceType.sourceId(SourceType.STOCK, key)

    companion object {
        /** The ones worked out from plays. */
        val PLAYED = entries - LOVED
        fun of(key: String?): Stock? = entries.find { it.key == key }
    }
}

/** What goes in the played [Stock] playlists, and in what order. Pure, so `StockRulesTest` can pin it down. */
object StockRules {
    /** Songs in each. */
    const val SIZE = 50
    private const val DAY_MS = 24 * 60 * 60_000L
    /** Hot looks back this far. */
    const val HOT_MS = 90 * DAY_MS
    /** Rediscover wants songs left alone this long. */
    const val REST_MS = 182 * DAY_MS
    /** One play is trying a song out: Anthems and Hot need a second. */
    const val AGAIN = 2L
    /** "Played a lot", for Rediscover. */
    const val A_LOT = 5L

    /** One song's plays, all time. [last] is null when the server doesn't know. Times are epoch ms. */
    data class Played(val songId: String, val plays: Long, val last: Long?)

    /** One play in the server's log. */
    data class Play(val songId: String, val at: Long)

    /** The fewest plays [stock] takes: further down the ranking there's nothing for it. */
    fun least(stock: Stock): Long = if (stock == Stock.REDISCOVER) A_LOT else AGAIN

    /** Whether [p] belongs in [stock] (Anthems or Rediscover), however it ranks. */
    fun fits(stock: Stock, p: Played, now: Long): Boolean = p.plays >= least(stock) &&
        // A last play nobody knows can't be called long ago.
        (stock != Stock.REDISCOVER || (p.last != null && p.last <= now - REST_MS))

    /** Most played first; between equals, the one played last. The id settles the rest, so the cut at [SIZE] holds still. */
    fun rank(songs: List<Played>): List<Played> =
        songs.sortedWith(compareByDescending<Played> { it.plays }.thenByDescending { it.last ?: 0L }.thenBy { it.songId })

    /**
     * Whether [found] already holds [stock]'s whole top [SIZE], the ranking having been read
     * down to songs of [lowest] plays. Every song level with the last one in has to be seen first.
     */
    fun settled(stock: Stock, found: List<Played>, lowest: Long): Boolean =
        lowest < least(stock) || (found.size >= SIZE && lowest < found.map { it.plays }.sortedDescending()[SIZE - 1])

    /** Hot's songs, best first, from the log (which may reach further back than it needs). */
    fun hot(log: List<Play>, now: Long): List<Played> = rank(
        log.filter { it.at > now - HOT_MS }.groupBy { it.songId }
            .map { (id, plays) -> Played(id, plays.size.toLong(), plays.maxOf { it.at }) }
            .filter { it.plays >= AGAIN },
    )
}
