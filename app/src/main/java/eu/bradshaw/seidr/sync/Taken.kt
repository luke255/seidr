package eu.bradshaw.seidr.sync

import android.util.Log
import eu.bradshaw.seidr.data.FolderRules
import eu.bradshaw.seidr.data.NotNavidromeException
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.SourceType
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import retrofit2.HttpException
import java.io.IOException

/** Its songs came cut short. */
internal class Incomplete(message: String) : IOException(message)

/** A playlist's songs, whole, or it throws: a song past the cut would look already gone, and a place worked out from it be another song's. */
internal suspend fun SubsonicApi.wholePlaylist(id: String): List<String> {
    val p = getPlaylist(id).ok().playlist ?: throw IOException("no playlist in response")
    if (p.entry.size != p.songCount) throw Incomplete("incomplete playlist (${p.entry.size} of ${p.songCount})")
    return p.entry.map { it.id }
}

/** What's about to be done to a playlist. */
sealed interface PlaylistChange {
    /** Its songs, before and after. Of an add, the new ones are enough. */
    data class Songs(val was: List<String>, val now: List<String>) : PlaylistChange
    data class Rules(val rules: JsonObject) : PlaylistChange
    data object Deleted : PlaylistChange
}

/** Every write that can move songs is made in here. */
interface Taking {
    suspend fun <T> around(playlistId: String, change: PlaylistChange, write: suspend () -> T): T

    object None : Taking {
        override suspend fun <T> around(playlistId: String, change: PlaylistChange, write: suspend () -> T): T = write()
    }
}

/**
 * What [owner]'s changes made here take out of what's downloaded, noted so that a sync lets go of it without asking.
 *
 * **A note names only songs its source no longer has because of that change.** Worse than none is one naming a song that's
 * still there: when the server loses it, it's deleted and nobody's asked. So for a folder it goes by the playlists the folder
 * is made of, not by its own list, which the server works out late. What can't be known isn't noted, and whatever puts a song
 * back takes its note away.
 */
class Taken(
    private val losses: LossStore,
    private val owner: String,
    private val api: () -> SubsonicApi,
    /** The sources they have downloaded. */
    private val sources: suspend () -> Collection<String>,
    /** Every playlist's rules (none: an ordinary one), from the server now. */
    private val rules: suspend () -> Map<String, JsonObject?>,
    /** Whether this playlist may go by rules: any but an ordinary one, as far as is known. */
    private val mayBeRuled: (playlistId: String) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) : Taking {
    /** [unlessThere]: it has the changed playlist's songs too, and only the server can say what the new rules make those. */
    private class From(val playlist: String, val songs: Set<String>, val unlessThere: Boolean, val ruled: Boolean)

    override suspend fun <T> around(playlistId: String, change: PlaylistChange, write: suspend () -> T): T =
        losses.turn(owner).withLock {
            val began = now() - SETTLE_MS
            val from = before(playlistId, change, began)
            // One that throws may have got there or not, so it notes nothing.
            write().also { after(playlistId, from, began) }
        }

    /** A song's heart. One unloved here is their own doing, until it's loved again. */
    suspend fun <T> heart(songId: String, on: Boolean, write: suspend () -> T): T = losses.hearts(owner).withLock {
        moving(listOf(songId)) {
            if (on) losses.putIn(owner, listOf(songId)) { it == SourceType.STARRED_ID }
            write()
        }.also { if (!on) losses.tookOut(owner, SourceType.STARRED_ID, listOf(songId), now()) }
    }

    /** Around a play or a star: what goes by rules may have [songs] again (null: any). */
    suspend fun <T> moving(songs: List<String>?, write: suspend () -> T): T {
        moved(songs)
        try { return write() } finally { moved(songs) }
    }

    fun moved(songs: List<String>?) =
        losses.factsMoved(owner, songs, now()) { s -> playlistOf(s)?.let(mayBeRuled) ?: false }

    private suspend fun followed() = sources().mapNotNull(::playlistOf)
    private fun forget(songs: Collection<String>?, playlist: String) = losses.putIn(owner, songs) { it == sourceId(playlist) }
    private fun settled(began: Long) = losses.factsMovedAt(owner) < began

    /** Null if the server won't say. One that isn't there has none. */
    private suspend fun songsNow(id: String): Set<String>? = try {
        api().wholePlaylist(id).toSet()
    } catch (e: SubsonicException) {
        if (e.code == GONE) emptySet() else null
    } catch (e: IOException) {
        Log.i(TAG, "what a change takes out can't be known: $e")
        null
    } catch (_: HttpException) {
        null
    }

    private suspend fun before(playlist: String, change: PlaylistChange, began: Long): List<From> {
        val followed = followed()
        val own = playlist in followed
        val taken = mutableListOf<From>()
        val over = followed.filter { it != playlist && mayBeRuled(it) }
        // What it gains, if only its songs change. Null: that can't be said.
        var gains: Set<String>? = null
        if (change is PlaylistChange.Songs) {
            val (was, now) = change.was.toSet() to change.now.toSet()
            gains = now - was
            val songs = was - now
            if (own) {
                forget(gains, playlist)
                if (songs.isNotEmpty()) taken += From(playlist, songs, unlessThere = false, ruled = false)
            }
            val marks = losses.of(owner)
            if (songs.isEmpty() && over.none { f -> marks.byHand(sourceId(f), now()).any { it in gains } }) return taken
        }
        val whole = own && change !is PlaylistChange.Songs
        if (over.isEmpty() && !whole) return taken
        val before = try {
            rules()
        } catch (e: IOException) {
            if (e !is NotNavidromeException) Log.i(TAG, "what a change takes out of folders can't be known: $e")
            over.forEach { forget(gains, it) }
            if (whole) forget(null, playlist)
            // Without folders there's still the playlist itself.
            if (whole && change == PlaylistChange.Deleted) songsNow(playlist)?.let { taken += From(playlist, it, unlessThere = false, ruled = false) }
            return taken
        }
        if (change is PlaylistChange.Rules && before[playlist] == change.rules) return taken

        val newRules = change is PlaylistChange.Rules
        val ruled = before.filterValues { it != null }.keys + setOfNotNull(playlist.takeIf { newRules })
        val known = HashMap<String, Set<String>?>()
        suspend fun songs(id: String): Set<String>? = if (id in known) known[id] else {
            // The server may answer with what a smart one was a few seconds ago.
            (if (id in ruled && !settled(began)) null else songsNow(id)).also { known[id] = it }
        }
        suspend fun all(ids: Collection<String>): Set<String>? {
            val all = HashSet<String>()
            for (id in ids) all += songs(id) ?: return null
            return all
        }
        val rulesAfter = when (change) {
            is PlaylistChange.Songs -> before.also { known[playlist] = change.now.toSet() }
            is PlaylistChange.Rules -> before + (playlist to change.rules)
            // Made of nothing.
            PlaylistChange.Deleted -> before + (playlist to JsonObject(mapOf("any" to JsonArray(emptyList()))))
        }
        for (one in over + listOfNotNull(playlist.takeIf { whole })) {
            val had = FolderRules.madeOf(before, one)
            val has = FolderRules.madeOf(rulesAfter, one)
            if (has == null) { forget(gains, one); continue }
            val changes = playlist in has && had != null && playlist in had
            if (had == has && !changes) continue
            if (gains != null && playlist in has) forget(gains, one)
            val came = has - had.orEmpty()
            if (newRules && playlist in has) forget(null, one)
            else if (came.isNotEmpty()) forget(all(came), one)
            if (had == null) continue
            val songs = HashSet<String>()
            if (changes) {
                if (change is PlaylistChange.Songs) songs += change.was
                else if (newRules) songs += songs(playlist) ?: continue
            }
            songs += all(had - has) ?: continue
            if (songs.isEmpty()) continue
            songs -= all(has.filter { !newRules || it != playlist }) ?: continue
            taken += From(one, songs, unlessThere = newRules && playlist in has, ruled = has.any { it in ruled })
        }
        return taken
    }

    private suspend fun after(playlist: String, from: List<From>, began: Long) {
        if (from.all { it.songs.isEmpty() }) return
        val followed = followed()
        // Navidrome works a smart one's songs out afresh the first time it's fetched after its rules changed.
        val there = if (from.any { it.unlessThere }) songsNow(playlist) else null
        val settled = settled(began)
        for (f in from) {
            if (f.playlist !in followed || (f.ruled && !settled)) continue
            val songs = if (f.unlessThere) f.songs - (there ?: continue) else f.songs
            if (songs.isNotEmpty()) losses.tookOut(owner, sourceId(f.playlist), songs, now())
        }
    }

    private companion object {
        const val TAG = "Sync"
        const val GONE = 70
        /** Navidrome's smart playlist refresh delay is 5 s unless its admin changed it. */
        const val SETTLE_MS = 6_000L
        fun sourceId(playlist: String) = PlaylistEditor.sourceId(playlist)
        fun playlistOf(source: String): String? = source.removePrefix(sourceId("")).takeIf { it != source }
    }
}
