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
 *   locked → other   Locked(whose lock, on which device), or Ended
 *   other → locked   Unlock, once its user has said yes
 *   locked → other   SignedIn
 *
 * Neither takes the other's word for whose it is: the server's lists say ([LockReset]), and by which id they know the key.
 * The question names the device as it names itself on the line: anything near can advertise another name, and pass the call on. No password goes over, and
 * there's nothing to guess, so nothing here counts as a wrong try.
 */
internal object LockCall {
    /**
     * The locked device's side, [id] and [name] being its own. [lists]: the server's. [answered]: it's the other one's user who's keeping it now.
     * [takeOff] does it, or says it's too late.
     */
    suspend fun answer(
        ch: ConnectChannel, forgotten: Forgotten, id: String, name: String, lists: suspend () -> List<Playlist>, now: () -> Long,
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
            ch.send(ConnectMessage.Locked(forgotten.profile.name, id, name))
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
        data class Off(val account: String, val device: String) : Outcome
        /** The server doesn't say whose the other device is, or not that it's who it says. */
        data object Unknown : Outcome
        data object Cancelled : Outcome
        data class Refused(val why: String) : Outcome
    }

    /** The other device's side, in use as [me], who's asked ([confirm]) before anything's taken off. [picked]: the id of the one they chose. */
    suspend fun ask(ch: ConnectChannel, picked: String, me: String, lists: List<Playlist>, now: () -> Long, confirm: suspend (account: String, device: String) -> Boolean): Outcome {
        val key = ch.met?.key ?: throw IOException("not that handshake")
        if (!LockReset.isKnown(lists, key, now())) return Outcome.Unknown
        ch.send(ConnectMessage.Vouch(me))
        val there = when (val m = ch.receive()) {
            is ConnectMessage.Locked -> m
            is ConnectMessage.Ended -> return Outcome.Refused(m.reason)
            else -> throw IOException("Expected locked")
        }
        if (there.id != picked || !LockReset.isWhere(lists, there.account, me, there.id, key, now())) return Outcome.Unknown
        if (!confirm(there.account, there.name)) return Outcome.Cancelled
        ch.send(ConnectMessage.Unlock)
        val said = ch.receive() as? ConnectMessage.SignedIn ?: throw IOException("Expected an answer")
        return said.error?.let { Outcome.Refused(it) } ?: Outcome.Off(there.account, there.name)
    }
}
