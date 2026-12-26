package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.StockRules.Play
import eu.bradshaw.seidr.data.WrappedMaking.Track
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.ResponseStore
import eu.bradshaw.seidr.data.api.SubsonicClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Working a year out, and [WrappedMaker] against a pretend Navidrome: when it writes one, and when it leaves things be. */
class WrappedMakerTest {
    private val zone = ZoneId.of("Europe/London")
    private fun at(s: String) = Instant.parse(s).toEpochMilli()
    private fun track(id: String, artist: String = "A", album: String = "al", genres: List<String> = listOf("Rock"), seconds: Double = 240.0, missing: Boolean = false) =
        Track(id, "Song $id", artist, listOf(artist.lowercase() to artist), album, "Album $album", artist, genres, seconds, missing)

    // ---- the sums ----

    /** s1 played 1 time, s2 twice… s8 eight times: one a day from 1 March. */
    private val plays = (1..8).flatMap { n -> (1..n).map { "s$n" } }.mapIndexed { i, id -> Play(id, at("2026-03-01T12:00:00Z") + i * 86_400_000L) }
    private val tracks = (1..8).map { track("s$it", artist = if (it % 2 == 0) "Even" else "Odd", album = "al${it % 3}") }.associateBy { it.id }
    private fun read(m: WrappedMaking.Made) = WrappedRules.stats(m.comment, 2026)!!

    @Test fun `what it makes reads back whole`() {
        val m = WrappedMaking.make(2026, plays, tracks, allYear = true, zone)!!
        assertEquals((8 downTo 1).map { "s$it" }, m.songs)
        val s = read(m)
        assertEquals(WrappedPage.entries, WrappedRules.pages(s))
        assertEquals(36 * 4L, s.minutes)
        assertEquals(1L, s.genres)
        assertEquals(WrappedTop("s8", "Song s8", "Even", 8), s.topSongs[0])
        assertEquals(listOf(WrappedTop("even", "Even", null, 20), WrappedTop("odd", "Odd", null, 16)), s.topArtists)
        assertEquals(WrappedTop("al2", "Album al2", "Even", 15), s.topAlbums[0])
        assertEquals(LocalDate.of(2026, 1, 1), s.from)
        assertEquals(LocalDate.of(2026, 11, 30), s.to)
        assertTrue(s.final)
        assertEquals(31 * 4L, s.months.single { it.first == YearMonth.of(2026, 3) }.second)
        assertTrue(WrappedRules.isOurs(Playlist("p", "Seidr: Wrapped! 2026 (sam)", comment = m.comment)))
    }

    @Test fun `only plays from January to November count, by the clock here`() {
        val edges = listOf("2025-12-31T23:59:59Z", "2026-12-01T00:00:00Z", "2027-01-05T00:00:00Z").map { Play("s1", at(it)) }
        assertEquals(WrappedMaking.make(2026, plays, tracks, true, zone), WrappedMaking.make(2026, plays + edges, tracks, true, zone))
        // Half past eleven at night on 31 December in London is already the new year in Paris.
        val late = Play("s1", at("2025-12-31T23:30:00Z"))
        assertEquals(37 * 4L, read(WrappedMaking.make(2026, plays + late, tracks, true, ZoneId.of("Europe/Paris"))!!).minutes)
    }

    @Test fun `someone who joined part-way through starts from their first day`() {
        assertEquals(LocalDate.of(2026, 3, 1), read(WrappedMaking.make(2026, plays, tracks, allYear = false, zone)!!).from)
    }

    @Test fun `songs that can't be played count, but aren't in the list`() {
        val m = WrappedMaking.make(2026, plays, tracks + ("s8" to tracks.getValue("s8").copy(missing = true)), true, zone)!!
        assertEquals((7 downTo 1).map { "s$it" }, m.songs)
        assertEquals("s7", read(m).topSongs[0].id)
        assertEquals(36 * 4L, read(m).minutes)
    }

    @Test fun `too little to tell is none at all`() {
        assertNull(WrappedMaking.make(2026, plays.take(WrappedMaking.LEAST_PLAYS - 1), tracks, true, zone))
        assertNull("all of four songs", WrappedMaking.make(2026, plays.filter { it.songId > "s4" }, tracks, true, zone))
        assertNull(WrappedMaking.make(2026, plays, emptyMap(), true, zone))
    }

    @Test fun `the season is 2 December to the end of January`() {
        fun y(s: String) = WrappedMaking.yearFor(LocalDate.parse(s))
        assertNull(y("2026-12-01")); assertEquals(2026, y("2026-12-02")); assertEquals(2026, y("2026-12-31"))
        assertEquals(2026, y("2027-01-31")); assertNull(y("2027-02-01")); assertNull(y("2026-06-01"))
    }

    // ---- which to show ----

    private val good = WrappedMaking.make(2026, plays, tracks, true, zone)!!.comment
    private val script = good.replace("\"by\":\"seidr\",", "")
    private fun pl(id: String, comment: String?, created: String = "2026-12-02T10:00:00Z", owner: String = "sam", name: String = "Seidr: Wrapped! 2026 (sam)") =
        Playlist(id, name, comment = comment, owner = owner, created = created)
    private fun extras(vararg l: Playlist) = WrappedRules.extras(l.toList(), "Sam")

    @Test fun `a script's wins, then the first made`() {
        assertEquals(emptySet<String>(), extras(pl("a", good)))
        assertEquals(setOf("a", "b"), extras(pl("a", good), pl("b", good), pl("s", script)))
        assertEquals(setOf("a"), extras(pl("a", good, "2026-12-02T10:00:05Z"), pl("b", good, "2026-12-02T10:00:01Z")))
        assertEquals(setOf("u"), extras(pl("u", WrappedRules.UNFINISHED), pl("a", good)))
        assertEquals("an unreadable one can't be shown instead", emptySet<String>(), extras(pl("a", good), pl("s", null)))
    }

    @Test fun `nothing but Seidr's own is ever extra`() {
        assertEquals(emptySet<String>(), extras(pl("s", script), pl("t", script), pl("n", null), pl("x", "{"),
            pl("o", good, owner = "alex", name = "Seidr: Wrapped! 2026 (alex)"), pl("m", good, name = "Mix"), pl("y", good, name = "Seidr: Wrapped! 2025 (sam)")))
    }

    // ---- against a server ----

    private var now = at("2026-12-02T09:00:00Z")
    private var log: List<Play>? = plays
    /** All-time plays the songs say they've had. */
    private var counted = plays.size
    private val lists = mutableListOf<Playlist>()
    private var asked = 0
    private val pictures = mutableMapOf<String, String>()
    /** Playlists the server won't have a picture for. */
    private val refused = mutableSetOf<String>()
    /** Pictures someone chooses between the listing and the upload. */
    private val chosen = mutableMapOf<String, String>()
    /** Fails the call to this path. */
    private var broken: String? = null
    /** Run when the year's songs are asked for: another device at work. */
    private var meanwhile: () -> Unit = {}

    private val server = Interceptor { chain ->
        val req = chain.request()
        val path = req.url.encodedPath
        asked++
        fun reply(code: Int, body: String, total: Int? = null) = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("")
            .apply { total?.let { header("X-Total-Count", "$it") } }.body(body.toResponseBody("application/json".toMediaType())).build()
        fun ok(more: String = "") = reply(200, """{"subsonic-response":{"status":"ok"$more}}""")
        fun json(p: Playlist, songs: Boolean) = """{"id":"${p.id}","name":"${p.name}","owner":"${p.owner}","created":"${p.created}","songCount":${p.entry.size},
            "comment":${JsonPrimitive(p.comment.orEmpty())}${if (songs) p.entry.joinToString(",", ",\"entry\":[", "]") { """{"id":"${it.id}"}""" } else ""}}"""
        fun page(rows: List<String>): Response {
            val from = req.url.queryParameter("_start")!!.toInt()
            return reply(200, rows.subList(from.coerceAtMost(rows.size), req.url.queryParameter("_end")!!.toInt().coerceAtMost(rows.size)).joinToString(",", "[", "]"), rows.size)
        }
        val form = (req.body as? FormBody)?.let { b -> (0 until b.size).map { b.name(it) to b.value(it) } }.orEmpty()
        fun field(k: String) = form.find { it.first == k }?.second ?: req.url.queryParameter(k)
        when {
            path == broken -> reply(500, "")
            path == "/auth/login" -> reply(200, """{"token":"t"}""")
            path == "/api/scrobble" -> log?.let { l ->
                page(l.withIndex().sortedByDescending { it.value.at }.map { (i, p) -> """{"id":$i,"mediaFileId":"${p.songId}","submissionTime":${p.at / 1000}}""" })
            } ?: reply(404, "")
            path == "/api/song" && req.url.queryParameter("id") != null -> {
                meanwhile()
                reply(200, req.url.queryParameterValues("id").joinToString(",", "[", "]") { """{"id":"$it","title":"T $it","artist":"A","artistId":"a","albumId":"al","album":"Al","genre":"Rock","duration":200.5}""" })
            }
            path == "/api/song" -> page(listOf("""{"id":"s1","playCount":$counted}""", """{"id":"s0","playCount":0}"""))
            path == "/api/playlist" && req.method == "GET" -> reply(200, lists.joinToString(",", "[", "]") {
                """{"id":"${it.id}","name":"${it.name}","ownerName":"${it.owner}","uploadedImage":"${if (it.id in pictures) "x.jpg" else ""}"}"""
            })
            path.endsWith("/image") && path.split('/')[3] in refused -> reply(413, "{}")
            path.startsWith("/api/playlist/") && req.method == "GET" -> path.split('/')[3].let { id ->
                chosen.remove(id)?.let { pictures[id] = it }
                lists.first { it.id == id }.let { reply(200, """{"id":"${it.id}","name":"${it.name}","ownerName":"${it.owner}","uploadedImage":"${if (it.id in pictures) "x.jpg" else ""}"}""") }
            }
            path.endsWith("/image") -> {
                pictures[path.split('/')[3]] = Buffer().also { req.body!!.writeTo(it) }.readUtf8().lines().first { it.startsWith("cover") }
                reply(200, "{}")
            }
            path == "/api/playlist" -> Buffer().also { req.body!!.writeTo(it) }.readUtf8().let { Json.parseToJsonElement(it).jsonObject }.let { o ->
                lists += Playlist("new${lists.size}", o["name"]!!.jsonPrimitive.content, comment = o["comment"]!!.jsonPrimitive.contentOrNull, owner = "sam", created = Instant.ofEpochMilli(now).toString())
                reply(200, """{"id":"${lists.last().id}"}""")
            }
            path == "/rest/getPlaylists.view" -> ok(""","playlists":{"playlist":[${lists.joinToString(",") { json(it, false) }}]}""")
            path == "/rest/getPlaylist.view" -> ok(""","playlist":${json(lists.first { it.id == field("id") }, true)}""")
            path == "/rest/updatePlaylist.view" -> {
                val i = lists.indexOfFirst { it.id == field("playlistId") }
                val adds = form.filter { it.first == "songIdToAdd" }.map { eu.bradshaw.seidr.data.api.Song(it.second) }
                lists[i] = lists[i].copy(entry = lists[i].entry + adds, comment = field("comment") ?: lists[i].comment)
                ok()
            }
            path == "/rest/deletePlaylist.view" -> { lists.removeAll { it.id == field("id") }; ok() }
            path == "/rest/setRating.view" -> ok()
            else -> reply(500, "")
        }
    }

    private val http = OkHttpClient.Builder().addInterceptor(server).build()
    private val sam = Profile(url = "http://music.test", username = "sam", password = "pw")
    private val client = SubsonicClient({ sam.config }, "salt", http, ResponseStore(Files.createTempDirectory("wrapped").toFile()), ServerStatus(CoroutineScope(Dispatchers.Unconfined)))
    private fun device(notes: MutableMap<String, String> = mutableMapOf()) =
        WrappedMaker(http, client::strictFor, notes::get, { k, v -> notes[k] = v }, { now }, { zone }, { "cover $it".toByteArray() })
    private fun run(d: WrappedMaker, p: Profile = sam) = runBlocking { d.run(p) }
    private fun shown() = lists.filterNot { it.id in WrappedRules.extras(lists, "sam") }.mapNotNull { WrappedRules.read(it, LocalDate.of(2026, 12, 3)) }

    private fun hours(n: Int) { now += n * 3_600_000L }

    @Test fun `it makes one, once`() {
        val d = device()
        assertTrue(run(d))
        val w = shown().single()
        assertEquals((8 downTo 1).map { "s$it" }, lists.single().entry.map { it.id })
        assertEquals("Seidr: Wrapped! 2026 (sam)", lists.single().name)
        assertEquals(LocalDate.of(2026, 3, 1), w.stats.from)
        asked = 0
        assertFalse(run(d))
        assertEquals("quiet until tomorrow", 0, asked)
        hours(25)
        assertFalse(run(d))
        assertEquals(1, lists.size)
        // Deleted, so not wanted.
        lists.clear(); hours(25)
        assertFalse(run(d))
        assertTrue(lists.isEmpty())
    }

    @Test fun `it leaves a script's alone, whatever state it's in`() {
        for (c in listOf(script, null, "{")) {
            lists.clear(); lists += pl("s", c)
            assertFalse(run(device()))
            assertEquals(listOf(c.orEmpty()), lists.map { it.comment.orEmpty() })
        }
    }

    @Test fun `a script's that comes later takes over`() {
        val d = device()
        run(d)
        lists += pl("s", script); hours(25)
        assertTrue(run(d))
        assertEquals(listOf("s"), lists.map { it.id })
    }

    @Test fun `a log that starts part-way through isn't enough`() {
        counted = plays.size + 1
        val d = device()
        assertFalse(run(d))
        assertTrue(lists.isEmpty())
        asked = 0; hours(500)
        assertFalse(run(d))
        assertEquals("the year's over: it isn't asked again", 0, asked)
        // The same counts, but the log goes back before the year.
        log = plays + Play("s1", at("2025-06-01T00:00:00Z"))
        assertTrue(run(device()))
        assertEquals(LocalDate.of(2026, 1, 1), shown().single().stats.from)
    }

    @Test fun `no log, no plays or the guest account means none`() {
        log = null
        assertFalse(run(device()))
        log = emptyList()
        assertFalse(run(device()))
        log = plays; asked = 0
        assertFalse(run(device(), sam.copy(guest = true)))
        now = at("2026-11-30T12:00:00Z")
        assertFalse(run(device()))
        assertEquals(0, asked)
        assertTrue(lists.isEmpty())
    }

    @Test fun `a failure leaves nothing behind and is tried again later`() {
        val d = device()
        for (path in listOf("/rest/getPlaylists.view", "/api/scrobble", "/api/song", "/rest/updatePlaylist.view", "/rest/getPlaylist.view")) {
            broken = path
            assertNotNull(path, runCatching { run(d) }.exceptionOrNull())
            assertTrue(path, lists.isEmpty())
            assertFalse("not at once", run(d))
            hours(2)
        }
        broken = null
        assertTrue(run(d))
        assertEquals(1, shown().size)
    }

    @Test fun `two devices at once end up with one`() {
        val a = device(); val b = device()
        // The other finishes while this one's still counting.
        meanwhile = { meanwhile = {}; run(b) }
        run(a)
        assertEquals(1, lists.size)
        // Both got past the last look.
        lists += lists.single().copy(id = "twin", created = "2026-12-02T09:00:01Z")
        assertEquals(1, shown().size)
        hours(25); run(b); run(a)
        assertEquals(listOf("new0"), lists.map { it.id })
    }

    @Test fun `every Wrapped! without a picture gets its year's, once`() {
        val old = "Seidr: Wrapped! 2007 (sam)"
        lists += pl("a", script)
        lists += pl("b", script.replace("2026-", "2007-"), name = old)
        lists += pl("own", script)
        lists += pl("other", script, owner = "alex", name = "Seidr: Wrapped! 2026 (alex)")
        lists += pl("broken", "{")
        lists += pl("half", WrappedRules.UNFINISHED)
        lists += pl("mix", null, name = "Mix")
        pictures["own"] = "theirs"
        val d = device()
        assertTrue(runBlocking { d.picture(sam) })
        assertEquals(mapOf("own" to "theirs", "a" to "cover 2026", "b" to "cover 2007"), pictures)
        asked = 0
        assertFalse(runBlocking { d.picture(sam) })
        assertEquals("not again so soon", 0, asked)
        // Taken off on purpose; and one that's new since.
        pictures.remove("a"); lists += pl("c", script); hours(2)
        assertTrue(runBlocking { d.picture(sam) })
        assertEquals(setOf("own", "b", "c"), pictures.keys)
        assertFalse(runBlocking { device().picture(sam.copy(guest = true)) })
    }

    @Test fun `one left half made is replaced, but not while it may be in hand`() {
        lists += pl("half", WrappedRules.UNFINISHED, "2026-12-02T08:30:00Z")
        val d = device()
        assertFalse(run(d))
        assertEquals(listOf("half"), lists.map { it.id })
        assertTrue(shown().isEmpty())
        hours(2)
        assertTrue(run(d))
        assertNotNull(shown().single())
        assertFalse(lists.any { it.id == "half" })
    }

    @Test fun `the biggest day is a day at most, and left out if it rounds to nothing`() {
        fun day(l: List<Play>, seconds: Double) = WrappedMaking.make(2026, l, tracks.mapValues { it.value.copy(seconds = seconds) }, true, zone)!!
        val oneDay = plays.map { it.copy(at = at("2026-03-01T12:00:00Z")) }
        assertEquals(1440L, read(day(oneDay, 3000.0)).topDay?.second?.toLong())
        assertNull(read(day(plays, 0.5)).topDay)
    }

    @Test fun `a cover that's refused stops no other, and one chosen meanwhile stays`() {
        lists += pl("bad", script); lists += pl("mine", script); lists += pl("a", script)
        refused += "bad"; chosen["mine"] = "theirs"
        val d = device()
        assertTrue(runBlocking { d.picture(sam) })
        assertEquals(mapOf("mine" to "theirs", "a" to "cover 2026"), pictures)
        refused.clear(); hours(2)
        assertFalse("it was turned down: not drawn and sent for ever", runBlocking { d.picture(sam) })
    }

    @Test fun `one bad answer about the log doesn't settle the year`() {
        log = null
        val d = device()
        assertFalse(run(d))
        hours(2); asked = 0
        assertFalse(run(d))
        assertEquals("once a day is enough", 0, asked)
        log = plays; hours(25)
        assertTrue(run(d))
        // A server that never has one is left alone after a few days.
        lists.clear(); log = null
        val other = device()
        repeat(4) { assertFalse(run(other)); hours(25) }
        asked = 0
        assertFalse(run(other))
        assertEquals(0, asked)
    }
}
