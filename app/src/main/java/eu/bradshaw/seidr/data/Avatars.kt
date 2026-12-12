package eu.bradshaw.seidr.data

import android.util.Log
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Everyone's picture, for the account picker. Navidrome has nowhere to keep
 * one, but it does keep playlist pictures, so each user's is the picture of a
 * private, empty playlist of theirs called [NAME], which makes it follow them
 * to their other devices. That list is hidden everywhere in the app. A copy is
 * kept here, as the picker shows before anyone is in use, or online.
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
        .filter { isProfileList(it.name) && it.owner?.trim().equals(p.username.trim(), ignoreCase = true) }.sortedBy { it.created.orEmpty() }

    /** Brings [p]'s picture up to date with the server, as [p]. Throws [IOException] when it can't be asked. */
    suspend fun refresh(p: Profile): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            if (p.guest) return@withLock
            val list = lists(graph.client.strictFor(p.config), p).firstOrNull()
            if (list == null) {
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
            val id = found ?: (api.createPlaylist(NAME, emptyList()).ok().playlist?.id ?: throw IOException("no id"))
            try {
                // Navidrome can be set to make new playlists public.
                if (found == null) api.updatePlaylist(id, public = false).ok()
                navidrome.setPlaylistPicture(id, jpeg)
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
            val api = graph.client.strictFor(p.config)
            for (l in lists(api, p)) api.deletePlaylist(l.id).ok()
            forget(p)
        }
    }

    /** [refresh] for everyone signed in here, quietly. */
    suspend fun refreshAll() {
        for (p in graph.settings.profiles.value) runCatching { refresh(p) }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.i("Avatars", "couldn't check a picture: $it")
        }
    }

    companion object {
        const val NAME = "Seidr: Profile"
        private const val SIZE = 600
        fun isProfileList(name: String) = name.trim() == NAME
    }
}
