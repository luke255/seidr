package eu.bradshaw.seidr.data

import android.content.Context
import android.util.Log
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.SubsonicClient
import eu.bradshaw.seidr.sync.EditResult
import eu.bradshaw.seidr.sync.PlaylistEditor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.io.IOException

/**
 * What each folder's rules name, from the last listing by Navidrome's own API (Subsonic
 * shows no rules). Kept per login, so folders are there offline.
 */
class FolderStore(context: Context, private val login: () -> ServerConfig?) {
    private val prefs = context.getSharedPreferences("playlist_folders", Context.MODE_PRIVATE)
    private fun key() = login()?.let { SubsonicClient.md5("${it.url}|${it.username.trim().lowercase()}") }

    private val _listed = MutableStateFlow(stored())
    /** Each folder's playlists' ids, by the folder's. */
    val listed: StateFlow<Map<String, List<String>>> = _listed.asStateFlow()

    private fun stored(): Map<String, List<String>> = key()?.let { prefs.getString(it, null) }
        ?.let { runCatching { Json.decodeFromString<Map<String, List<String>>>(it) }.getOrNull() }.orEmpty()

    fun loginChanged() { _listed.value = stored() }

    /** A listing for the login in use. */
    fun noted(list: List<NdPlaylist>) {
        val now = read(list)
        if (now == _listed.value) return
        _listed.value = now
        key()?.let { prefs.edit().putString(it, Json.encodeToString(now)).apply() }
    }

    companion object {
        fun read(list: List<NdPlaylist>): Map<String, List<String>> =
            list.mapNotNull { p -> FolderRules.children(p)?.let { p.id to it } }.toMap()
    }
}

/**
 * Making, moving, renaming and deleting folders, and moving playlists between them. Each
 * works from a listing fetched there and then, and needs the server. A move adds before it
 * takes away, and names come last, so one cut short leaves a playlist in both places or
 * oddly named, never lost.
 */
class Folders(
    private val store: FolderStore,
    private val api: NavidromeApi,
    private val library: Library,
    private val smart: () -> SmartPlaylists,
    private val editor: () -> PlaylistEditor,
    private val deleted: suspend (playlistId: String) -> Unit,
    private val scope: CoroutineScope,
) {
    private val lock = Mutex()

    /** Where a playlist was, so deleting it can be undone: the folders that went with it, and the one that stayed. */
    data class Place(val gone: List<Gone>, val folder: String?)
    data class Gone(val id: String, val name: String, val shared: Boolean, val combined: Boolean)

    private suspend fun fresh(): FolderTree {
        val (list, _) = api.playlists()
        store.noted(list)
        return FolderTree(
            list.filterNot { HiddenLists.isOne(it.name) }.map { Playlist(it.id, it.name, it.comment, it.owner, it.public, readonly = it.rules != null) },
            FolderStore.read(list),
        )
    }

    /** One edit at a time, then every list and open page sees it. */
    private suspend fun edit(vararg touched: String, block: suspend () -> Unit): EditResult = scope.async {
        // Not the screen's to cancel: leaving it part-way mustn't leave the edit there.
        lock.withLock {
            smart().guard {
                try {
                    block()
                } finally {
                    runCatching { fresh(); library.refreshPlaylists() }
                    settle(touched.toList())
                }
            }
        }
    }.await()

    /** Puts [ids] (playlists or folders) in [folder], or at the top. */
    suspend fun move(ids: List<String>, folder: String?): EditResult =
        edit(*ids.toTypedArray(), *listOfNotNull(folder).toTypedArray()) { ids.forEach { place(it, folder) } }

    /** A new folder [name] holding [ids], itself in [folder], played as one if [combined]. Its id is given to [made]. */
    suspend fun create(
        name: String, ids: List<String>, combined: Boolean, folder: String? = null, shared: Boolean = false, made: (String) -> Unit = {},
    ): EditResult = edit(*ids.toTypedArray()) { made(make(name, ids, combined, folder, shared)) }

    private suspend fun make(name: String, ids: List<String>, combined: Boolean, folder: String?, shared: Boolean): String {
        val id = smart().create(name, FolderRules.of(ids), FolderRules.mark(combined), shared) ?: throw IOException("couldn't create a folder")
        // In its place first, so one of [ids] leaving [folder] doesn't empty it.
        if (folder != null) smart().change(folder) { FolderRules.add(it, id) }
        ids.forEach { place(it, id) }
        if (folder != null) place(id, folder)
        return id
    }

    private suspend fun place(id: String, folder: String?) {
        val t = fresh()
        if (folder != null) {
            if (!t.canMove(id, folder)) throw IOException("can't move $id into $folder")
            smart().change(folder) { FolderRules.add(it, id) }
        }
        take(t, id, folder)
        rename(t, id, t.prefixIn(folder) + t.short(id))
        // What a shared folder holds is shared.
        if (folder != null && t[folder]?.public == true) share(t, id, true)
    }

    /** Takes [id] out of every folder but [to], and deletes any left with nothing. */
    private suspend fun take(t: FolderTree, id: String, to: String?, holders: List<String> = t.holders(id)) {
        for (holder in holders - setOfNotNull(to)) {
            val gone = t.emptied(id, holder, to)
            val left = if (gone.isEmpty()) holder else t.parent(gone.last())
            if (left != null) smart().change(left) { FolderRules.remove(it, gone.lastOrNull() ?: id) }
            for (f in gone.reversed()) if (editor().delete(f) == EditResult.Applied) deleted(f)
        }
    }

    private suspend fun rename(t: FolderTree, id: String, name: String) {
        for ((p, n) in t.renames(id, name)) {
            val r = editor().rename(p, n)
            if (r is EditResult.Failed) Log.w(TAG, "couldn't rename $p: ${r.message}")
        }
    }

    private suspend fun share(t: FolderTree, id: String, shared: Boolean): EditResult {
        var result: EditResult = EditResult.Applied
        for (p in listOf(id) + t.descendants(id)) {
            if (t[p]?.public == shared) continue
            val r = editor().setShared(p, shared)
            if (r != EditResult.Applied) result = r
        }
        return result
    }

    /** Calls [id] [name], within the folder it's in. A plain playlist's can wait for the server, as ever. */
    suspend fun rename(id: String, name: String): EditResult {
        val t = library.folders.value
        if (!t.isFolder(id)) return editor().rename(id, t.prefixIn(t.parent(id)) + name)
        return edit(id) { fresh().let { rename(it, id, it.prefixIn(it.parent(id)) + name) } }
    }

    /** Shares [id] and everything in it, or stops. */
    suspend fun setShared(id: String, shared: Boolean): EditResult {
        if (!library.folders.value.isFolder(id)) return editor().setShared(id, shared)
        var result: EditResult = EditResult.Applied
        val r = edit(id) { result = share(fresh(), id, shared) }
        return if (r == EditResult.Applied) result else r
    }

    /** Whether the folder [id] plays as one, with its songs on its page, or only keeps its playlists together. */
    suspend fun setCombined(id: String, combined: Boolean): EditResult {
        var result: EditResult = EditResult.Applied
        val r = edit { result = editor().setComment(id, FolderRules.mark(combined)) }
        return if (r == EditResult.Applied) result else r
    }

    /** Deletes the folder [id]. What's in it moves up to where the folder was. */
    suspend fun delete(id: String): EditResult {
        val above = library.folders.value.parent(id)
        var result: EditResult = EditResult.Applied
        val r = edit(*listOfNotNull(above).toTypedArray()) {
            val t = fresh()
            val folder = t.parent(id)
            val inside = t.children(id)
            if (folder != null) {
                if (inside.isEmpty()) take(t, id, null)
                else smart().change(folder) { FolderRules.replace(it, id, inside) }
            }
            result = editor().delete(id)
            if (result == EditResult.Applied) {
                deleted(id)
                inside.forEach { rename(t, it, t.prefixIn(folder) + t.short(it)) }
            }
        }
        return if (r == EditResult.Applied) result else r
    }

    /** Where [id] is, to be asked before it's deleted. */
    fun placeOf(id: String): Place = library.folders.value.let { t ->
        val gone = t.emptied(id)
        Place(gone.map { Gone(it, t.short(it), t[it]?.public == true, !t.isPlain(it)) }, t.parent(gone.lastOrNull() ?: id))
    }

    /** The playlist [id], just deleted, leaves its folder's rules too. [before]: the folders as they were. */
    suspend fun forget(id: String, before: FolderTree): EditResult =
        // Whether they're left empty goes by the server now: another device may have just added to one.
        edit(*before.ancestors(id).toTypedArray()) { fresh().let { t -> take(t, id, null, before.holders(id).filter(t::isFolder)) } }

    /** [id], a deleted playlist made again, goes back to its [place]. */
    suspend fun putBack(id: String, place: Place): EditResult = edit(id) {
        var last = id
        val now = fresh()
        for (f in place.gone) {
            // It stayed after all: another device had just put something in it.
            if (now.isFolder(f.id)) { place(last, f.id); return@edit }
            last = make(f.name, listOf(last), f.combined, null, f.shared)
        }
        if (place.folder != null) place(last, place.folder)
    }

    private val unsettled = mutableSetOf<String>()
    private var settling: Job? = null

    /**
     * What's in [ids] changed. Navidrome works a folder's songs out again only some seconds
     * after it last did, so the folders over them are fetched once that has passed: open
     * pages reload, and downloads follow.
     */
    fun settle(ids: List<String>) = synchronized(unsettled) {
        unsettled += ids
        // From the last change of a burst.
        settling?.cancel()
        settling = scope.launch {
            delay(SETTLE_MS)
            val due = synchronized(unsettled) { unsettled.toList().also { unsettled.clear() } }
            val t = library.folders.value
            val stale = due.flatMap { listOf(it) + t.ancestors(it) }.filter(t::isFolder).distinct()
            if (stale.isEmpty()) return@launch
            // Fetching the outermost has the server work out every one inside it first.
            stale.filter { t.parent(it) == null }.forEach { runCatching { library.playlist(it) } }
            stale.forEach(library::notifyPlaylistEdited)
            runCatching { library.refreshPlaylists() }
        }
    }

    private companion object {
        const val TAG = "Folders"
        /** Navidrome's smart playlist refresh delay is 5 s unless its admin changed it. */
        const val SETTLE_MS = 6_000L
    }
}
