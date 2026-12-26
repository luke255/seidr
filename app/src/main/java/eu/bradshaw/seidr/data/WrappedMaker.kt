package eu.bradshaw.seidr.data

import java.util.concurrent.ConcurrentHashMap
import android.util.Log
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.isNotFound
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToLong

/**
 * Works out a year's Wrapped! from the server's log of plays (pure, tested), in the
 * format of docs/wrapped-playlists.md. It covers 1 January to 30 November, like a
 * script's would, so it's made once and never changes.
 */
object WrappedMaking {
    /** Songs in the playlist. */
    const val SONGS = 100
    /** Fewer plays than this isn't a year worth telling. */
    const val LEAST_PLAYS = 25

    /** A song as the stats need it. [missing]: its file has gone, so it can't be played. */
    data class Track(
        val id: String,
        val title: String,
        val artist: String,
        /** Everyone who performs on it: id (if known) and name. */
        val artists: List<Pair<String?, String>>,
        val albumId: String?,
        val album: String,
        val albumArtist: String,
        val genres: List<String>,
        val seconds: Double,
        val missing: Boolean = false,
    )

    /** What to put in the playlist. */
    data class Made(val songs: List<String>, val comment: String)

    /** The year to make one for [today], or null out of season (2 December to the end of January, while it's current). */
    fun yearFor(today: LocalDate): Int? = when {
        today.monthValue == 12 && today.dayOfMonth >= 2 -> today.year
        today.monthValue == 1 -> today.year - 1
        else -> null
    }

    fun start(year: Int, zone: ZoneId): Long = LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
    /** The first moment that's too late to count. */
    fun end(year: Int, zone: ZoneId): Long = LocalDate.of(year, 12, 1).atStartOfDay(zone).toInstant().toEpochMilli()

    /**
     * [plays] as a Wrapped!, or null when there's too little to tell. [allYear]: the log goes back
     * before the year; otherwise it starts with their first ever play. Plays of songs the server
     * has forgotten (not in [tracks]) can't be counted.
     */
    fun make(year: Int, plays: List<StockRules.Play>, tracks: Map<String, Track>, allYear: Boolean, zone: ZoneId): Made? {
        val counted = plays.filter { it.at >= start(year, zone) && it.at < end(year, zone) }
            .mapNotNull { p -> tracks[p.songId]?.let { Instant.ofEpochMilli(p.at).atZone(zone).toLocalDate() to it } }
        if (counted.size < LEAST_PLAYS) return null
        val songs = StockRules.rank(
            plays.filter { it.at >= start(year, zone) && it.at < end(year, zone) && tracks[it.songId]?.missing == false }
                .groupBy { it.songId }.map { (id, l) -> StockRules.Played(id, l.size.toLong(), l.maxOf { it.at }) },
        ).take(SONGS)
        if (songs.size < WrappedRules.TOP) return null

        /** The most played of whatever [of] says a song has: its key, a song with it, and the plays. */
        fun <K : Any> top(of: (Track) -> Collection<K>): List<Triple<K, Track, Int>> {
            val n = LinkedHashMap<K, Pair<Track, Int>>()
            for ((_, t) in counted) for (k in of(t).toSet()) n[k] = (n[k]?.first ?: t) to (n[k]?.second ?: 0) + 1
            // Between equals, the first in the alphabet, so every device says the same.
            return n.map { (k, v) -> Triple(k, v.first, v.second) }.sortedWith(compareByDescending<Triple<K, Track, Int>> { it.third }.thenBy { it.first.toString() })
        }
        fun rows(list: List<JsonObject>): JsonElement = JsonArray(list)
        fun minutes(l: List<Pair<LocalDate, Track>>) = (l.sumOf { it.second.seconds } / 60).roundToLong()

        val genres = top { it.genres }
        val byMonth = counted.groupBy { it.first.monthValue }
        val topDay = counted.groupBy { it.first }.mapValues { minutes(it.value) }.entries.sortedBy { it.key }.maxBy { it.value }
        val stats = buildJsonObject {
            put("wrapped", 1)
            put("by", WrappedRules.BY)
            put("from", (if (allYear) LocalDate.of(year, 1, 1) else counted.minOf { it.first }).toString())
            put("to", LocalDate.of(year, 11, 30).toString())
            put("final", true)
            put("minutes", minutes(counted))
            put("genres", genres.size)
            put("topSongs", rows(songs.take(WrappedRules.TOP).map { s ->
                val t = tracks.getValue(s.songId)
                buildJsonObject { put("id", t.id); put("title", t.title); put("artist", t.artist); put("plays", s.plays) }
            }))
            put("topArtists", rows(top { t -> t.artists.filterNot { it.second in NOBODY } }.take(WrappedRules.TOP).map { (a, _, n) ->
                buildJsonObject { a.first?.let { put("id", it) }; put("name", a.second); put("plays", n) }
            }))
            put("topAlbums", rows(top { listOfNotNull(it.albumId) }.take(WrappedRules.TOP).map { (id, t, n) ->
                buildJsonObject { put("id", id); put("name", t.album); put("artist", t.albumArtist); put("plays", n) }
            }))
            put("topGenres", rows(genres.take(WrappedRules.TOP).map { (g, _, n) -> buildJsonObject { put("name", g); put("plays", n) } }))
            put("months", buildJsonArray { for (m in 1..12) add(JsonPrimitive(byMonth[m]?.let(::minutes) ?: 0)) })
            // A day of music at most, as whoever reads it allows no more: several devices may have played at once.
            val most = topDay.value.coerceAtMost(24 * 60)
            if (most > 0) put("topDay", buildJsonObject { put("date", topDay.key.toString()); put("minutes", most) })
        }
        return Made(songs.map { it.songId }, stats.toString())
    }

    /** Names that stand for no artist in particular. */
    private val NOBODY = setOf("[Unknown Artist]", "Various Artists")
}

/**
 * Makes each login's own Wrapped! when nothing else has, from Navidrome's log of plays
 * (0.59 and later). A script's always wins: Seiðr never touches one it didn't make, and
 * takes its own away when there's another.
 *
 * Several devices may be at it at once, and nothing locks a server, so each looks again
 * just before writing, and any extra goes the next time one of them looks ([WrappedRules.extras]).
 */
class WrappedMaker(
    private val http: OkHttpClient,
    private val strict: (ServerConfig) -> SubsonicApi,
    /** What this device last concluded for an account, by its key. */
    private val recall: (String) -> String?,
    private val note: (String, String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** A year's cover, as a JPEG. */
    private val cover: (Int) -> ByteArray,
) {
    /** One per login, so each keeps its session. */
    private val apis = ConcurrentHashMap<ServerConfig, NavidromeApi>()
    private fun navidrome(p: Profile) = apis.getOrPut(p.config) { NavidromeApi(http) { p.config } }

    /** Looks after [p]'s, making it if it's time. True when the server's playlists changed. Throws when the server can't be reached. */
    suspend fun run(p: Profile): Boolean {
        // The guest account changes nothing.
        if (p.guest) return false
        val year = WrappedMaking.yearFor(Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate()) ?: return false
        val last = recall(p.key)?.split(' ')?.takeIf { it.size == 3 && it[0] == "$year" }
        val verdict = last?.get(1)
        val since = now() - (last?.get(2)?.toLongOrNull() ?: 0L)
        // A clock put back doesn't stop it for good.
        if (verdict == NEVER || (since >= 0 && since < (if (verdict == THERE || verdict?.startsWith(NO_LOG) == true) DAY_MS else HOUR_MS))) return false
        // Noted first, so a server that fails part-way isn't asked for a year of plays on every sync.
        note(p.key, "$year ${verdict ?: TRYING} ${now()}")

        val api = strict(p.config)
        val tidied = tidy(api, p)
        val there = present(api, p, year)
        // Another device is making it: look again later, in case it doesn't finish.
        if (there != null && WrappedRules.isUnfinished(there)) return tidied
        if (there != null || verdict == THERE) {
            // Once there's been one, a missing one was deleted on purpose.
            note(p.key, "$year $THERE ${now()}")
            return tidied
        }
        val made = try {
            workOut(p, year)
        } catch (e: IOException) {
            if (e !is NotNavidromeException && (e as? NavidromeRefusedException)?.code !in listOf(403, 404)) throw e
            // No log on this server, or something else answered for it just then (a proxy, a hotel's Wi-Fi): only a few days running say which.
            val days = (verdict?.removePrefix(NO_LOG)?.toIntOrNull() ?: 0) + 1
            note(p.key, "$year ${if (days < NO_LOG_DAYS) "$NO_LOG$days" else NEVER} ${now()}")
            return tidied
        }
        // The year has closed, so the answer won't change.
        if (made == null) { note(p.key, "$year $NEVER ${now()}"); return tidied }
        present(api, p, year)?.let { if (WrappedRules.isUnfinished(it)) return tidied } ?: write(api, p, year, made)
        note(p.key, "$year $THERE ${now()}")
        tidy(api, p)
        return true
    }

    /**
     * Gives each of [p]'s Wrapped!s, whoever made it, its year's cover on the server, for Android Auto
     * and other apps. Never over a picture it already has, and once each from this device, so it doesn't put
     * back one that's been taken off (another device, or this one installed afresh, would). True when any changed.
     */
    suspend fun picture(p: Profile): Boolean {
        if (p.guest) return false
        val key = "pictures ${p.key}"
        val last = recall(key)?.split(' ').orEmpty()
        val done = last.drop(1).toSet()
        val since = now() - (last.firstOrNull()?.toLongOrNull() ?: 0L)
        if (since in 0 until HOUR_MS) return false
        fun noted(ids: Set<String>) = note(key, (listOf("${now()}") + ids).joinToString(" "))
        noted(done)

        val nd = navidrome(p)
        val (all, supported) = try {
            nd.playlists()
        } catch (e: NotNavidromeException) {
            return false
        }
        val bare = all.filter { !it.hasPicture && it.id !in done && WrappedRules.displayName(it.name) != it.name }.mapTo(HashSet()) { it.id }
        if (!supported || bare.isEmpty()) return false
        val list = listing(strict(p.config))
        val extra = WrappedRules.extras(list, p.username)
        val today = Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate()
        var given = false
        var tried = done
        for (l in list) {
            if (l.id !in bare || l.id in extra) continue
            val year = WrappedRules.yearOf(l, p.username) ?: continue
            if (WrappedRules.read(l, today) == null) continue
            val drawn = cover(year)
            try {
                // Someone may have chosen one since the listing.
                if (!nd.playlist(l.id).hasPicture) { nd.setPlaylistPicture(l.id, drawn); given = true }
            } catch (e: NavidromeRefusedException) {
                // Turned down, and it would be again. The others may not be.
                Log.w("Wrapped", "no cover for ${l.id}: $e")
            }
            tried = tried + l.id
            noted(tried)
        }
        return given
    }

    private suspend fun listing(api: SubsonicApi): List<Playlist> = api.getPlaylists().ok().playlists?.playlist.orEmpty()

    /** [year]'s, whoever made it, or one another device is part-way through. A script's counts before its stats read, too. */
    private suspend fun present(api: SubsonicApi, p: Profile, year: Int): Playlist? =
        listing(api).filter { WrappedRules.yearOf(it, p.username) == year && !(WrappedRules.isUnfinished(it) && abandoned(it)) }
            .minByOrNull { WrappedRules.isUnfinished(it) }

    private fun abandoned(l: Playlist): Boolean {
        val at = runCatching { java.time.OffsetDateTime.parse(l.created).toInstant().toEpochMilli() }.getOrNull() ?: return false
        return now() - at > HOUR_MS
    }

    /** Takes away what Seiðr made and nobody needs. Only ever its own. */
    private suspend fun tidy(api: SubsonicApi, p: Profile): Boolean {
        val list = listing(api)
        val extra = WrappedRules.extras(list, p.username)
        val going = list.filter { it.id in extra && (!WrappedRules.isUnfinished(it) || abandoned(it)) }
        for (l in going) delete(api, l.id)
        return going.isNotEmpty()
    }

    private suspend fun delete(api: SubsonicApi, id: String) {
        try {
            api.deletePlaylist(id).ok()
        } catch (e: Exception) {
            // Another device got there first.
            if (!e.isNotFound) throw e
        }
    }

    /** Null when the log doesn't cover the year, or there's too little in it. */
    private suspend fun workOut(p: Profile, year: Int): WrappedMaking.Made? {
        val nd = navidrome(p)
        val start = WrappedMaking.start(year, zone())
        val first = nd.firstPlay() ?: return null
        // Counted before the log is, so a play meanwhile can only add to the log.
        val allYear = first.at < start
        if (!allYear && !holdsEveryPlay(nd)) return null
        val plays = nd.playsSince(start).map { StockRules.Play(it.songId, it.at) }
        val end = WrappedMaking.end(year, zone())
        val tracks = plays.filter { it.at in start until end }.map { it.songId }.distinct()
            .chunked(SONGS_AT_ONCE).flatMap { nd.tracks(it) }.associateBy { it.id }
        return WrappedMaking.make(year, plays, tracks, allYear, zone())
    }

    /**
     * The log starts with this login's first ever play, not part-way through: it has at least as
     * many as the songs' own counts, which go back further than the log on a server that got one later.
     */
    private suspend fun holdsEveryPlay(nd: NavidromeApi): Boolean {
        var counted = 0L
        var read = 0
        while (true) {
            val page = nd.songsByPlays(read, 500)
            counted += page.rows.sumOf { it.plays }
            read += page.rows.size
            if (read >= page.total || page.rows.last().plays == 0L) break
        }
        return nd.plays(0, 1).total >= counted
    }

    /** The stats go on last: until then it's marked as unfinished, and nothing shows it. */
    private suspend fun write(api: SubsonicApi, p: Profile, year: Int, made: WrappedMaking.Made) {
        val id = navidrome(p).createPlaylist(buildJsonObject {
            put("name", WrappedRules.nameFor(year, p.name))
            put("comment", WrappedRules.UNFINISHED)
            put("public", false)
        })
        try {
            api.updatePlaylist(id, songIdsToAdd = made.songs).ok()
            val got = api.getPlaylist(id).ok().playlist?.entry?.map { it.id }
            if (got != made.songs) throw IOException("the server kept ${got?.size} of ${made.songs.size} songs")
            api.updatePlaylist(id, comment = made.comment).ok()
        } catch (e: Throwable) {
            withContext(NonCancellable) { runCatching { delete(api, id) } }
            throw e
        }
        HiddenLists.ring(api, id)
    }

    private companion object {
        const val HOUR_MS = 60 * 60_000L
        const val DAY_MS = 24 * HOUR_MS
        const val SONGS_AT_ONCE = 100
        /** Verdicts for a year: not settled, there's one, and there won't be one from here. */
        const val TRYING = "trying"
        const val THERE = "there"
        const val NEVER = "never"
        /** The log couldn't be had, and on how many days running so far. */
        const val NO_LOG = "nolog"
        const val NO_LOG_DAYS = 4
    }
}
