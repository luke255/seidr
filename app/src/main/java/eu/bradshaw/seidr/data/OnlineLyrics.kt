package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Lyrics from lrclib.net, for songs the server has none for. Only ever asked when the user says
 * so, for that song or always (`Settings.lyricsLookup`): it tells someone else what's playing.
 * What it finds is kept in the cache folder, by song, and never sent to the server.
 */
class OnlineLyrics(private val http: OkHttpClient, private val dir: File) {
    data class Song(val title: String, val artist: String, val album: String, val seconds: Int) {
        internal val key: String
            get() = MessageDigest.getInstance("SHA-256").digest(listOf(title, artist, album, "$seconds").joinToString("\u0000").lowercase().toByteArray())
                .take(16).joinToString("") { "%02x".format(it) }
    }

    private fun file(song: Song) = File(dir, song.key + ".json")

    /** What an earlier [find] came back with, if it's kept. Asks nobody. */
    suspend fun kept(song: Song): Lyrics? = runInterruptible(Dispatchers.IO) {
        file(song).takeIf { it.isFile }?.let { f -> runCatching { OnlineLyricsRules.lyrics(OnlineLyricsRules.one(f.readText())) }.getOrNull() }
    }

    /** Asks lrclib.net. Null: it has none. Throws [IOException] when it can't be reached. */
    suspend fun find(song: Song): Lyrics? = runInterruptible(Dispatchers.IO) {
        val exact = ask("get", "track_name" to song.title, "artist_name" to song.artist, "album_name" to song.album, "duration" to "${song.seconds}")
            ?.let(OnlineLyricsRules::one)?.takeIf { OnlineLyricsRules.lyrics(it) != null }
        val entry = exact ?: ask("search", "track_name" to song.title, "artist_name" to song.artist)
            ?.let { OnlineLyricsRules.pick(OnlineLyricsRules.list(it), song) }
        val lyrics = entry?.let(OnlineLyricsRules::lyrics)
        if (lyrics != null) runCatching {
            dir.mkdirs()
            file(song).writeText(OnlineLyricsRules.text(entry))
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEPT)?.forEach { it.delete() }
        }
        lyrics
    }

    private fun ask(what: String, vararg params: Pair<String, String>): String? {
        val url = "https://lrclib.net/api/$what".toHttpUrl().newBuilder().apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val req = Request.Builder().url(url).header("User-Agent", "Seidr/${BuildConfig.VERSION_NAME}").build()
        return http.newCall(req).execute().use { r ->
            when {
                r.code == 404 -> null
                !r.isSuccessful -> throw IOException("HTTP ${r.code}")
                else -> try { r.body.string() } catch (e: RuntimeException) { throw IOException("unreadable reply", e) }
            }
        }
    }

    private companion object {
        const val KEPT = 1000
    }
}

/** lrclib.net's replies, read. Pure, so it's tested. */
object OnlineLyricsRules {
    @Serializable
    data class Entry(
        val trackName: String = "",
        val artistName: String = "",
        val duration: Double = 0.0,
        val plainLyrics: String? = null,
        val syncedLyrics: String? = null,
    )

    /** Another recording of a song is timed differently, and may be sung differently. */
    private const val SAME_SECONDS = 3
    private val json = Json { ignoreUnknownKeys = true }
    private val LINE = Regex("""^((?:\[\d+:\d+(?:[.:]\d+)?])+)(.*)$""")
    private val TIME = Regex("""\[(\d+):(\d+)(?:[.:](\d+))?]""")

    private fun <T> read(f: () -> T): T = try { f() } catch (e: IllegalArgumentException) { throw IOException("unreadable reply", e) }

    fun one(body: String): Entry = read { json.decodeFromString<Entry>(body) }
    fun list(body: String): List<Entry> = read { json.decodeFromString<List<Entry>>(body) }
    fun text(entry: Entry): String = json.encodeToString(Entry.serializer(), entry)

    fun lyrics(e: Entry): Lyrics? = e.syncedLyrics?.let(::synced)
        ?: e.plainLyrics?.takeIf { it.isNotBlank() }?.let { t -> Lyrics(t.trim().lines().map { Lyrics.Line(null, it.trimEnd()) }, synced = false) }

    /** The same song among [found]: its title and artist, and about as long. Synced ones first, then the closest in length. */
    fun pick(found: List<Entry>, song: OnlineLyrics.Song): Entry? = found
        .filter { e ->
            e.trackName.trim().equals(song.title.trim(), ignoreCase = true) &&
                (e.artistName.contains(song.artist.trim(), ignoreCase = true) || (e.artistName.isNotBlank() && song.artist.contains(e.artistName.trim(), ignoreCase = true))) &&
                abs(e.duration - song.seconds) <= SAME_SECONDS && lyrics(e) != null
        }
        .sortedBy { abs(it.duration - song.seconds) }
        .let { ok -> ok.firstOrNull { lyrics(it)?.synced == true } ?: ok.firstOrNull() }

    /** An LRC file's timed lines, or null if it has none worth showing. */
    fun synced(lrc: String): Lyrics? {
        val lines = lrc.lines().flatMap { raw ->
            val m = LINE.find(raw.trim()) ?: return@flatMap emptyList()
            TIME.findAll(m.groupValues[1]).map { t ->
                val (min, sec, part) = t.destructured
                val ms = if (part.isEmpty()) 0 else part.padEnd(3, '0').take(3).toLong()
                Lyrics.Line((min.toLong() * 60 + sec.toLong()) * 1000 + ms, m.groupValues[2].trim())
            }.toList()
        }.sortedBy { it.startMs }
        return if (lines.any { it.text.isNotBlank() }) Lyrics(lines, synced = true) else null
    }
}
