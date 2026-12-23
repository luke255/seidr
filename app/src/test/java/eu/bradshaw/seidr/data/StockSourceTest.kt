package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.ResponseStore
import eu.bradshaw.seidr.data.api.SubsonicClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.time.Instant

/** [StockSource] against a pretend Navidrome: what it fetches, and when it refuses to answer. */
class StockSourceTest {
    private val day = 24 * 60 * 60_000L
    private val now = Instant.parse("2026-12-12T12:00:00Z").toEpochMilli()

    private data class S(val id: String, val plays: Int, val daysAgo: Int, val missing: Boolean = false)

    private var songs = listOf<S>()
    /** Song id to days ago, newest first. */
    private var log: List<Pair<String, Int>>? = emptyList()
    private var gone = setOf<String>()
    private var navidrome = true
    /** Another server that answers every address with its web page, as LMS does. */
    private var webPage = false
    /** Rows left off the end of each reply, its total still counting them. */
    private var dropped = 0
    // Songs are asked about several at once.
    private val asked: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    private val server = Interceptor { chain ->
        val url = chain.request().url
        val path = url.encodedPath
        asked += url.encodedPath + "?" + url.encodedQuery
        fun reply(code: Int, body: String, total: Int? = null) = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(code).message("").apply { total?.let { header("X-Total-Count", "$it") } }
            .body(body.toResponseBody("application/json".toMediaType())).build()
        fun page(rows: List<String>): Response {
            val from = url.queryParameter("_start")!!.toInt()
            val part = rows.drop(from).take(url.queryParameter("_end")!!.toInt() - from)
            return reply(200, part.dropLast(dropped).joinToString(",", "[", "]"), rows.size)
        }
        fun row(s: S) = """{"id":"${s.id}","playCount":${s.plays},"missing":${s.missing},"playDate":"${Instant.ofEpochMilli(now - s.daysAgo * day)}"}"""
        when {
            path == "/auth/login" && webPage -> Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("")
                .body("<!DOCTYPE html><html></html>".toResponseBody("text/html; charset=UTF-8".toMediaType())).build()
            path == "/auth/login" -> if (navidrome) reply(200, """{"token":"t"}""") else reply(404, "")
            path == "/api/song" && url.queryParameter("id") != null ->
                reply(200, songs.filter { it.id in url.queryParameterValues("id") }.joinToString(",", "[", "]", transform = ::row))
            path == "/api/song" -> page(songs.map(::row))
            path == "/api/scrobble" -> log?.let { l ->
                page(l.mapIndexed { i, (id, d) -> """{"id":$i,"mediaFileId":"$id","submissionTime":${(now - d * day) / 1000}}""" })
            } ?: reply(404, "")
            path == "/rest/getSong.view" -> url.queryParameter("id")!!.let { id ->
                if (id in gone) reply(200, """{"subsonic-response":{"status":"failed","error":{"code":70,"message":"no"}}}""")
                else reply(200, """{"subsonic-response":{"status":"ok","song":{"id":"$id","title":"Song $id","size":9,"suffix":"flac"}}}""")
            }
            else -> reply(500, "")
        }
    }

    private val config = ServerConfig("http://music.test", "sam", "pw")
    private val http = OkHttpClient.Builder().addInterceptor(server).build()
    private val client = SubsonicClient({ config }, "salt", http, ResponseStore(Files.createTempDirectory("stock").toFile()), ServerStatus(CoroutineScope(Dispatchers.Unconfined)))
    private val source = StockSource(http, client::strictFor) { now }

    private fun get(stock: Stock, allowed: ((String) -> Boolean)? = null) = runBlocking { source.open(config).songs(stock, allowed).map { it.id } }
    private fun fails(stock: Stock) = runCatching { get(stock) }.exceptionOrNull()

    @Test fun `anthems are the top fifty`() {
        songs = (1..300).map { S("s$it", 400 - it, 1) }
        assertEquals((1..50).map { "s$it" }, get(Stock.ANTHEMS))
        assertEquals("the first page settles it", 1, asked.count { it.startsWith("/api/song") })
    }

    @Test fun `a song whose file has gone is passed over`() {
        songs = listOf(S("a", 9, 1), S("b", 8, 1, missing = true), S("c", 7, 1), S("d", 6, 1), S("never", 0, 1))
        gone = setOf("c")
        assertEquals(listOf("a", "d"), get(Stock.ANTHEMS))
        assertEquals("asked twice before believing it", 2, asked.count { "getSong" in it && "id=c" in it })
    }

    @Test fun `rediscover reads on past what's still being played`() {
        songs = (1..250).map { S("s$it", 600 - it, 3) } + S("old", 40, 300) + S("older", 30, 900) + S("few", 4, 900)
        assertEquals(listOf("old", "older"), get(Stock.REDISCOVER))
    }

    @Test fun `a kid's list fills up from further down`() {
        songs = (1..300).map { S("s$it", 400 - it, 1) }
        val ok = get(Stock.ANTHEMS) { it.drop(1).toInt() % 4 == 0 }
        assertEquals((1..50).map { "s${it * 4}" }, ok)
    }

    @Test fun `hot comes from the log, read back three months and no further`() {
        log = (0 until 3000).map { i -> "s${i % 60}" to i / 12 }
        get(Stock.HOT).let { assertEquals(50, it.size) }
        assertEquals(2, asked.count { it.startsWith("/api/scrobble") })
        log = listOf("a" to 1, "b" to 2, "lost" to 3, "lost" to 4, "b" to 5, "a" to 100)
        songs = listOf(S("a", 2, 1), S("b", 2, 2), S("lost", 2, 3, missing = true))
        assertEquals(listOf("b"), get(Stock.HOT))
    }

    @Test fun `without a log there is no hot, but the rest still work`() {
        log = null
        songs = listOf(S("a", 9, 300))
        assertTrue(fails(Stock.HOT) is StockUnavailableException)
        assertEquals(listOf("a"), get(Stock.ANTHEMS))
        assertEquals(listOf("a"), get(Stock.REDISCOVER))
    }

    @Test fun `another kind of server has none`() {
        navidrome = false
        for (s in Stock.PLAYED) assertTrue(fails(s) is StockUnavailableException)
        navidrome = true; webPage = true
        for (s in Stock.PLAYED) assertTrue(fails(s) is StockUnavailableException)
    }

    @Test fun `a short or jumbled reply is an error, never a list`() {
        songs = listOf(S("a", 9, 1), S("b", 8, 1)); log = listOf("a" to 1, "a" to 2)
        dropped = 1
        for (s in Stock.PLAYED) fails(s).let { assertTrue("$it", it is IOException && it !is StockUnavailableException) }
        dropped = 0
        songs = songs.reversed(); log = log!!.reversed()
        for (s in Stock.PLAYED) fails(s).let { assertTrue("$it", it is IOException && it !is StockUnavailableException) }
    }
}
