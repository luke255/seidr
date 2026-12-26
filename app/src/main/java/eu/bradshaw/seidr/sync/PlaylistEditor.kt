package eu.bradshaw.seidr.sync

import android.util.Log
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.EditType
import eu.bradshaw.seidr.data.db.OfflineDao
import eu.bradshaw.seidr.data.db.PendingEdit
import eu.bradshaw.seidr.data.db.SourceType
import retrofit2.HttpException
import java.io.IOException

sealed interface EditResult {
    /** Written to the server. */
    data object Applied : EditResult
    /** Server out of reach: saved and replayed on reconnect. */
    data object Queued : EditResult
    /** The playlist changed elsewhere since it was loaded; nothing was written. */
    data object Conflict : EditResult
    data class Failed(val message: String) : EditResult
}

/**
 * Every playlist write goes through here. Online edits go straight to the
 * server and are followed by a sync of that playlist; the app never treats its
 * own idea of the list as the truth. Offline adds, removes and renames are
 * stored as intents and replayed against a fresh fetch.
 *
 * Create, delete and reorder need the server there and then: reorder has to
 * rewrite the whole list, which is only safe against a list we just fetched.
 */
/** Where offline edits wait (Room in the app, a list in tests). */
interface EditQueue {
    suspend fun insertEdit(edit: PendingEdit)
    suspend fun edits(): List<PendingEdit>
    /** It's about to be sent, to a playlist with [before] of its song in it. */
    suspend fun noteEdit(id: Long, before: Int)
    suspend fun deleteEdit(id: Long)
}

/** [owner]'s waiting edits (a `Profile`'s id). */
fun OfflineDao.asEditQueue(owner: String) = object : EditQueue {
    override suspend fun insertEdit(edit: PendingEdit) = this@asEditQueue.insertEdit(edit.copy(owner = owner))
    override suspend fun edits() = this@asEditQueue.edits(owner)
    override suspend fun noteEdit(id: Long, before: Int) = this@asEditQueue.noteEdit(id, before)
    override suspend fun deleteEdit(id: Long) = this@asEditQueue.deleteEdit(id)
}

class PlaylistEditor(
    private val api: () -> SubsonicApi,
    private val dao: EditQueue,
    /** Looks up the user-facing wording of the errors; tests leave it blank. */
    private val text: (Int) -> String = { "" },
    /** A playlist this device made (or copied): counts as played, so Recent puts it first. */
    private val onCreated: (playlistId: String) -> Unit = {},
    /** What others see listed changed (shared, renamed, gone), which the server tells nobody. */
    private val onListing: () -> Unit = {},
    /** They took these songs out themselves (all of them: deleted the playlist), so no sync need ask about them ([DeletionRules]). */
    private val onTaken: (playlistId: String, songIds: List<String>) -> Unit = { _, _ -> },
    private val afterEdit: (playlistId: String) -> Unit,
) {
    /** Whole, or it throws: a song past the cut would look already gone, and a place worked out from it be another song's. */
    private suspend fun fresh(playlistId: String): List<String> {
        val p = api().getPlaylist(playlistId).ok().playlist ?: throw IOException("no playlist in response")
        if (p.entry.size != p.songCount) throw Incomplete("incomplete playlist (${p.entry.size} of ${p.songCount})")
        return p.entry.map { it.id }
    }

    private class Incomplete(message: String) : IOException(message)

    /** [queued]: what to keep for later if the server can't be reached, as it is by then. */
    private suspend fun attempt(playlistId: String, queued: List<PendingEdit>?, block: suspend () -> Unit): EditResult = try {
        block()
        afterEdit(playlistId)
        EditResult.Applied
    } catch (e: SubsonicException) {
        EditResult.Failed(e.message ?: text(R.string.sync_server_error))
    } catch (e: IOException) {
        if (queued != null) {
            queued.forEach { dao.insertEdit(it) }
            EditResult.Queued
        } else EditResult.Failed(text(R.string.sync_cant_reach))
    } catch (e: HttpException) {
        // An error that isn't Subsonic's own (a proxy's, mostly) turns nothing down for good.
        Log.w("Editor", "edit of $playlistId: $e")
        if (queued != null) {
            queued.forEach { dao.insertEdit(it) }
            EditResult.Queued
        } else EditResult.Failed(text(R.string.sync_server_error))
    }

    /** Several songs are queued as one intent each. [seen]: the playlist's songs, if the server was asked just now. */
    suspend fun add(playlistId: String, songIds: List<String>, seen: List<String>? = null): EditResult =
        attempt(playlistId, songIds.mapIndexed { i, id ->
            // One that's in here twice comes after its other self.
            PendingEdit(playlistId = playlistId, type = EditType.ADD, songId = id, before = seen?.let { s -> s.count { it == id } + songIds.take(i).count { it == id } })
        }) {
            api().updatePlaylist(playlistId, songIdsToAdd = songIds).ok()
        }

    /** Undo for [add]: the last copy of each of [songIds] comes off again. */
    suspend fun undoAdd(playlistId: String, songIds: List<String>): EditResult = attempt(playlistId, null) {
        val indexes = EditResolver.undoAdd(fresh(playlistId), songIds)
        if (indexes.isNotEmpty()) api().updatePlaylist(playlistId, songIndexesToRemove = indexes).ok()
        onTaken(playlistId, songIds)
    }

    /** The playlist's songs as the server has them now, or null if it can't be asked. */
    suspend fun songsOf(playlistId: String): List<String>? = try {
        fresh(playlistId)
    } catch (_: SubsonicException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: HttpException) {
        null
    }

    suspend fun remove(playlistId: String, songId: String, indexHint: Int?): EditResult {
        val waits = mutableListOf(PendingEdit(playlistId = playlistId, type = EditType.REMOVE, songId = songId, indexHint = indexHint))
        return attempt(playlistId, waits) {
            val now = fresh(playlistId)
            waits[0] = waits[0].copy(before = now.count { it == songId })
            val index = EditResolver.removeIndex(now, songId, indexHint)
            if (index != null) api().updatePlaylist(playlistId, songIndexesToRemove = listOf(index)).ok()
            onTaken(playlistId, listOf(songId))
        }
    }

    /**
     * Undo for [remove]: the song goes back, in its place if the playlist is
     * otherwise as it was ([before], its songs before the remove), else on the end.
     * Restoring the place rewrites the list, like a reorder and under the same
     * guard: a fresh fetch must hold exactly [before]'s songs.
     */
    suspend fun undoRemove(playlistId: String, songId: String, before: List<String>): EditResult = attempt(playlistId, null) {
        api().updatePlaylist(playlistId, songIdsToAdd = listOf(songId)).ok()
        EditResolver.undoRemove(fresh(playlistId), before)?.let { api().replacePlaylistSongs(playlistId, it).ok() }
    }

    /** Undo for [delete]: the playlist again, as a new one (same name, songs and sharing). Its new id, or null. */
    suspend fun undoDelete(name: String, songIds: List<String>, shared: Boolean): String? =
        create(name, songIds)?.also { id -> if (shared) runCatching { api().updatePlaylist(id, public = true).ok(); onListing() } }

    suspend fun rename(playlistId: String, name: String): EditResult =
        attempt(playlistId, listOf(PendingEdit(playlistId = playlistId, type = EditType.RENAME, name = name))) {
            api().updatePlaylist(playlistId, name = name).ok()
            onListing()
        }

    suspend fun reorder(playlistId: String, seen: List<String>, desired: List<String>): EditResult {
        var conflict = false
        val r = attempt(playlistId, null) {
            val order = EditResolver.reorder(fresh(playlistId), seen, desired)
            if (order == null) conflict = true
            else api().replacePlaylistSongs(playlistId, order).ok()
        }
        return if (conflict) EditResult.Conflict else r
    }

    /**
     * Returns the new playlist's id, or null on failure. New playlists are
     * private: createPlaylist takes no visibility, so the server's default
     * (Navidrome can make new ones public) is undone straight after.
     */
    suspend fun create(name: String, songIds: List<String>): String? = try {
        val pl = api().createPlaylist(name, songIds).ok().playlist
        if (pl != null && pl.public) {
            runCatching { api().updatePlaylist(pl.id, public = false).ok() }
                .onFailure { Log.w("Editor", "couldn't make ${pl.id} private: $it") }
        }
        pl?.id?.also(onCreated)
    } catch (e: Exception) {
        Log.w("Editor", "create failed: $e")
        null
    }

    /** Shares a playlist with everyone on the server (Subsonic's "public"), or stops sharing it. Needs the server. */
    suspend fun setShared(playlistId: String, shared: Boolean): EditResult = attempt(playlistId, null) {
        api().updatePlaylist(playlistId, public = shared).ok()
        onListing()
    }

    /** Changes a playlist's comment, which is where Seiðr says what kind of folder one is. Needs the server. */
    suspend fun setComment(playlistId: String, comment: String): EditResult = attempt(playlistId, null) {
        api().updatePlaylist(playlistId, comment = comment).ok()
        onListing()
    }

    /**
     * A private copy of a playlist that can't be edited here, owned by this
     * login, from a fresh fetch: same name (or [name]), same songs in the same
     * order, from then on its own. Returns the new playlist's id, or null on failure.
     */
    suspend fun copy(playlistId: String, name: String? = null): String? {
        val source = try {
            api().getPlaylist(playlistId).ok().playlist
        } catch (e: Exception) {
            Log.w("Editor", "copy of $playlistId: fetch failed: $e")
            null
        } ?: return null
        return create(name ?: source.name, source.entry.map { it.id })
    }

    suspend fun delete(playlistId: String): EditResult = attempt(playlistId, null) {
        val had = songsOf(playlistId)
        api().deletePlaylist(playlistId).ok()
        if (had != null) onTaken(playlistId, had)
        onListing()
    }

    /**
     * Replays offline edits in order. Each is resolved by song id against a
     * fresh fetch; one whose target is already gone, or that got there though its
     * answer was lost, is dropped. Stops at the
     * first failure that isn't the server's own refusal and keeps the rest for next time.
     */
    suspend fun replayPending() {
        // Each playlist as it was fetched just now, with what's been done to it since.
        val lists = mutableMapOf<String, MutableList<String>>()
        // The ones that wouldn't come whole: their edits wait, in order, and nobody else's do.
        val partial = mutableSetOf<String>()
        for (edit in dao.edits()) {
            if (edit.playlistId in partial) continue
            try {
                when (edit.type) {
                    EditType.ADD, EditType.REMOVE -> {
                        val songId = edit.songId ?: ""
                        val adding = edit.type == EditType.ADD
                        // An add only counts by it, but a remove goes by place: another device may have moved things since the last one.
                        val list = lists[edit.playlistId]?.takeIf { adding } ?: fresh(edit.playlistId).toMutableList().also { lists[edit.playlistId] = it }
                        val now = list.count { it == songId }
                        val index = if (adding) null else EditResolver.removeIndex(list, songId, edit.indexHint)
                        if (!EditResolver.arrived(adding, edit.before, now) && (adding || index != null)) {
                            if (edit.before != now) dao.noteEdit(edit.id, now)
                            if (index == null) { api().updatePlaylist(edit.playlistId, songIdsToAdd = listOf(songId)).ok(); list += songId }
                            else { api().updatePlaylist(edit.playlistId, songIndexesToRemove = listOf(index)).ok(); list.removeAt(index); onTaken(edit.playlistId, listOf(songId)) }
                        }
                    }
                    EditType.RENAME -> { api().updatePlaylist(edit.playlistId, name = edit.name).ok(); onListing() }
                }
                dao.deleteEdit(edit.id)
            } catch (e: SubsonicException) {
                // A login that needs putting right isn't the edit's fault.
                if (e.code in LOGIN_ERRORS) return
                // The server rejected it (playlist deleted, song gone): nothing to retry.
                Log.w("Editor", "dropping edit $edit: ${e.message}")
                dao.deleteEdit(edit.id)
            } catch (e: Incomplete) {
                partial += edit.playlistId
            } catch (e: IOException) {
                return
            } catch (e: HttpException) {
                Log.w("Editor", "edits wait: $e")
                return
            }
        }
    }

    companion object {
        /** Subsonic's and OpenSubsonic's ways of refusing a login (a key that's no longer valid is 44). */
        private val LOGIN_ERRORS = 40..49

        fun sourceId(playlistId: String) = SourceType.sourceId(SourceType.PLAYLIST, playlistId)
    }
}
