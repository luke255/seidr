package eu.bradshaw.seidr.data

import android.content.Context
import androidx.core.content.edit
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDate
import java.time.YearMonth

/** One line of a top list. [plays] is null when the stats don't say. */
data class WrappedTop(val id: String?, val name: String, val artist: String? = null, val plays: Long? = null)

/** A year in numbers, as the playlist's comment gives it. Anything missing or unreadable is null or empty. */
data class WrappedStats(
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val final: Boolean = true,
    val minutes: Long? = null,
    val genres: Long? = null,
    val topSongs: List<WrappedTop> = emptyList(),
    val topArtists: List<WrappedTop> = emptyList(),
    val topAlbums: List<WrappedTop> = emptyList(),
    val topGenres: List<WrappedTop> = emptyList(),
    /** Minutes listened by month, over the months the stats cover; empty unless two or more have any. */
    val months: List<Pair<YearMonth, Long>> = emptyList(),
    val topDay: Pair<LocalDate, Long>? = null,
)

/** One of the user's own years: its playlist (with the name shown here) and its stats. */
data class Wrapped(val year: Int, val playlist: Playlist, val stats: WrappedStats) {
    val id: String get() = playlist.id
    val name: String get() = playlist.name
}

/** The story's pages, in order. One without its numbers is left out. */
enum class WrappedPage { INTRO, MINUTES, MONTHS, GENRES, ARTISTS, ALBUM, SONGS, TOP_SONG, SUMMARY }

/**
 * Wrapped! playlists (pure, tested): a year's top songs, best first, made by
 * Seiðr ([WrappedMaker]) or some outside tool and named `Seidr: Wrapped! 2026 (user)`,
 * with the numbers as JSON in the comment (the format is in docs/wrapped-playlists.md).
 *
 * The name alone does nothing. Only a playlist owned by the user it names, for a
 * year that has begun, with stats that read, is a Wrapped!; anything else stays an
 * ordinary playlist, so nothing is ever hidden or locked by mistake. Within
 * the stats each field stands alone: a bad one is dropped, and its page with it.
 */
object WrappedRules {
    private const val VERSION = 1L
    /** The stats' `by` when Seiðr made them. */
    const val BY = "seidr"
    /** Rows in a top list. */
    const val TOP = 5
    private const val MAX_COMMENT = 64 * 1024
    private const val MAX_TEXT = 200
    private const val MAX_COUNT = 1_000_000_000L

    private val NAME = Regex("""Seidr: Wrapped! (\d{4}) \((.+)\)""")
    private val json = Json { ignoreUnknownKeys = true }

    /** What the app calls [year]'s. Not translated: it's the feature's name. */
    fun title(year: Int) = "Wrapped! $year"

    /** [name] as shown, if it's named as a Wrapped!; else as it is. */
    fun displayName(name: String): String = NAME.matchEntire(name.trim())?.let { title(it.groupValues[1].toInt()) } ?: name

    /** [p] as a Wrapped!, or null if it isn't one. */
    fun read(p: Playlist, today: LocalDate): Wrapped? {
        val m = NAME.matchEntire(p.name.trim()) ?: return null
        val year = m.groupValues[1].toInt()
        if (year < 1900 || year > today.year) return null
        if (p.owner != null && !p.owner.trim().equals(m.groupValues[2].trim(), ignoreCase = true)) return null
        val stats = stats(p.comment, year) ?: return null
        return Wrapped(year, p.copy(name = title(year)), stats)
    }

    fun nameFor(year: Int, user: String) = "Seidr: Wrapped! $year ($user)"

    /** The year [p] is named for, if it's named as [user]'s own; its stats needn't read. */
    fun yearOf(p: Playlist, user: String): Int? = NAME.matchEntire(p.name.trim())
        ?.takeIf { p.ownedBy(user) && it.groupValues[2].trim().equals(user.trim(), ignoreCase = true) }?.groupValues?.get(1)?.toInt()

    /** The comment of one Seiðr is still making. */
    const val UNFINISHED = """{"by":"$BY"}"""

    /** Seiðr made it, not a script: named as one, and its comment says so. */
    fun isOurs(p: Playlist): Boolean = NAME.matches(p.name.trim()) && parsed(p.comment)?.get("by").text() == BY

    fun isUnfinished(p: Playlist): Boolean = isOurs(p) && parsed(p.comment)?.get("wrapped") == null

    /**
     * [user]'s that Seiðr made and shouldn't show: unfinished ones, any for a year a script has
     * done, and all but the first of several (two devices may each have made one). Never a script's.
     */
    fun extras(list: List<Playlist>, user: String): Set<String> =
        list.filter { yearOf(it, user) != null }.groupBy { yearOf(it, user) }.values.flatMap { year ->
            val (ours, theirs) = year.partition(::isOurs)
            val (unfinished, done) = ours.partition(::isUnfinished)
            val keep = if (theirs.any { stats(it.comment, yearOf(it, user)!!) != null }) null
                else done.minWithOrNull(compareBy({ it.created ?: "" }, { it.id }))
            unfinished + (done - listOfNotNull(keep).toSet())
        }.mapTo(HashSet()) { it.id }

    /** Current until the end of the January after; then it's only in the Wrapped folder. */
    fun isCurrent(year: Int, today: LocalDate): Boolean = !today.isAfter(LocalDate.of(year + 1, 1, 31))

    /** The folder's id, which no playlist on the server has. */
    const val FOLDER = "wrapped"
    /** Like the feature's name, not translated. */
    const val FOLDER_NAME = "Wrapped"

    /**
     * The folder all of them are in. Only Seiðr's: on the server a playlist in a folder is named with its path, and these are
     * known by their names. Its `songCount` is how many are in it. [list]: the user's own, newest first; null if there are none.
     */
    fun folder(list: List<Wrapped>): Playlist? = list.firstOrNull()?.let {
        Playlist(FOLDER, FOLDER_NAME, owner = it.playlist.owner, readonly = true, songCount = list.size, changed = list.mapNotNull { w -> w.playlist.changed }.maxOrNull())
    }

    /** [last] played, with the folder as recent as the latest of [list]. */
    fun lastPlayed(last: Map<String, Long>, list: List<Wrapped>): Map<String, Long> =
        list.mapNotNull { last[it.id] }.maxOrNull()?.let { last + (FOLDER to it) } ?: last

    private fun parsed(text: String?): JsonObject? = text?.trim()?.takeIf { it.startsWith("{") && it.length <= MAX_COMMENT }
        ?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() } as? JsonObject

    /** The comment's stats, or null if there's nothing in it to show. */
    fun stats(comment: String?, year: Int): WrappedStats? {
        val o = parsed(comment) ?: return null
        if (o["wrapped"].count() != VERSION) return null
        val (from, to) = (o["from"].date(year) to o["to"].date(year)).let { (f, t) -> if (f != null && t != null && t < f) null to null else f to t }
        val s = WrappedStats(
            from = from,
            to = to,
            final = (o["final"] as? JsonPrimitive)?.booleanOrNull ?: true,
            minutes = o["minutes"].count()?.takeIf { it > 0 },
            genres = o["genres"].count()?.takeIf { it > 0 },
            topSongs = o["topSongs"].top("title"),
            topArtists = o["topArtists"].top("name"),
            topAlbums = o["topAlbums"].top("name"),
            topGenres = o["topGenres"].top("name"),
            months = months(o["months"], year, from, to),
            topDay = (o["topDay"] as? JsonObject)?.let { d ->
                val date = d["date"].date(year)
                val minutes = d["minutes"].count()?.takeIf { it in 1..24 * 60 }
                if (date != null && minutes != null) date to minutes else null
            },
        )
        return s.takeIf { pages(it).any { p -> p != WrappedPage.INTRO && p != WrappedPage.SUMMARY } }
    }

    /**
     * [w]'s stats for its playlist's [songs] and, signed in as a kid, their rules
     * ([kid]): only what's approved is named. With no top songs given, they're the
     * playlist's first, since it's in order.
     */
    fun statsFor(w: Wrapped, songs: List<Song>, kid: KidRules?): WrappedStats {
        val given = w.stats.topSongs.ifEmpty { songs.take(TOP).map { WrappedTop(it.id, it.title, it.artistLine) } }
        if (kid == null) return w.stats.copy(topSongs = given)
        return w.stats.copy(
            topSongs = given.filter { it.id != null && kid.playable(it.id) },
            topArtists = w.stats.topArtists.filter { it.id != null && kid.artistPlayable(it.id) },
            topAlbums = w.stats.topAlbums.filter { it.id != null && kid.albumShows(it.id) },
        )
    }

    fun pages(s: WrappedStats): List<WrappedPage> = WrappedPage.entries.filter {
        when (it) {
            WrappedPage.INTRO, WrappedPage.SUMMARY -> true
            WrappedPage.MINUTES -> s.minutes != null
            WrappedPage.MONTHS -> s.months.isNotEmpty() || s.topDay != null
            WrappedPage.GENRES -> s.topGenres.isNotEmpty()
            WrappedPage.ARTISTS -> s.topArtists.isNotEmpty()
            WrappedPage.ALBUM -> s.topAlbums.isNotEmpty()
            // The countdown to number one; alone, number one is enough.
            WrappedPage.SONGS -> s.topSongs.size > 1
            WrappedPage.TOP_SONG -> s.topSongs.isNotEmpty()
        }
    }

    /** Twelve numbers, cut to the months [from]–[to] covers. */
    private fun months(e: JsonElement?, year: Int, from: LocalDate?, to: LocalDate?): List<Pair<YearMonth, Long>> {
        val all = (e as? JsonArray)?.takeIf { it.size == 12 }?.map { it.count() ?: return emptyList() } ?: return emptyList()
        val shown = (from?.monthValue ?: 1)..(to?.monthValue ?: 12)
        return all.mapIndexed { i, n -> YearMonth.of(year, i + 1) to n }.filter { it.first.monthValue in shown }
            .takeIf { l -> l.count { it.second > 0 } >= 2 }.orEmpty()
    }

    private fun JsonElement?.top(name: String): List<WrappedTop> = (this as? JsonArray).orEmpty().asSequence().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        WrappedTop(o["id"].text(), o[name].text() ?: return@mapNotNull null, o["artist"].text(), o["plays"].count()?.takeIf { it > 0 })
    }.take(TOP).toList()

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.contentOrNull
        ?.replace(Regex("""\p{Cntrl}+"""), " ")?.trim()?.take(MAX_TEXT)?.takeIf { it.isNotEmpty() }

    /** A whole number, zero or more. One sent as a string or with decimals still counts. */
    private fun JsonElement?.count(): Long? = (this as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        ?.takeIf { it >= 0 && it <= MAX_COUNT }?.toLong()

    private fun JsonElement?.date(year: Int): LocalDate? =
        text()?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.takeIf { it.year == year }
}

/** Which years' stories have played, per user (by `Graph.user`), here or on another of their devices (`SettingsSync`): each opens by itself only once. */
class WrappedSeen(context: Context, private val user: StateFlow<String?>, scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("wrapped", Context.MODE_PRIVATE)

    private val _years = MutableStateFlow(read(user.value))
    val years: StateFlow<Set<Int>> = _years.asStateFlow()

    init {
        scope.launch { user.drop(1).collect { _years.value = read(it) } }
    }

    /** Played on another device (see `SettingsSync`). */
    fun take(user: String, years: Set<Int>) {
        val now = read(user) + years
        prefs.edit { putStringSet(user, now.map { it.toString() }.toSet()) }
        if (user == this.user.value) _years.value = now
    }

    fun read(user: String?): Set<Int> =
        user?.let { prefs.getStringSet(it, null) }.orEmpty().mapNotNull { it.toIntOrNull() }.toSet()

    fun mark(year: Int) {
        val u = user.value ?: return
        val now = _years.value + year
        prefs.edit { putStringSet(u, now.map { it.toString() }.toSet()) }
        _years.value = now
    }
}
