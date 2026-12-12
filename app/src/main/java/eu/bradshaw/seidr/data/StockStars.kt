package eu.bradshaw.seidr.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * The stars on the built-in playlists ([Stock]), per user (by `Graph.user`), so
 * they can sit in Home's Starred row. They aren't server objects, so there's
 * nothing to star there: these are kept here, and `SettingsSync` shares them with
 * the user's other devices.
 */
class StockStars(context: Context, private val user: StateFlow<String?>, scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("stock_stars", Context.MODE_PRIVATE)
    /** From when only Loved could be starred: user to when. */
    private val lovedOnly = context.getSharedPreferences("loved_star", Context.MODE_PRIVATE)

    private val _stars = MutableStateFlow(read(user.value))
    /** When this user starred each ([Stock.key] to ISO 8601). Ones this version doesn't know are kept. */
    val stars: StateFlow<Map<String, String>> = _stars.asStateFlow()

    init {
        scope.launch { user.drop(1).collect { _stars.value = read(it) } }
    }

    fun read(user: String?): Map<String, String> {
        if (user == null) return emptyMap()
        val saved = prefs.getString(user, null) ?: return listOfNotNull(lovedOnly.getString(user, null)?.let { Stock.LOVED.key to it }).toMap()
        return runCatching { Json.decodeFromString<Map<String, String>>(saved) }.getOrNull().orEmpty()
    }

    /** What another device says ([Stock.key] to when, or null for not starred). */
    fun take(user: String, changes: Map<String, String?>) {
        val stars = read(user) - changes.keys + changes.mapNotNull { (k, at) -> at?.let { k to it } }
        prefs.edit { putString(user, Json.encodeToString(stars)) }
        if (user == this.user.value) _stars.value = stars
    }

    private fun set(stars: Map<String, String>) {
        val u = user.value ?: return
        prefs.edit { putString(u, Json.encodeToString(stars)) }
        _stars.value = stars
    }

    fun star(stock: Stock, on: Boolean) =
        set(if (on) _stars.value + (stock.key to java.time.Instant.now().toString()) else _stars.value - stock.key)
}
