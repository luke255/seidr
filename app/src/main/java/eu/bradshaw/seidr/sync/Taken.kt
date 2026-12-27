package eu.bradshaw.seidr.sync

import android.util.Log
import eu.bradshaw.seidr.data.FolderRules
import eu.bradshaw.seidr.data.NotNavidromeException
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.SourceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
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
    /** Its rules, before and after. [had]: the songs of one that isn't just playlists ([Taking.songsBefore]). */
    data class Rules(val was: JsonObject, val now: JsonObject, val had: Set<String>? = null) : PlaylistChange
    data object Deleted : PlaylistChange
}

/** Every write that can move songs is made in here. */
interface Taking {
    suspend fun <T> around(playlistId: String, change: PlaylistChange, write: suspend () -> T): T

    /**
     * The songs of a smart playlist whose rules are about to be read and changed: once they have, nobody can say. Null: not
     * known, or nothing's downloaded that goes by them. **To be over before the rules are written**: asked at the same moment,
     * Navidrome may keep what the old rules make as the new ones' songs, and answer with it from then on.
     */
    suspend fun songsBefore(playlistId: String): Set<String>? = null

    object None : Taking {
        override suspend fun <T> around(playlistId: String, change: PlaylistChange, write: suspend () -> T): T = write()
    }
}

/**
 * What [owner]'s changes made here take out of what's downloaded, noted so that a sync lets go of it without asking. One for
 * each account, for as long as the app runs.
 *
 * **A note names only songs its source no longer has because of that change.** Worse than none is one naming a song that's
 * still there: when the server loses it, it's deleted and nobody's asked. What can't be known isn't noted.
 *
 * **An edit never waits for this (but for [songsBefore], and not for long), and nothing is asked between its reading a
 * playlist and its writing it.** What it took out
 * is worked out once it's written ([workOut]); for the folders over it by the playlists they're made of, not their own lists,
 * which the server works out late: as they all are by then, and back from there through what was done here. Another edit
 * meanwhile has it start again. A sync waits for it ([settled]) before it judges; if the app closes first, there's no note.
 */
class Taken(
    private val losses: LossStore,
    private val owner: String,
    private val scope: CoroutineScope,
    private val api: () -> SubsonicApi,
    /** The sources they have downloaded. */
    private val sources: suspend () -> Collection<String>,
    /** Every playlist's rules (none: an ordinary one), from the server now. */
    private val rules: suspend () -> Map<String, JsonObject?>,
    /** Whether this playlist may go by rules: any but an ordinary one, as far as is known. */
    private val mayBeRuled: (playlistId: String) -> Boolean,
    /** Each playlist's songs, as last seen. */
    private val seen: () -> Map<String, List<String>>,
    private val now: () -> Long = System::currentTimeMillis,
    /** A move is several edits: what's worked out between them would only be done again. */
    private val pauseMs: Long = 500,
    /** How long a sync waits. After that it asks, if it comes to that. */
    private val patienceMs: Long = 15_000,
    /** How long new rules wait for what the old ones make. After that they go without, and a sync asks if it comes to that. */
    private val hadMs: Long = 3_000,
) : Taking {
    /** [had]: a deleted one's songs, as far as is known. */
    private class Done(val playlist: String, val change: PlaylistChange, val had: Set<String>?, val ruled: Boolean) {
        val gone: Set<String> = when (change) {
            is PlaylistChange.Songs -> change.was.toSet() - change.now.toSet()
            is PlaylistChange.Rules -> emptySet()
            PlaylistChange.Deleted -> had.orEmpty()
        }
        val came: Set<String> = if (change is PlaylistChange.Songs) change.now.toSet() - change.was.toSet() else emptySet()
        /** Songs that only came take nothing out. */
        val takes get() = change !is PlaylistChange.Songs || gone.isNotEmpty()
    }

    // All of these with this object locked.
    private var writing = 0
    /** Two were written at once, so nobody knows which was first. */
    private var mixed = false
    /** What's been done since it was last worked out, in order. */
    private var done = listOf<Done>()
    /** By playlist: notes taken away because an edit might put the songs back. They're good still if it didn't. */
    private val again = HashMap<String, Set<String>>()
    /** Hearts and plays from before this have come through. */
    private var since = 0L
    /** What each playlist had as it was last seen before all that. */
    private var had = emptyMap<String, List<String>>()
    /** By playlist: what edits here took out of it, which [had] may not know yet. */
    private val left = HashMap<String, Set<String>>()
    private var looking: Job? = null
    private val quiet = MutableStateFlow(true)

    override suspend fun <T> around(playlistId: String, change: PlaylistChange, write: suspend () -> T): T {
        if (change is PlaylistChange.Rules && change.was == change.now) return write()
        val one = begin(playlistId, change)
        var arrived = false
        // One that throws may have got there or not, so it notes nothing.
        try { return write().also { arrived = true } } finally { end(one, arrived) }
    }

    override suspend fun songsBefore(playlistId: String) = withTimeoutOrNull(hadMs) {
        val followed = followed()
        if (playlistId in followed || followed.any(mayBeRuled)) songsNow(playlistId) else null
    }

    /**
     * What it may put back somewhere isn't noted there any more from here on: if the app closes now, a sync asks once too often,
     * not once too few.
     */
    @Synchronized private fun begin(playlist: String, change: PlaylistChange): Done {
        looking?.cancel()
        looking = null
        if (writing++ > 0) mixed = true
        quiet.value = false
        val last = seen()
        if (done.isEmpty() && again.isEmpty()) {
            since = now() - SETTLE_MS
            had = last
            left.entries.removeAll { (p, songs) -> songs.none { it in last[p].orEmpty() } }
        }
        val songs = if (change == PlaylistChange.Deleted) last[playlist]?.toSet()?.minus(left[playlist].orEmpty()) else null
        val one = Done(playlist, change, songs, mayBeRuled(playlist))
        if (one.came.isNotEmpty()) {
            forget(one.came) { it == playlist }
            keep(forget(one.came) { it != playlist && mayBeRuled(it) })
        }
        if (change is PlaylistChange.Rules) keep(forget(null) { it == playlist || mayBeRuled(it) })
        return one
    }

    private fun forget(songs: Collection<String>?, from: (playlist: String) -> Boolean) =
        losses.putIn(owner, songs) { s -> playlistOf(s)?.let(from) ?: false }

    private fun keep(notes: Map<String, Set<String>>) {
        for ((s, songs) in notes) playlistOf(s)?.let { again[it] = again[it].orEmpty() + songs }
    }

    @Synchronized private fun end(one: Done, arrived: Boolean) {
        writing--
        if (arrived) {
            done = done + one
            left[one.playlist] = left[one.playlist].orEmpty() - one.came + one.gone
        }
        if (writing > 0) return
        if (again.isEmpty() && done.none { it.takes }) return over()
        // Lazily, so it's here before it runs.
        looking = scope.launch(start = CoroutineStart.LAZY) { look() }.also { it.start() }
    }

    private fun over() {
        done = emptyList()
        again.clear()
        mixed = false
        looking = null
        quiet.value = true
    }

    /** Once what's been done so far is noted, or it's taken too long. */
    suspend fun settled() {
        if (withTimeoutOrNull(patienceMs) { quiet.first { it } } == null) Log.i(TAG, "a sync goes on without knowing what the last edits took out")
    }

    private class Lost(val songs: Set<String>, val ruled: Boolean)

    private suspend fun look() {
        val me = currentCoroutineContext().job
        val found = try {
            delay(pauseMs)
            workOut(followed())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "what a change took out can't be known: $e")
            emptyMap()
        }
        val followed = try { followed() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        // Whoever edits next has to wait for this to be written, and then takes back what isn't so any more.
        synchronized(this) {
            if (looking !== me) return
            for ((f, lost) in found) if (f in followed && lost.songs.isNotEmpty() && (!lost.ruled || calm())) losses.tookOut(owner, sourceId(f), lost.songs, now())
            over()
        }
    }

    /** No heart or play from here since then. */
    private fun calm() = losses.factsMovedAt(owner) < since

    /**
     * What the edits so far took out of the playlists themselves and of what's made of them, from the lists as they are now.
     * [done] and the rest stay as they are till it's over: whatever changes them cancels this first.
     */
    private suspend fun workOut(followed: List<String>): Map<String, Lost> {
        val done = synchronized(this) { done }
        val found = HashMap<String, Lost>()
        val line = Semaphore(AT_ONCE)
        suspend fun fetch(ids: Collection<String>) = coroutineScope {
            ids.map { p -> async { p to line.withPermit { songsNow(p) } } }.awaitAll().toMap()
        }
        // Even here: somebody may have added one again between the edit's reading the playlist and its writing it.
        val gone = done.filter { it.playlist in followed }.groupBy { it.playlist }
            .mapValues { (_, all) -> all.fold(emptySet<String>()) { gone, d -> gone - d.came + d.gone } }.filterValues { it.isNotEmpty() }
        val songs = HashMap(fetch(gone.keys))
        for ((p, all) in gone) songs[p]?.let { there -> found[p] = Lost(all - there, ruled = false) }
        if (followed.none(mayBeRuled)) return found
        val now = try {
            rules()
        } catch (e: IOException) {
            if (e !is NotNavidromeException) Log.i(TAG, "what a change took out of folders can't be known: $e")
            return found
        }
        // What each was made of: now, and before each change, the last of them first.
        fun shape(rules: Map<String, JsonObject?>) = followed.filter { rules[it] != null }.associateWith { FolderRules.madeOf(rules, it) }
        val shapes = mutableListOf(shape(now))
        // Of two at once nobody knows what was before which.
        val back = if (mixed) emptyList() else done.asReversed()
        var then = now
        for (d in back) {
            if (d.change is PlaylistChange.Rules) then = then + (d.playlist to d.change.was)
            shapes += if (d.change is PlaylistChange.Rules) shape(then) else shapes.last()
        }
        fun ever(f: String) = shapes.mapNotNull { it[f] }
        val changed = back.mapTo(HashSet()) { it.playlist }
        // Those that lost nothing needn't be looked at.
        val touched = shapes[0].filter { (f, made) -> made != null && (f in again || ever(f).any { it != made || it.any(changed::contains) }) }.keys
        fun ruled(p: String) = now[p] != null || done.any { it.playlist == p && (it.change is PlaylistChange.Rules || (it.change == PlaylistChange.Deleted && it.ruled)) }
        val calm = calm()
        // The server may answer with what a smart one was a few seconds ago.
        val (late, sure) = touched.flatMap(::ever).flatten().distinct().partition { ruled(it) && !calm }
        songs += fetch(sure - songs.keys)
        songs += late.associateWith { null }
        val hads = HashMap<String, HashSet<String>>()
        val has = HashMap<String, Set<String>>()
        for (f in touched) {
            val lists = shapes[0].getValue(f)!!.map { songs[it] }
            if (null in lists) continue
            has[f] = lists.flatMapTo(HashSet()) { it!! }
            hads[f] = HashSet(again[f].orEmpty())
        }
        // Back from there, change by change.
        for ((d, shape) in back.zip(shapes.drop(1))) {
            songs[d.playlist] = when (d.change) {
                is PlaylistChange.Songs -> songs[d.playlist]?.let { it - (d.came - d.gone) + d.gone }
                is PlaylistChange.Rules -> d.change.had
                PlaylistChange.Deleted -> d.had
            }
            for ((f, all) in hads) shape[f]?.forEach { p -> songs[p]?.let(all::addAll) }
        }
        for ((f, all) in hads) {
            val made = shapes[0].getValue(f)!!
            // One that another in it had when it was last seen, and nobody here took out of that: the server has lost it since.
            fun elsewhere(s: String) = made.any { p -> !ruled(p) && s in had[p].orEmpty() && s !in left[p].orEmpty() }
            found[f] = Lost((all - has.getValue(f)).filterNotTo(HashSet(), ::elsewhere), ruled = ever(f).flatten().any(::ruled))
        }
        return found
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

    /** Null if the server won't say. One that isn't there has none. */
    private suspend fun songsNow(id: String): Set<String>? = try {
        api().wholePlaylist(id).toSet()
    } catch (e: SubsonicException) {
        if (e.code == GONE) emptySet() else null
    } catch (e: IOException) {
        Log.i(TAG, "what a change took out can't be known: $e")
        null
    } catch (_: HttpException) {
        null
    }

    private companion object {
        const val TAG = "Sync"
        const val GONE = 70
        /** Fewer than OkHttp's five to a server, so an edit never waits behind them. */
        const val AT_ONCE = 4
        /** Navidrome's smart playlist refresh delay is 5 s unless its admin changed it. */
        const val SETTLE_MS = 6_000L
        fun sourceId(playlist: String) = PlaylistEditor.sourceId(playlist)
        fun playlistOf(source: String): String? = source.removePrefix(sourceId("")).takeIf { it != source }
    }
}
