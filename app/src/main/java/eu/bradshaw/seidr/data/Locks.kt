package eu.bradshaw.seidr.data

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** How an account is unlocked: digits, or on a TV a run of the remote's own buttons. */
enum class LockKind { PIN, BUTTONS }

/**
 * An account's lock on this device. The code itself isn't kept, though four
 * digits can be guessed by anyone who gets at the file: it's a lock against
 * the rest of the household, and [Secrets] keeps the file from everyone else.
 */
@Serializable
data class Lock(val kind: LockKind, val salt: String, val hash: String, val length: Int)

/** The lock's rules, without Android: `LocksTest`. */
object LockRules {
    const val PIN_LENGTH = 4
    /** Wrong tries before a wait, which doubles each time it's earned again. */
    const val TRIES = 5
    const val WAIT_MS = 30_000L
    private const val WAIT_MAX_MS = 15 * 60_000L
    private const val ROUNDS = 10_000

    /**
     * A remote's buttons, as a code writes them: the arrows, numbers, colours
     * (`rgyb`), channel up and down, and playback (play/pause, stop, rewind,
     * fast forward, previous, next). As many as they like. OK and Back aren't among
     * them: Back ends choosing a code, and OK is for a forgotten one.
     */
    const val BUTTONS = "UDLR0123456789rgyb+-pswfvn"

    fun valid(kind: LockKind, code: String) = when (kind) {
        LockKind.PIN -> code.length == PIN_LENGTH && code.all { it in '0'..'9' }
        LockKind.BUTTONS -> code.isNotEmpty() && code.all { it in BUTTONS }
    }

    fun hash(code: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(code.toCharArray(), salt, ROUNDS, 256)).encoded

    /** How long to wait after [wrong] wrong tries in a row; 0 for not yet. */
    fun waitAfter(wrong: Int): Long =
        if (wrong == 0 || wrong % TRIES != 0) 0 else (WAIT_MS shl (wrong / TRIES - 1).coerceAtMost(5)).coerceAtMost(WAIT_MAX_MS)
}

/** Which accounts are locked on this device, by `Profile` id. Each device has its own. */
class Locks(context: Context, private val now: () -> Long = System::currentTimeMillis) {
    private val device = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    private val secrets = Secrets(context)
    private val json = Json { ignoreUnknownKeys = true }

    private val _all = MutableStateFlow(
        secrets.read("locks")?.let { runCatching { json.decodeFromString<Map<String, Lock>>(it) }.getOrNull() }.orEmpty()
    )
    val all: StateFlow<Map<String, Lock>> = _all.asStateFlow()

    fun of(id: String): Lock? = _all.value[id]

    fun set(id: String, kind: LockKind, code: String) {
        require(LockRules.valid(kind, code))
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        save(_all.value + (id to Lock(kind, b64(salt), b64(LockRules.hash(code, salt)), code.length)))
        forgive(id)
    }

    fun remove(id: String) { save(_all.value - id); forgive(id) }

    private fun save(all: Map<String, Lock>) {
        secrets.write("locks", if (all.isEmpty()) null else json.encodeToString(all))
        _all.value = all
    }

    /** When [id] may be tried again (epoch ms), while it has to wait; else null. */
    fun waitUntil(id: String): Long? {
        val at = device.getLong("lock_until:$id", 0)
        // A clock put back mustn't make the wait longer than it ever was.
        return at.takeIf { it > now() && it - now() <= 15 * 60_000L }
    }

    /** Whether [code] opens [id]. Slow-ish (it hashes): not on the main thread. */
    fun open(id: String, code: String): Boolean {
        val lock = of(id) ?: return true
        if (waitUntil(id) != null) return false
        val ok = MessageDigest.isEqual(LockRules.hash(code, Base64.decode(lock.salt, Base64.NO_WRAP)), Base64.decode(lock.hash, Base64.NO_WRAP))
        if (ok) forgive(id) else wrong(id)
        return ok
    }

    /** A wrong code (or password, when it's forgotten). */
    fun wrong(id: String) {
        val n = device.getInt("lock_wrong:$id", 0) + 1
        val wait = LockRules.waitAfter(n)
        device.edit().putInt("lock_wrong:$id", n).apply { if (wait > 0) putLong("lock_until:$id", now() + wait) }.apply()
    }

    /** The right one, after all. */
    fun forgive(id: String) { device.edit().remove("lock_wrong:$id").remove("lock_until:$id").apply() }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
}
