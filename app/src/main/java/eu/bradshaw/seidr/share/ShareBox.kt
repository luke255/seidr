package eu.bradshaw.seidr.share

import android.util.Log
import eu.bradshaw.seidr.data.HiddenLists
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * This device's list on the server: the one thing it writes to while a queue is shared. Made when needed, and gone afterwards.
 * Not [public]: only for this person's other devices (`OwnRules`). [id]: it's there already.
 */
internal class ShareBox(private val api: SubsonicApi, private val public: Boolean = true, private var id: String? = null) {
    private val lock = Mutex()
    val list: String? get() = id
    private var closed = false

    /** [news]: worth telling everyone, not just a sign of life. */
    suspend fun put(note: ShareNote, news: Boolean) = put(ShareRules.encode(note), news)

    suspend fun put(comment: String, news: Boolean) = lock.withLock {
        if (closed) return@withLock
        for (attempt in 0..1) {
            val list = id ?: api.createPlaylist(ShareRules.NAME, emptyList()).ok().playlist?.id ?: throw IOException("no id")
            id = list
            try {
                api.updatePlaylist(list, public = public, comment = comment).ok()
                if (news) HiddenLists.ring(api, list)
                return@withLock
            } catch (e: SubsonicException) {
                // Someone deleted it.
                if (e.code != NOT_FOUND || attempt > 0) throw e
                id = null
            }
        }
    }

    suspend fun close() = lock.withLock {
        closed = true
        // A deleted list can't be rung, so it's blanked first: that reads the same as gone.
        id?.let { runCatching { api.updatePlaylist(it, comment = "").ok(); HiddenLists.ring(api, it) } }
        id?.let { runCatching { api.deletePlaylist(it).ok() }.onFailure { e -> Log.i(ShareSession.TAG, "couldn't clear up: $e") } }
        id = null
    }

    companion object {
        /** Subsonic's "the requested data was not found". */
        const val NOT_FOUND = 70

        /** What [note] says in the list [id]; null once it's gone. */
        suspend fun read(api: SubsonicApi, id: String): ShareNote? = try {
            ShareRules.decode(api.getPlaylist(id).ok().playlist?.comment)
        } catch (e: SubsonicException) {
            if (e.code == NOT_FOUND) null else throw e
        }

        /** Removes what this device ([deviceId]) left behind if it was cut off part-way. */
        suspend fun sweep(api: SubsonicApi, me: String, deviceId: String) {
            for (p in api.getPlaylists().ok().playlists?.playlist.orEmpty()) {
                if (!ShareRules.isShareList(p.name) || !ShareRules.same(p.owner, me)) continue
                val note = ShareRules.decode(p.comment)
                if (p.comment.isNullOrBlank() || (note?.ask?.device ?: note?.room?.device) == deviceId) api.deletePlaylist(p.id).ok()
            }
        }
    }
}
