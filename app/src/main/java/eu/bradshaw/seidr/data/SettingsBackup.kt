package eu.bradshaw.seidr.data

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * A file of somebody's settings (Settings → Back up settings). [set] is what follows
 * them between devices, written as in their lists on the server ([SyncedDoc]); [here] is
 * this device's own, by plain names. Seiðr for Linux reads and writes the same file, so
 * a name means the same in both, and one that isn't known is passed over.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SettingsBackup(
    @EncodeDefault val seidr: String = KIND,
    @EncodeDefault val v: Int = VERSION,
    val at: Long = 0,
    val set: Map<String, SyncedValue> = emptyMap(),
    val here: Map<String, JsonElement> = emptyMap(),
) {
    /** What to change, as another device's news would be: null is back to the default. [playlists]: those there are, if that's known. */
    fun changes(playlists: Set<String>?): Map<String, JsonElement?> = kept(set).filterKeys { playlists == null || about(it)?.let(playlists::contains) != false }
        .mapValues { (name, s) ->
            if (name == SyncedRules.PLAYED) SyncedRules.plays(SyncedRules.plays(s.value).filterKeys { playlists == null || it in playlists })
            else s.value.takeIf { it != JsonNull }
        }

    fun on(name: String): Boolean? = (here[name] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    /** It says there was no choice, which isn't the same as not saying. */
    fun unset(name: String): Boolean = here[name] == JsonNull
    fun texts(name: String): Set<String>? = (here[name] as? JsonArray)?.mapNotNull { p -> (p as? JsonPrimitive)?.takeIf { it.isString }?.content }?.toSet()

    companion object {
        private const val KIND = "settings"
        const val VERSION = 1
        /** More than anybody's could be. */
        const val MAX_FILE = 4 * 1024 * 1024
        private val json = Json { ignoreUnknownKeys = true }

        /** Never what devices know each other by, nor whether there's a picture: that's in the playlist, not here. */
        fun kept(set: Map<String, SyncedValue>) = set.filterKeys { it != ConnectSecret.NAME && it != SyncedRules.PICTURE && !DeviceKeys.isOne(it) }

        fun write(b: SettingsBackup): String = json.encodeToString(serializer(), b.copy(set = kept(b.set)))

        /** Null if [text] isn't one, or is a newer version's. */
        fun read(text: String): SettingsBackup? = runCatching { json.decodeFromString(serializer(), text.removePrefix("\uFEFF")) }.getOrNull()
            // A list's comment, say, has no such name, and would get the default.
            ?.takeIf { it.seidr == KIND && it.v in 1..VERSION && "\"seidr\"" in text }

        /** The playlist a setting is about, by its id. */
        private fun about(name: String): String? =
            listOf("sort.", FeaturedRules.SEASON, FeaturedRules.FEATURE).firstOrNull(name::startsWith)?.let(name::removePrefix)
    }
}
