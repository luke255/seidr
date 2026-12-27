package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.connect.ConnectKeys
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.share.ShareRules
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Whose each device is, as the server vouches for it (pure, tested). Every device puts its long-term key's
 * fingerprint in the public list of everyone signed in on it ([SyncedList.PROFILE]), under its Connect id, and only
 * they can write there. So a device that shows it holds the key (`ConnectChannel`) is one of theirs, however it was
 * reached: nothing here rests on the Wi-Fi, or on what anything says of itself.
 *
 * An entry is written again each month, and counts for three: a device that's lost, or has an old password, can't
 * renew its own. Signing out takes it back.
 */
object DeviceKeys {
    private const val PREFIX = "device:"
    private const val DAY_MS = 24 * 60 * 60_000L
    const val RENEW_MS = 30 * DAY_MS
    const val COUNTS_MS = 90 * DAY_MS

    fun isOne(name: String) = name.startsWith(PREFIX)

    /** [set] with the device [id] in it by [fingerprint]; as it was, unless that's new or due again. */
    fun put(set: Map<String, SyncedValue>, id: String, fingerprint: String, now: Long): Map<String, SyncedValue> {
        val was = set[PREFIX + id]
        if (was?.value == JsonPrimitive(fingerprint) && now - was.at < RENEW_MS) return set
        return set + (PREFIX + id to SyncedValue(JsonPrimitive(fingerprint), maxOf(now, (was?.at ?: 0) + 1)))
    }

    /** [set] with the device [id] taken back, for the others to hear of; null if it isn't there. */
    fun takeBack(set: Map<String, SyncedValue>, id: String, now: Long): Map<String, SyncedValue>? {
        val was = set[PREFIX + id]?.takeIf { it.value != JsonNull } ?: return null
        return set + (PREFIX + id to SyncedValue(JsonNull, maxOf(now, was.at + 1)))
    }

    /** The fingerprints [set] has that still count, by device. */
    fun read(set: Map<String, SyncedValue>, now: Long): Map<String, String> = set.mapNotNull { (name, v) ->
        val fingerprint = (v.value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (!isOne(name) || fingerprint == null || now - v.at >= COUNTS_MS) null else name.removePrefix(PREFIX) to fingerprint
    }.toMap()

    /** Everyone whose list has [key], going by the server's [lists]: the accounts signed in on that device. */
    fun owners(lists: List<Playlist>, key: ByteArray, now: Long): Set<String> {
        val fingerprint = ConnectKeys.fingerprint(key)
        return lists.filter { SyncedList.of(it.name) == SyncedList.PROFILE && fingerprint in read(SyncedRules.read(SyncedList.PROFILE, it.comment), now).values }
            .mapNotNullTo(LinkedHashSet()) { it.owner }
    }

    /** Whether [key] is one of [user]'s devices', going by the server's [lists]: the one called [device], if it's said which. */
    fun isTheirs(lists: List<Playlist>, user: String, device: String?, key: ByteArray, now: Long): Boolean {
        val fingerprint = ConnectKeys.fingerprint(key)
        return lists.filter { SyncedList.of(it.name) == SyncedList.PROFILE && ShareRules.same(it.owner, user) }
            .any { l -> read(SyncedRules.read(SyncedList.PROFILE, l.comment), now).any { (id, f) -> f == fingerprint && (device == null || device == id) } }
    }
}
