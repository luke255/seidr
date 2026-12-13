package eu.bradshaw.seidr.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * When each playlist was last played (epoch ms), per user (by `Graph.user`).
 * Subsonic has no per-playlist play history, so each device notes its own and
 * [SettingsSync] brings them together. Kept as `<user>/<playlist id>`.
 */
class PlaylistPlays(context: Context, private val user: StateFlow<String?>, scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("playlist_plays", Context.MODE_PRIVATE)

    private val _lastPlayed = MutableStateFlow(read(user.value))
    val lastPlayed: StateFlow<Map<String, Long>> = _lastPlayed.asStateFlow()

    init {
        scope.launch { user.drop(1).collect { _lastPlayed.value = read(it) } }
    }

    fun read(user: String?): Map<String, Long> {
        val mine = "${user ?: return emptyMap()}/"
        // From before several accounts: the first one's.
        val old = prefs.all.filterKeys { '/' !in it }
        if (old.isNotEmpty()) prefs.edit().apply {
            for ((k, v) in old) { remove(k); (v as? Long)?.let { putLong(mine + k, it) } }
        }.apply()
        return prefs.all.mapNotNull { (k, v) -> if (k.startsWith(mine)) (v as? Long)?.let { k.removePrefix(mine) to it } else null }.toMap()
    }

    /** What [user] played on other devices. */
    @Synchronized
    fun take(user: String, plays: Map<String, Long>) {
        val was = read(user)
        val newer = plays.filter { (id, at) -> at > (was[id] ?: 0L) }
        if (newer.isEmpty()) return
        prefs.edit().apply { for ((id, at) in newer) putLong("$user/$id", at) }.apply()
        if (user == this.user.value) _lastPlayed.update { it + newer }
    }

    fun record(playlistId: String) {
        val me = user.value ?: return
        val now = System.currentTimeMillis()
        prefs.edit().putLong("$me/$playlistId", now).apply()
        _lastPlayed.update { it + (playlistId to now) }
    }
}
