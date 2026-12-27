package eu.bradshaw.seidr.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** One setting: its value ([JsonNull]: taken back, so it's the default again) and when it was chosen. */
@Serializable
data class SyncedValue(@SerialName("v") val value: JsonElement = JsonNull, @SerialName("t") val at: Long = 0)

/** One version of someone's settings, by name. */
@Serializable
data class SyncedDoc(val v: Int = SyncedRules.VERSION, val at: Long = 0, val set: Map<String, SyncedValue> = emptyMap())

/** A list's comment, read: the settings [now], and the versions [before] it, newest first. */
data class SyncedComment(val now: SyncedDoc, val before: List<SyncedDoc> = emptyList())

/** The two lists each user's settings are kept in. Both are empty and hidden; what matters is the comment. */
enum class SyncedList(val title: String, val public: Boolean) {
    /** What other people may see: the profile picture (it's this playlist's own), colour, and which devices are theirs ([DeviceKeys]). */
    PROFILE("Seidr: Profile", public = true),
    /** Everything else. */
    SETTINGS("Seidr: Settings", public = false);

    companion object {
        fun of(name: String): SyncedList? = entries.find { it.title == name.trim() }
        fun isOne(name: String) = of(name) != null
    }
}

/**
 * The rules for settings that follow a user between devices (pure, tested).
 *
 * Subsonic has no room for app data, so they're JSON in a playlist's comment.
 * Each setting carries the time it was chosen and the newest wins, one by one, so
 * two devices changing different things both get their way. A name this version
 * doesn't know is kept as it is: a newer one put it there.
 *
 * The comment is a line for each version, the current one first and up to
 * [KEEP] earlier ones after it, each readable by itself: if one is damaged the
 * next is used. Every device keeps its own copy too, and puts back what's missing.
 */
object SyncedRules {
    const val VERSION = 1
    const val KEEP = 2
    /** Changes closer together than this count as one, so trying out colours doesn't use up the earlier versions. */
    const val APART_MS = 60 * 60_000L
    /** When something was chosen before settings were synced: older than any real choice. */
    const val INHERITED = 1L

    /** In [SyncedList.PROFILE]: whether the playlist has a picture. Not there: made before there were settings, only ever for one. */
    const val PICTURE = "picture"
    const val THEME = "theme"
    /** When each playlist was last played: an object, put together play by play rather than the newer one winning. */
    const val PLAYED = "played"
    /** As many as Home's shelf, and "Recently updated" beyond it, can make use of. */
    private const val PLAYS = 40

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun parse(comment: String?): SyncedComment? {
        val docs = comment.orEmpty().lines().filter { it.isNotBlank() }
            .mapNotNull { runCatching { json.decodeFromString(SyncedDoc.serializer(), it) }.getOrNull() }
        return docs.firstOrNull()?.let { SyncedComment(it, docs.drop(1)) }
    }

    /** A version this app is too old to write over. */
    fun tooNew(c: SyncedComment?): Boolean = c != null && (listOf(c.now) + c.before).any { it.v > VERSION }

    fun encode(c: SyncedComment): String =
        (listOf(c.now) + c.before.take(KEEP)).joinToString("\n") { json.encodeToString(SyncedDoc.serializer(), it) }

    /** What to write for [next], keeping what was there. */
    fun next(was: SyncedComment?, next: Map<String, SyncedValue>, now: Long): SyncedComment {
        if (was == null) return SyncedComment(SyncedDoc(at = now, set = next))
        val recent = was.before.firstOrNull()?.let { now - it.at in 0 until APART_MS } == true
        // What's been played isn't a choice anyone would want back, nor is a device or Connect's secret.
        fun Map<String, SyncedValue>.choices() = filterKeys { it != PLAYED && it != ConnectSecret.NAME && !DeviceKeys.isOne(it) }
        val chosen = was.now.set.choices()
        // The time a kept version carries is when it was put aside.
        val before = if (recent || chosen.isEmpty() || chosen == next.choices()) was.before else listOf(was.now.copy(at = now, set = chosen)) + was.before
        return SyncedComment(SyncedDoc(at = now, set = next), before.take(KEEP))
    }

    /** Both together, the newer of each; [first]'s when they're from the same moment. */
    fun merge(first: Map<String, SyncedValue>, second: Map<String, SyncedValue>): Map<String, SyncedValue> =
        first + second.filter { (k, v) -> first[k]?.let { v.at > it.at } ?: true } + listOfNotNull(first[PLAYED], second[PLAYED]).let { both ->
            if (both.size < 2) emptyMap()
            else mapOf(PLAYED to SyncedValue(plays(both.flatMap { plays(it.value).entries }.groupBy({ it.key }, { it.value }).mapValues { (_, at) -> at.max() }), both.maxOf { it.at }))
        }

    /** [PLAYED]'s value: the latest of [plays], playlist to when. */
    fun plays(plays: Map<String, Long>): JsonElement =
        JsonObject(plays.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).take(PLAYS).associate { (id, at) -> id to JsonPrimitive(at) })

    fun plays(value: JsonElement): Map<String, Long> =
        (value as? JsonObject).orEmpty().mapNotNull { (id, at) -> (at as? JsonPrimitive)?.longOrNull?.let { id to it } }.toMap()

    /**
     * [known] brought up to date with what this device has now ([local]: only what's been
     * chosen). Whatever differs was changed here, at [now]. [ours] says which names this
     * device speaks for; the rest are left alone. [firstTime]: nothing's been synced
     * here before, so [local]'s are old choices that give way to the server's.
     */
    fun note(
        known: Map<String, SyncedValue>, local: Map<String, JsonElement>, ours: (String) -> Boolean, now: Long, firstTime: Boolean = false,
    ): Map<String, SyncedValue> {
        val out = known.toMutableMap()
        for (k in known.keys + local.keys) {
            if (!ours(k)) continue
            val have = local[k] ?: JsonNull
            val was = known[k]
            if ((was?.value ?: JsonNull) == have) continue
            // Past what it replaces, even if this device's clock is behind.
            out[k] = SyncedValue(have, if (firstTime) INHERITED else maxOf(now, (was?.at ?: 0) + 1))
        }
        return out
    }

    /** What this device must change to match [target]: name to new value, null for back to the default. */
    fun changes(local: Map<String, JsonElement>, target: Map<String, SyncedValue>, ours: (String) -> Boolean): Map<String, JsonElement?> =
        target.filter { (k, v) -> ours(k) && (local[k] ?: JsonNull) != v.value }.mapValues { (_, v) -> v.value.takeIf { it != JsonNull } }

    /** [list]'s settings from its [comment]. A profile list from before there were settings was made for its picture. */
    fun read(list: SyncedList, comment: String?): Map<String, SyncedValue> = parse(comment)?.now?.set
        ?: if (list == SyncedList.PROFILE) mapOf(PICTURE to SyncedValue(JsonPrimitive(true), INHERITED)) else emptyMap()

    fun hasPicture(comment: String?): Boolean =
        (read(SyncedList.PROFILE, comment)[PICTURE]?.value as? JsonPrimitive)?.booleanOrNull == true
}
