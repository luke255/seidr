package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.SubsonicException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import retrofit2.HttpException
import java.security.SecureRandom
import java.util.Base64

/** What a person's devices know each other by, over and above the password: see [ConnectSecret]. */
sealed interface OwnSecret {
    /** The server hasn't been asked yet. Never treated as [None]: anything that keeps the server from being reached would then do for a weaker key. */
    data object Unknown : OwnSecret
    /** There's none to be had: the guest account writes nothing, and this server can't keep one. The password alone, then. */
    data object None : OwnSecret
    data class Kept(val secret: String) : OwnSecret { val bytes: ByteArray get() = Base64.getDecoder().decode(secret) }
}

/**
 * 32 random bytes in someone's private `Seidr: Settings`, made by whichever of their devices finds none
 * (pure, tested; `SettingsSync` keeps it). With the password it makes Connect's keys (`ConnectKeys.own`), so what
 * those show the Wi-Fi is no use for guessing the password. An admin can read it, but it's worth nothing without the password.
 */
object ConnectSecret {
    const val NAME = "connect"

    fun read(set: Map<String, SyncedValue>): String? =
        (set[NAME]?.value as? JsonPrimitive)?.contentOrNull?.takeIf { s -> runCatching { Base64.getDecoder().decode(s).size }.getOrNull() == BYTES }

    /** [set] with a new one. If two devices each make one, the newer is everybody's, as with any setting. */
    fun make(set: Map<String, SyncedValue>, now: Long): Map<String, SyncedValue> =
        set + (NAME to SyncedValue(JsonPrimitive(Base64.getEncoder().encodeToString(ByteArray(BYTES).also(SecureRandom()::nextBytes))), maxOf(now, (set[NAME]?.at ?: 0) + 1)))

    /** [cant]: the server has said it can't keep one. That never undoes one there has been. */
    fun of(guest: Boolean, known: Map<String, SyncedValue>, cant: Boolean): OwnSecret =
        if (guest) OwnSecret.None else read(known)?.let(OwnSecret::Kept) ?: if (cant) OwnSecret.None else OwnSecret.Unknown

    /**
     * [e] is the server's own answer that it can't keep one, not a line that failed or a login it won't have. A code that
     * only says something went wrong ([vague]) may be a busy moment, and counts if it was the same some time [before].
     */
    fun refused(e: Exception, before: Long?, now: Long): Boolean = when (e) {
        is SubsonicException -> if (vague(e)) before != null && now - before >= AGAIN_MS else e.code !in 40..44
        is HttpException -> e.code() in setOf(404, 405, 410, 501)
        else -> false
    }

    /** Subsonic's code 0, "a generic error": Navidrome's for any fault of its own. */
    fun vague(e: Exception): Boolean = e is SubsonicException && e.code == 0

    /** Long enough for whatever kept the server busy to be over. */
    const val AGAIN_MS = 10 * 60_000L
    private const val BYTES = 32
}
