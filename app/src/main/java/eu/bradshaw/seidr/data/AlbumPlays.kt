package eu.bradshaw.seidr.data

import android.content.Context
import eu.bradshaw.seidr.data.api.Album
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Albums played from their own page (or from the car), newest first, for the
 * car's Recent tab. A song played from search, a playlist or Liked Songs
 * doesn't count. Local only, like [PlaylistPlays]; keeps enough to show the
 * album without a server round trip.
 */
class AlbumPlays(context: Context, private val user: () -> String?) {
    @Serializable
    data class Play(val id: String, val name: String, val artist: String, val coverArt: String?, val at: Long)

    private val prefs = context.getSharedPreferences("album_plays", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    /** Each person's own, read once while they're in use. */
    private var loaded: Pair<String, List<Play>>? = null

    @Synchronized
    fun recent(): List<Play> {
        val me = user() ?: return emptyList()
        loaded?.takeIf { it.first == me }?.let { return it.second }
        // From before several accounts: the first one's.
        prefs.getString(KEY, null)?.let { prefs.edit().putString("$KEY:$me", it).remove(KEY).apply() }
        val plays = prefs.getString("$KEY:$me", null)?.let { runCatching { json.decodeFromString<List<Play>>(it) }.getOrNull() }.orEmpty()
        loaded = me to plays
        return plays
    }

    @Synchronized
    fun record(album: Album) {
        val play = Play(album.id, album.name, album.artistLine, album.coverArt, System.currentTimeMillis())
        val me = user() ?: return
        val plays = (listOf(play) + recent().filter { it.id != album.id }).take(MAX)
        loaded = me to plays
        prefs.edit().putString("$KEY:$me", json.encodeToString(plays)).apply()
    }

    private companion object {
        const val KEY = "plays"
        const val MAX = 50
    }
}
