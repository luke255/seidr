package eu.bradshaw.seidr.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import eu.bradshaw.seidr.vis.VisPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * Every setting is saved in a file and put back from it: each is given each of its values, saved, given every other, and
 * restored, with nothing mocked but where Android keeps preferences. A new setting fails [`every setting is in the file, or
 * said here not to be`] until it's in [hereSettings], follows its person ([Settings.syncedNames]), or is in [left].
 */
class SettingsKeptTest {
    /** What sets it, and its name in the file. */
    private val kept = mapOf(
        "setWifiOnly" to "wifi_only", "setSaveMobileData" to "save_mobile_data", "setReplayGain" to "replay_gain",
        "setKeepAwake" to "keep_awake", "setPlaysInBackground" to "plays_in_background", "setOneQueue" to "one_queue",
        "setAnyonePlays" to "anyone_plays", "setAskWho" to "ask_who", "setAutoUpdate" to "auto_update", "setBetas" to "betas",
        "setBadReports" to "reporting", "setShowInfo" to "vis_info", "setShowStats" to "vis_stats", "setQualityFirst" to "vis_quality_first",
        "setLoved" to "vis_loved", "ban" to "vis_hidden", "setThemeHere" to SettingsFile.THEME_HERE,
        "setTheme" to "theme", "setPlaylistsSort" to "playlists_sort", "setAlbumSort" to "album_sort", "setArtistSort" to "artist_sort",
        "setLibraryGrid" to "library_grid", "setPlaylistSort" to "sort.", "setPlaylistSortDefault" to "playlist_sort_default",
        "setLyricsLookup" to "lyrics_lookup", "setAdvanced" to "advanced_settings", "setShareListening" to "share_listening",
        "setOthersPrivatePlaylists" to "others_private_playlists", "setHideKidsPlaylists" to "hide_kids_playlists", "setHideBadPlaylists" to "hide_bad_playlists",
    )

    /** Not in the file, and why. */
    private val left = mapOf(
        "setLibraryShared" to "where Library was last left, not a choice",
        "setAnswered" to "goes with this device's permissions",
        "setBatteryPromptShown" to "goes with this device's permissions",
        "setTranscodeSupport" to "what the server said",
        "setWarned" to "about flashing lights: each device says so itself",
        "setTypicalLevel" to "what this device can do",
        "setLevelOf" to "what this device can do",
    )

    private val switches = listOf(JsonPrimitive(true), JsonPrimitive(false))
    private fun paths(vararg p: String) = JsonArray(p.map(::JsonPrimitive))

    /** Values to try for one of [hereSettings], besides the one it starts with. */
    private fun values(name: String): List<JsonElement> =
        if (name == "vis_loved" || name == "vis_hidden") listOf(paths("$name/a.milk"), paths("$name/a.milk", "$name/b.milk"), paths()) else switches

    private val synced = mapOf(
        "theme" to listOf("red", "neutral"), "playlists_sort" to PlaylistSort.entries.map { it.key }, "album_sort" to AlbumSort.entries.map { it.key },
        "artist_sort" to ArtistSort.entries.map { it.key }, "playlist_sort_default" to listOf("title", "album"), "sort.p1" to listOf("title", "album"),
    ).mapValues { (_, v) -> v.map(::JsonPrimitive) }

    @Test fun `each of this device's settings comes back, whatever it was and whatever it's been since`() = onEach { d ->
        for (name in d.here().map { it.name }) {
            val before = d.now(name)
            for (was in listOf(before) + values(name)) {
                // Before anybody's touched it, too: that's a choice for some.
                if (was != d.now(name)) d.put(name, was)
                assertEquals(name, was, d.now(name))
                val file = d.save()
                for (since in values(name)) {
                    d.put(name, since)
                    d.restore(file)
                    assertEquals("$name was $was, then $since", was, d.now(name))
                }
                d.reopen()
                assertEquals("$name was $was, once reopened", was, d.now(name))
            }
        }
    }

    @Test fun `each setting that follows its person comes back, and one never chosen is unchosen again`() = onEach { d ->
        for (name in d.settings.syncedNames + "sort.p1") {
            for (was in listOf(null) + (synced[name] ?: switches)) {
                d.choose(name, was)
                val file = d.save()
                for (since in synced[name] ?: switches) {
                    d.choose(name, since)
                    d.restore(file)
                    // What a playlist's order was before it had one of its own isn't in the file: it could be any playlist.
                    if (was != null || name != "sort.p1") assertEquals("$name was $was, then $since", was, d.chosen()[name])
                }
            }
        }
    }

    @Test fun `all of them at once, on a device that's never been used`() {
        val old = Device(tv = false)
        for (s in old.here()) old.put(s.name, (values(s.name) + JsonNull).first { it != old.now(s.name) })
        for (name in old.settings.syncedNames + "sort.p1") old.choose(name, (synced[name] ?: switches).last())
        val new = Device(tv = false)
        new.restore(old.save())
        assertEquals(old.here().associate { it.name to it.get() }, new.here().associate { it.name to it.get() })
        assertEquals(old.chosen(), new.chosen())
    }

    @Test fun `a file that doesn't mention one leaves it alone`() = onEach { d ->
        val changed = d.here().map { it.name }.onEach { name -> d.put(name, values(name).first { it != d.now(name) }) }.associateWith(d::now)
        d.restore(SettingsBackup.write(SettingsBackup()))
        assertEquals(changed, changed.keys.associateWith(d::now))
    }

    /** `vectors/notes/settings-file.json` in seidr-linux is the same, and Linux's tests restore it too. */
    @Test fun `a file from Seiðr for Linux`() {
        val d = Device(tv = false)
        val file = javaClass.getResource("/settings-file.json")!!.readText()
        val names = SettingsBackup.read(file)!!.here
        for (s in d.here()) if (s.name in names) {
            d.put(s.name, values(s.name).first { it != names[s.name] })
            d.restore(file)
            assertEquals(s.name, names[s.name], s.get())
        }
        assertEquals(JsonNull, names["replay_gain"])
        assertEquals("red", (d.chosen()["theme"] as JsonPrimitive).content)
    }

    @Test fun `every setting is in the file, or said here not to be`() {
        val setters = listOf(Settings::class.java, VisPrefs::class.java).flatMap { c -> c.declaredMethods.toList() }
            .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && '$' !in it.name && (it.name.matches(Regex("set[A-Z].*")) || it.name == "ban") }
        assertEquals("a new setting has to be in kept or in left", emptySet<String>(), setters.map { it.name }.toSet() - kept.keys - left.keys)
        assertEquals("these are gone", emptySet<String>(), (kept.keys + left.keys) - setters.map { it.name }.toSet())
        val d = Device(tv = false)
        val names = (d.here().map { it.name } + d.settings.syncedNames + "sort." + SettingsFile.THEME_HERE).toSet()
        assertEquals(names, kept.values.toSet())
        // And it's that one it sets.
        for (m in setters) if (m.name in kept && m.parameterTypes.map { it.simpleName.lowercase() } == listOf("boolean")) for (on in listOf(true, false)) {
            m.invoke(if (m.declaringClass == VisPrefs::class.java) d.vis else d.settings, on)
            val name = kept.getValue(m.name)
            val file = SettingsBackup.read(d.save())!!
            assertEquals(m.name, on, ((file.here[name] ?: file.set[name]?.value) as JsonPrimitive).booleanOrNull)
        }
    }

    private fun onEach(test: (Device) -> Unit) = listOf(false, true).forEach { test(Device(it)) }

    private class Device(private val tv: Boolean) {
        private val files = mutableMapOf<String, Prefs>()
        private val context: Context = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = files.getOrPut(name) { Prefs() }
        }
        private val me = Profile(url = "http://music", username = "alice", password = "x")
        lateinit var settings: Settings
        lateinit var vis: VisPrefs

        init {
            open()
            settings.saveProfile(me)
            settings.activate(me)
            open()
            assertNotNull(settings.active.value)
        }

        private fun open() {
            settings = Settings(context, tv)
            vis = VisPrefs(context, MutableStateFlow(settings.active.value?.userKey), CoroutineScope(Dispatchers.Unconfined))
        }
        fun reopen() = open()

        fun here() = hereSettings(settings, vis)
        fun now(name: String) = here().first { it.name == name }.get()
        /** As the screens do. */
        fun put(name: String, v: JsonElement) = here().first { it.name == name }.put(SettingsBackup(here = mapOf(name to v)))
        fun chosen() = settings.chosen(me.userKey)
        fun choose(name: String, v: JsonElement?) = settings.choose(me.userKey, mapOf(name to v))

        /** As `SettingsFile` and `SettingsSync.toKeep` do. */
        fun save() = SettingsBackup.write(SettingsBackup(at = 1, here = here().associate { it.name to it.get() },
            set = settings.syncedNames.associateWith { SyncedValue() } + chosen().mapValues { SyncedValue(it.value, 1) }))

        fun restore(text: String) {
            val b = SettingsBackup.read(text)!!
            settings.choose(me.userKey, b.changes(null).filterKeys(settings::syncs))
            here().forEach { it.put(b) }
        }
    }

    private class Prefs : SharedPreferences {
        private val all = mutableMapOf<String, Any?>()
        override fun getAll(): Map<String, *> = all.toMap()
        override fun contains(key: String) = key in all
        override fun getString(key: String, d: String?) = all[key] as String? ?: d
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, d: Set<String>?) = all[key] as Set<String>? ?: d
        override fun getInt(key: String, d: Int) = all[key] as Int? ?: d
        override fun getLong(key: String, d: Long) = all[key] as Long? ?: d
        override fun getFloat(key: String, d: Float) = all[key] as Float? ?: d
        override fun getBoolean(key: String, d: Boolean) = all[key] as Boolean? ?: d
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit() = object : SharedPreferences.Editor {
            private val todo = mutableListOf<() -> Unit>()
            private fun put(key: String, v: Any?) = apply { todo += { if (v == null) all -= key else all[key] = v } }
            override fun putString(key: String, v: String?) = put(key, v)
            override fun putStringSet(key: String, v: Set<String>?) = put(key, v?.toSet())
            override fun putInt(key: String, v: Int) = put(key, v)
            override fun putLong(key: String, v: Long) = put(key, v)
            override fun putFloat(key: String, v: Float) = put(key, v)
            override fun putBoolean(key: String, v: Boolean) = put(key, v)
            override fun remove(key: String) = put(key, null)
            override fun clear() = apply { todo += { all.clear() } }
            override fun commit(): Boolean { todo.forEach { it() }; todo.clear(); return true }
            override fun apply() { commit() }
        }
    }
}
