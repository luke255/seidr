package eu.bradshaw.seidr.connect

import eu.bradshaw.seidr.data.LockReset
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.data.api.Playlist
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import java.io.IOException

/** "Forgot your code?" is open for [profile]: until it's closed, another device may take the lock off. */
class Forgotten(val profile: Profile) {
    /** One caller at a time, of those who may. */
    internal val line = Mutex()
    private val taken = CompletableDeferred<Unit>()
    internal fun takenOff() { taken.complete(Unit) }
    /** Returns once somebody has. */
    suspend fun awaitTakenOff() = taken.await()
}

/**
 * Taking a forgotten code's lock off from another device: what the two say, once each has shown the other its
 * long-term key ([ConnectChannel.meet]).
 *
 *   other → locked   Vouch(who's using it)
 *   locked → other   Locked(whose lock), or Ended
 *   other → locked   Unlock, once its user has said yes
 *   locked → other   SignedIn
 *
 * Neither takes the other's word for whose it is: the server's lists say ([LockReset]). No password goes over, and
 * there's nothing to guess, so nothing here counts as a wrong try.
 */
internal object LockCall {
    /**
     * The locked device's side. [lists]: the server's. [answered]: it's the other one's user who's keeping it now.
     * [takeOff] does it, or says it's too late.
     */
    suspend fun answer(
        ch: ConnectChannel, forgotten: Forgotten, lists: suspend () -> List<Playlist>, now: () -> Long,
        notTheirs: String, tooLate: String, answered: () -> Unit = {}, takeOff: suspend () -> Boolean,
    ): Boolean {
        val key = ch.met?.key ?: throw IOException("not that handshake")
        val who = ch.receive() as? ConnectMessage.Vouch ?: throw IOException("Expected vouch")
        if (!LockReset.mayOpen(forgotten.profile, who.user, key, lists(), now())) {
            ch.send(ConnectMessage.Ended(notTheirs))
            return false
        }
        // Not before it's known they may: whoever may not would keep the others waiting.
        if (!forgotten.line.tryLock()) throw IOException("somebody else is on it")
        try {
            ch.send(ConnectMessage.Locked(forgotten.profile.name))
            answered()
            if (ch.receive() != ConnectMessage.Unlock) throw IOException("Expected unlock")
            val off = takeOff()
            ch.send(ConnectMessage.SignedIn(if (off) null else tooLate))
            return off
        } finally {
            forgotten.line.unlock()
        }
    }

    sealed interface Outcome {
        data class Off(val account: String) : Outcome
        /** The server doesn't say whose the other device is, or not that it's who it says. */
        data object Unknown : Outcome
        data object Cancelled : Outcome
        data class Refused(val why: String) : Outcome
    }

    /** The other device's side, in use as [me], who's asked ([confirm]) before anything's taken off. */
    suspend fun ask(ch: ConnectChannel, me: String, lists: List<Playlist>, now: () -> Long, confirm: suspend (account: String) -> Boolean): Outcome {
        val key = ch.met?.key ?: throw IOException("not that handshake")
        if (!LockReset.isKnown(lists, key, now())) return Outcome.Unknown
        ch.send(ConnectMessage.Vouch(me))
        val account = when (val m = ch.receive()) {
            is ConnectMessage.Locked -> m.account
            is ConnectMessage.Ended -> return Outcome.Refused(m.reason)
            else -> throw IOException("Expected locked")
        }
        if (!LockReset.isWhere(lists, account, me, key, now())) return Outcome.Unknown
        if (!confirm(account)) return Outcome.Cancelled
        ch.send(ConnectMessage.Unlock)
        val said = ch.receive() as? ConnectMessage.SignedIn ?: throw IOException("Expected an answer")
        return said.error?.let { Outcome.Refused(it) } ?: Outcome.Off(account)
    }
}
