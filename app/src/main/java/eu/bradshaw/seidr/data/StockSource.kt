package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.StockRules.Play
import eu.bradshaw.seidr.data.StockRules.Played
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.isNotFound
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** This server can't say what a [Stock] playlist needs, so there isn't one. */
class StockUnavailableException(message: String) : IOException(message)

/**
 * Works out the played [Stock] playlists from the server, for screens and sync
 * alike, as whichever login is asked for. Navidrome only: its own API ranks
 * songs by this user's plays, and since 0.59 has a log of every play with its
 * time, which Hot needs. Both are each login's own, an admin's included.
 *
 * Strict: it throws rather than return a list it isn't sure is whole, as sync
 * deletes by what it says.
 */
class StockSource(
    private val http: OkHttpClient,
    private val strict: (ServerConfig) -> SubsonicApi,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** One per login, so each keeps its session. */
    private val apis = ConcurrentHashMap<ServerConfig, NavidromeApi>()

    /** For working out several lists at once: what they have in common is fetched once. */
    fun open(config: ServerConfig) = Fetch(apis.getOrPut(config) { NavidromeApi(http) { config } }, strict(config), now())

    class Fetch internal constructor(private val navidrome: NavidromeApi, private val api: SubsonicApi, private val now: Long) {
        /** Songs by plays, most first, as far down as anyone has needed. */
        private val ranking = mutableListOf<Played>()
        private val seen = HashSet<String>()
        private var read = 0
        private var rankingDone = false

        /**
         * [stock]'s songs, best first. [allowed]: only these (a kid's), and the list is filled from further
         * down. [known]: songs whose details needn't be asked for again.
         */
        suspend fun songs(stock: Stock, allowed: ((String) -> Boolean)? = null, known: (String) -> Song? = { null }): List<Song> {
            val ranked = try {
                when (stock) {
                    Stock.LOVED -> throw IllegalArgumentException("Loved isn't worked out from plays")
                    Stock.HOT -> StockRules.hot(log(), now).filter { allowed == null || allowed(it.songId) }
                    Stock.ANTHEMS, Stock.REDISCOVER -> fromRanking(stock, allowed)
                }
            } catch (e: NotNavidromeException) {
                throw StockUnavailableException("not a Navidrome server")
            }
            return details(stock, ranked.map { it.songId }, known)
        }

        private suspend fun fromRanking(stock: Stock, allowed: ((String) -> Boolean)?): List<Played> {
            while (true) {
                val found = ranking.filter { StockRules.fits(stock, it, now) && (allowed == null || allowed(it.songId)) }
                if (rankingDone || ranking.lastOrNull()?.let { StockRules.settled(stock, found, it.plays) } == true) return StockRules.rank(found)
                val page = navidrome.songsByPlays(read, SONGS_PAGE)
                read += page.rows.size
                // Missing files can't play. (They still count towards the page.)
                val rows = page.rows.filterNot { it.missing }.map { Played(it.id, it.plays, it.last) }
                // A server that ignored the order would pass off any songs as the top ones.
                if ((ranking.takeLast(1) + rows).zipWithNext().any { (a, b) -> b.plays > a.plays }) throw IOException("songs out of order")
                // A play meanwhile can push a song onto the next page as well.
                ranking += rows.filter { seen.add(it.songId) }
                if (read >= page.total || page.rows.last().plays == 0L) rankingDone = true
            }
        }

        /** Every play since Hot's cut-off, newest first. */
        private suspend fun log(): List<Play> {
            val out = LinkedHashMap<String, Play>()
            var start = 0
            while (true) {
                val page = try {
                    navidrome.plays(start, LOG_PAGE)
                } catch (e: NavidromeRefusedException) {
                    if (e.code == 404 || e.code == 403) throw StockUnavailableException("no play log on this server") else throw e
                }
                if (page.rows.zipWithNext().any { (a, b) -> b.at > a.at }) throw IOException("plays out of order")
                // By id: a song played meanwhile pushes the last page's end onto this one.
                page.rows.associateTo(out) { it.id to Play(it.songId, it.at) }
                start += page.rows.size
                if (start >= page.total || page.rows.last().at <= now - StockRules.HOT_MS) return out.values.toList()
            }
        }

        /** The first [StockRules.SIZE] of [ids] there still are, as every other list has them. */
        private suspend fun details(stock: Stock, ids: List<String>, known: (String) -> Song?): List<Song> {
            val out = mutableListOf<Song>()
            var rest = ids
            while (out.size < StockRules.SIZE && rest.isNotEmpty()) {
                val next = rest.take(StockRules.SIZE - out.size)
                rest = rest.drop(next.size)
                // The log remembers songs whose files have gone; the ranking says so itself.
                val missing = if (stock == Stock.HOT) navidrome.missingSongs(next) else emptySet()
                out += coroutineScope { (next - missing).map { id -> async { known(id) ?: song(id) } }.awaitAll() }.filterNotNull()
            }
            return out
        }

        /** Null once the server has said twice that there's no such song. Any other trouble throws. */
        private suspend fun song(id: String): Song? {
            repeat(2) {
                try {
                    return api.getSong(id).ok().song ?: throw IOException("no song in response")
                } catch (e: Exception) {
                    if (!e.isNotFound) throw e
                }
            }
            return null
        }
    }

    private companion object {
        /** A song is half a kilobyte on the wire, and the top few hundred usually settle it. */
        const val SONGS_PAGE = 200
        const val LOG_PAGE = 1000
    }
}
