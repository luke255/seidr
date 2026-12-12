package eu.bradshaw.seidr.data

import android.util.Log
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException

/** Someone on the server as others see them: their picture's cover id, and their colour (a `ThemeChoice` key). */
data class Face(val cover: String?, val theme: String?)

/**
 * Everyone's picture, for the account picker and wherever people are shown.
 * Navidrome has nowhere to keep one, but it does keep playlist pictures, so each
 * user's is the picture of their [SyncedList.PROFILE] playlist, which makes it
 * follow them to their other devices, and lets other people's show it ([faces]).
 * A copy of those signed in here is kept on the device, as the picker shows
 * before anyone is in use, or online.
 */
class Avatars(private val graph: Graph) {
    private val dir = File(graph.app.filesDir, "avatars").apply { mkdirs() }
    private val device = graph.app.getSharedPreferences("device", android.content.Context.MODE_PRIVATE)
    private val lock = Mutex()

    private fun file(p: Profile) = File(dir, "${p.key}.jpg")

    private val _files = MutableStateFlow(scan())
    /** Pictures here, by `Profile.key`; the number changes with the picture. */
    val files: StateFlow<Map<String, Pair<File, Long>>> = _files.asStateFlow()

    private fun scan() = dir.listFiles { f -> f.name.endsWith(".jpg") && f.length() > 0 }.orEmpty()
        .associate { it.name.removeSuffix(".jpg") to (it to it.lastModified()) }

    /** Everyone on the server with a picture or colour, by lowercased username. */
    val faces: StateFlow<Map<String, Face>> = graph.library.allPlaylists.map { faces(it.orEmpty()) }
        .stateIn(graph.scope, SharingStarted.Eagerly, emptyMap())

    private fun keep(p: Profile, jpeg: ByteArray, coverId: String?) {
        val tmp = File(dir, "${p.key}.tmp")
        java.io.FileOutputStream(tmp).use { it.write(jpeg); it.fd.sync() }
        if (!tmp.renameTo(file(p))) { tmp.delete(); return }
        device.edit().putString("avatar:${p.id}", coverId).apply()
        _files.value = scan()
    }

    /** Takes [p]'s picture off this device (signed out, or it has none). */
    fun forget(p: Profile) {
        file(p).delete()
        device.edit().remove("avatar:${p.id}").apply()
        _files.value = scan()
    }

    private suspend fun lists(api: SubsonicApi, p: Profile): List<Playlist> = api.getPlaylists().ok().playlists?.playlist.orEmpty()
        .filter { SyncedList.of(it.name) == SyncedList.PROFILE && it.owner?.trim().equals(p.username.trim(), ignoreCase = true) }.sortedBy { it.created.orEmpty() }

    /** Brings [p]'s picture up to date with the server, as [p]. Throws [IOException] when it can't be asked. */
    suspend fun refresh(p: Profile): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            if (p.guest) return@withLock
            val list = lists(graph.client.strictFor(p.config), p).firstOrNull()
            if (list == null || !SyncedRules.hasPicture(list.comment)) {
                // Gone (or never was). One set here is recorded with its cover id, so this can't drop one that's on its way up.
                if (file(p).exists()) forget(p)
                return@withLock
            }
            // The cover id moves with the picture.
            val cover = list.coverArt ?: return@withLock
            if (file(p).exists() && device.getString("avatar:${p.id}", null) == cover) return@withLock
            fetch(p, cover)?.let { keep(p, it, cover) }
        }
    }

    private fun fetch(p: Profile, cover: String): ByteArray? =
        graph.client.mediaHttpFor(p.config).newCall(Request.Builder().url(graph.client.coverArtUrl(cover, SIZE, p.config)).build()).execute().use { r ->
            if (!r.isSuccessful || r.header("Content-Type")?.startsWith("image/") != true) null else r.body.bytes()
        }

    /** Makes [jpeg] the picture of [p], who is in use. Throws [IOException] if the server won't have it. */
    suspend fun set(p: Profile, jpeg: ByteArray): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            val api = graph.client.strictFor(p.config)
            val navidrome = NavidromeApi(graph.baseHttp) { p.config }
            val found = lists(api, p).firstOrNull()?.id
            val id = found ?: (api.createPlaylist(SyncedList.PROFILE.title, emptyList()).ok().playlist?.id ?: throw IOException("no id"))
            try {
                navidrome.setPlaylistPicture(id, jpeg)
                graph.settingsSync.setPicture(p, true)
            } catch (e: Exception) {
                // Without a picture it would stand for a blank one.
                if (found == null) runCatching { api.deletePlaylist(id).ok() }
                throw e
            }
            keep(p, jpeg, runCatching { lists(api, p).firstOrNull()?.coverArt }.getOrNull())
        }
    }

    /** Back to no picture, here and on the server. Throws [IOException] if it can't. */
    suspend fun remove(p: Profile): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            val lists = lists(graph.client.strictFor(p.config), p)
            val navidrome = NavidromeApi(graph.baseHttp) { p.config }
            // The playlist stays: it has their colour too.
            if (lists.isNotEmpty()) graph.settingsSync.setPicture(p, false)
            for (l in lists) navidrome.removePlaylistPicture(l.id)
            forget(p)
        }
    }

    suspend fun refreshQuietly(p: Profile) {
        runCatching { refresh(p) }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.i("Avatars", "couldn't check a picture: $it")
        }
    }

    companion object {
        private const val SIZE = 600

        internal fun faces(all: List<Playlist>): Map<String, Face> =
            all.filter { SyncedList.of(it.name) == SyncedList.PROFILE && it.owner != null }.sortedBy { it.created.orEmpty() }
                .distinctBy { it.owner!!.trim().lowercase() }
                .associate { pl ->
                    val theme = (SyncedRules.read(SyncedList.PROFILE, pl.comment)[SyncedRules.THEME]?.value as? JsonPrimitive)?.contentOrNull
                    pl.owner!!.trim().lowercase() to Face(pl.coverArt?.takeIf { SyncedRules.hasPicture(pl.comment) }, theme)
                }
    }
}
