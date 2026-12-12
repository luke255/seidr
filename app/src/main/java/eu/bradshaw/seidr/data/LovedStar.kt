package eu.bradshaw.seidr.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * The star on Loved, per user (by `Graph.user`), so it can sit in Home's
 * Starred row. Loved isn't a server object, so there's nothing to star there:
 * this is kept here, and `SettingsSync` shares it with their other devices.
 */
class LovedStar(context: Context, private val user: StateFlow<String?>, scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("loved_star", Context.MODE_PRIVATE)

    private val _at = MutableStateFlow(read(user.value))
    /** When this user starred Loved (ISO 8601), or null if they haven't. */
    val at: StateFlow<String?> = _at.asStateFlow()

    init {
        scope.launch { user.drop(1).collect { _at.value = read(it) } }
    }

    /** What another device says (see `SettingsSync`). */
    fun take(user: String, at: String?) {
        prefs.edit { if (at == null) remove(user) else putString(user, at) }
        if (user == this.user.value) _at.value = at
    }

    fun read(user: String?) = user?.let { prefs.getString(it, null) }

    fun set(on: Boolean) {
        val u = user.value ?: return
        val now = if (on) java.time.Instant.now().toString() else null
        prefs.edit { if (now == null) remove(u) else putString(u, now) }
        _at.value = now
    }
}
