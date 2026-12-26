package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.db.HistoryDao
import eu.bradshaw.seidr.data.db.PlaylistVersion
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/**
 * A safety net for the user's playlists, on this device. Each time a full
 * fetch shows one of their playlists changed (from any app, or the server),
 * the new state is kept; the earlier ones, and a deleted playlist's last, can
 * be saved as a copy. Nothing here ever writes to the playlist itself.
 *
 * Fed by `Library` (every playlist fetch, and Wi-Fi warming fetches them all),
 * so it only knows states this device saw. A smart playlist's songs are left
 * out (its rules make them); its rules are kept instead ([seenRules], fed by
 * `SmartPlaylists`). So are the "Bad:" and kids' lists the app keeps, and
 * Wrapped! playlists, which nobody edits here.
 */
class PlaylistHistory(
    private val dao: HistoryDao,
    /** Whose history this is now: the active `Profile`'s id. Read as each call starts, so a switch can't mix two people's. */
    private val ownerNow: () -> String = { "" },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    /** A full fetch of [p], one of this login's own. */
    suspend fun seen(p: Playlist, owner: String = ownerNow()) = lock.withLock {
        if (!keeps(p)) return@withLock
        val ids = p.entry.joinToString("\n") { it.id }
        val last = dao.newest(owner, p.id)
        if (last != null && last.songIds == ids && last.name == p.name) {
            if (last.deletedAt != null) dao.setDeleted(last.id, null)
            return@withLock
        }
        dao.insert(PlaylistVersion(playlistId = p.id, name = p.name, songIds = ids, savedAt = now(), owner = owner))
        dao.keepNewest(owner, p.id, KEEP)
        dao.dropOlderThan(now() - MAX_AGE_MS)
    }

    /** Smart playlist [playlistId], named [name], has [rules] (Navidrome's JSON) on the server. */
    suspend fun seenRules(playlistId: String, name: String, rules: JsonObject, owner: String = ownerNow()) = lock.withLock {
        if (BadReports.isBadPlaylist(name) || KidRules.isKidsList(name) || HiddenLists.isOne(name)) return@withLock
        val last = dao.newest(owner, playlistId)
        if (last != null && last.name == name && last.rules?.let(::parseRules) == rules) {
            if (last.deletedAt != null) dao.setDeleted(last.id, null)
            return@withLock
        }
        dao.insert(PlaylistVersion(playlistId = playlistId, name = name, songIds = "", savedAt = now(), rules = rules.toString(), owner = owner))
        dao.keepNewest(owner, playlistId, KEEP)
        dao.dropOlderThan(now() - MAX_AGE_MS)
    }

    /**
     * A listing of every playlist the login can see. One with history that isn't
     * in it has been deleted; one that's back wasn't.
     */
    suspend fun listed(playlists: List<Playlist>, owner: String = ownerNow()) = lock.withLock {
        val present = playlists.mapTo(HashSet()) { it.id }
        for (id in dao.playlistIds(owner)) {
            val newest = dao.newest(owner, id) ?: continue
            val gone = id !in present
            if (gone && newest.deletedAt == null) dao.setDeleted(newest.id, now())
            else if (!gone && newest.deletedAt != null) dao.setDeleted(newest.id, null)
        }
        dao.dropDeletedBefore(owner, now() - MAX_AGE_MS)
    }

    /** This app just deleted [playlistId]. */
    suspend fun deleted(playlistId: String, owner: String = ownerNow()) = lock.withLock {
        dao.newest(owner, playlistId)?.let { if (it.deletedAt == null) dao.setDeleted(it.id, now()) }
    }

    /** Deleted playlist [from] was brought back as a new playlist, [to]: it's no longer deleted, and keeps its history. */
    suspend fun restored(from: String, to: String, owner: String = ownerNow()) = lock.withLock { dao.move(owner, from, to) }

    /** Smart playlist [playlistId]'s rules as last seen, if they ever were. */
    suspend fun rulesOf(playlistId: String, owner: String = ownerNow()): JsonObject? = lock.withLock { dao.newest(owner, playlistId)?.rules?.let(::parseRules) }

    /** [owner] signed out of this device for good. */
    suspend fun clear(owner: String) = lock.withLock { dao.clear(owner) }

    fun versions(playlistId: String) = dao.versions(ownerNow(), playlistId)
    fun deleted() = dao.deleted(ownerNow())

    companion object {
        const val KEEP = 30
        const val MAX_AGE_MS = 90L * 24 * 60 * 60 * 1000

        /** A version's rules, or null if it has none (or they no longer read). */
        fun parseRules(s: String): JsonObject? = runCatching { Json.parseToJsonElement(s) as? JsonObject }.getOrNull()

        fun keeps(p: Playlist) = !p.readonly && !BadReports.isBadPlaylist(p.name) && !KidRules.isKidsList(p.name) &&
            !HiddenLists.isOne(p.name) && WrappedRules.read(p, LocalDate.now()) == null && !WrappedRules.isOurs(p)

        /** How [version] differs from [now]: songs it has that [now] lacks, and songs [now] has that it lacks. */
        fun diff(version: List<String>, now: List<String>): Pair<Int, Int> {
            fun counts(l: List<String>) = l.groupingBy { it }.eachCount()
            val v = counts(version)
            val n = counts(now)
            val missing = v.entries.sumOf { (id, c) -> (c - (n[id] ?: 0)).coerceAtLeast(0) }
            val added = n.entries.sumOf { (id, c) -> (c - (v[id] ?: 0)).coerceAtLeast(0) }
            return missing to added
        }
    }
}
