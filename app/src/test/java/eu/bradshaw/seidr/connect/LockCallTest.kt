package eu.bradshaw.seidr.connect

import eu.bradshaw.seidr.connect.LockCall.Outcome
import eu.bradshaw.seidr.data.DeviceKeys
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.data.SyncedComment
import eu.bradshaw.seidr.data.SyncedDoc
import eu.bradshaw.seidr.data.SyncedRules
import eu.bradshaw.seidr.data.api.Playlist
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPair
import kotlin.concurrent.thread

class LockCallTest {
    private val now = 1_800_000_000_000L
    private val day = 24 * 60 * 60_000L
    private val tv = ConnectKeys.newKeyPair()
    private val phone = ConnectKeys.newKeyPair()
    private val tablet = ConnectKeys.newKeyPair()
    private val mallory = ConnectKeys.newKeyPair()

    private fun list(owner: String, vararg devices: KeyPair, at: Long = now) = Playlist(
        id = "p-$owner", name = "Seidr: Profile", owner = owner, public = true,
        comment = SyncedRules.encode(SyncedComment(SyncedDoc(set = devices.foldIndexed(emptyMap()) { i, set, k ->
            DeviceKeys.put(set, if (k === tv) "tv" else "$owner$i", ConnectKeys.fingerprint(k.public.encoded), at)
        }))),
    )
    private val lists = listOf(list("Luke", tv, phone), list("holly", tv, tablet), list("mallory", mallory))
    private val holly = Profile(url = "http://nd", username = "holly", password = "pw", kidOf = "luke")
    private val luke = Profile(url = "http://nd", username = "luke", password = "pw")

    private inner class Call(
        val forgotten: Forgotten? = Forgotten(holly), val at: Long = now, val stillOpen: Boolean = true,
        val hostKey: KeyPair = tv, val id: String = "tv", val lists: suspend () -> List<Playlist> = { this@LockCallTest.lists },
    ) {
        var off = false
        var asked: String? = null
        var where: String? = null

        /** What the caller's told, and [off] once it's over. */
        fun <T> run(call: suspend (ConnectChannel) -> T, with: KeyPair): Result<T> = ServerSocket(0).use { server ->
            val t = thread {
                runCatching {
                    server.accept().use { s ->
                        s.soTimeout = 3_000
                        val ch = ConnectChannel.accept(s, null, meets = forgotten != null) { hostKey }
                        runBlocking { LockCall.answer(ch, forgotten!!, id, "Living room TV", lists, { at }, "not yours", "too late") { stillOpen.also { off = it } } }
                    }
                }
            }
            runCatching { Socket("127.0.0.1", server.localPort).use { s -> s.soTimeout = 3_000; runBlocking { call(ConnectChannel.meet(s, with)) } } }
                .also { t.join(5_000) }
        }

        fun ask(me: String, with: KeyPair, yes: Boolean = true, picked: String = "tv") =
            run({ LockCall.ask(it, picked, me, this@LockCallTest.lists, { at }) { who, device -> asked = who; where = device; yes } }, with)
    }

    @Test fun `the grown-up's phone takes it off`() {
        val c = Call()
        assertEquals(Outcome.Off("holly", "Living room TV"), c.ask("luke", phone).getOrThrow())
        assertEquals("holly", c.asked)
        assertTrue(c.off)
        assertEquals(Outcome.Off("holly", "Living room TV"), Call().ask("Holly", tablet).getOrThrow())
        assertEquals(Outcome.Off("luke", "Living room TV"), Call(Forgotten(luke)).ask("luke", phone).getOrThrow())
    }

    @Test fun `not without a yes`() {
        val c = Call()
        assertEquals(Outcome.Cancelled, c.ask("luke", phone, yes = false).getOrThrow())
        assertFalse(c.off)
    }

    @Test fun `another's name doesn't make it theirs`() {
        for ((me, key) in listOf("luke" to mallory, "holly" to mallory, "mallory" to mallory, "luke" to tablet, "luke" to ConnectKeys.newKeyPair())) {
            val c = Call()
            assertEquals(Outcome.Refused("not yours"), c.ask(me, key).getOrThrow())
            assertFalse(c.off)
            assertEquals(null, c.asked)
        }
        // A kid's own device, at a grown-up's lock.
        assertEquals(Outcome.Refused("not yours"), Call(Forgotten(luke)).ask("holly", tablet).getOrThrow())
    }

    @Test fun `asking to have it off without saying who gets nowhere`() {
        val c = Call()
        assertTrue(c.run({ it.send(ConnectMessage.Unlock); it.receive() }, mallory).isFailure)
        assertFalse(c.off)
        val refused = Call()
        refused.run({ it.send(ConnectMessage.Vouch("luke")); it.receive(); it.send(ConnectMessage.Unlock); it.receive() }, mallory)
        assertFalse(refused.off)
    }

    @Test fun `one not heard of for three months doesn't count`() {
        val c = Call(at = now + 90 * day)
        assertEquals(Outcome.Unknown, c.ask("luke", phone).getOrThrow())
        // Nor for the locked device, whatever the other makes of it.
        assertEquals(ConnectMessage.Ended("not yours"), c.run({ it.send(ConnectMessage.Vouch("luke")); it.receive() }, phone).getOrThrow())
        assertFalse(c.off)
    }

    @Test fun `a device that isn't what it says is told nothing`() {
        var heard: Result<ConnectMessage>? = null
        ServerSocket(0).use { server ->
            val t = thread { heard = runCatching { server.accept().use { s -> s.soTimeout = 3_000; ConnectChannel.accept(s, null, meets = true) { ConnectKeys.newKeyPair() }.receive() } } }
            val said = Socket("127.0.0.1", server.localPort).use { s -> runBlocking { LockCall.ask(ConnectChannel.meet(s, phone), "tv", "luke", lists, { now }) { _, _ -> true } } }
            t.join(5_000)
            assertEquals(Outcome.Unknown, said)
        }
        assertTrue(heard!!.isFailure)
        // Mallory's is on the server, and says it's Holly's TV.
        val c = Call(hostKey = mallory)
        assertEquals(Outcome.Unknown, c.ask("luke", phone).getOrThrow())
        assertEquals(null, c.asked)
    }

    /** In the middle: it can pass on what they say, or answer with a key of its own, and neither helps. */
    @Test fun `somebody in the middle can't take it off`() {
        val c = Call()
        assertTrue(c.run({ ch -> ch.send(ConnectMessage.Vouch("luke")); ch.receive() }, mallory).getOrThrow() is ConnectMessage.Ended)
        // Luke's public key is there for anyone to read, but not the other half.
        val forged = KeyPair(phone.public, mallory.private)
        assertTrue(c.run({ ch -> ch.send(ConnectMessage.Vouch("luke")); ch.receive() }, forged).exceptionOrNull() is IOException)
        assertFalse(c.off)
    }

    @Test fun `nobody can call while Forgot isn't open`() {
        val c = Call(forgotten = null)
        assertTrue(c.ask("luke", phone).exceptionOrNull() is IOException)
        // Closed while they were being asked.
        val late = Call(stillOpen = false)
        assertEquals(Outcome.Refused("too late"), late.ask("luke", phone).getOrThrow())
    }

    @Test fun `one caller at a time`() {
        val forgotten = Forgotten(holly)
        val c = Call(forgotten)
        assertTrue(forgotten.line.tryLock())
        assertTrue(c.ask("luke", phone).exceptionOrNull() is IOException)
        forgotten.line.unlock()
        assertEquals(Outcome.Off("holly", "Living room TV"), c.ask("luke", phone).getOrThrow())
        assertFalse(forgotten.line.isLocked)
    }

    @Test fun `somebody who may not doesn't keep out who may`() {
        val forgotten = Forgotten(holly)
        val stranger = Call(forgotten, lists = { kotlinx.coroutines.delay(1_500); this@LockCallTest.lists })
        val t = thread { stranger.run({ it.send(ConnectMessage.Vouch("luke")); it.receive() }, mallory) }
        Thread.sleep(500)
        // The server's still being asked about the stranger.
        assertEquals(Outcome.Off("holly", "Living room TV"), Call(forgotten).ask("luke", phone).getOrThrow())
        t.join(5_000)
        assertFalse(stranger.off)
    }

    /** Something near advertises "Luke's tablet", and passes every byte on to the TV. */
    @Test fun `passed on to another device, it says which that is or goes nowhere`() {
        val c = Call()
        assertEquals(Outcome.Unknown, c.ask("luke", phone, picked = "tablet").getOrThrow())
        assertEquals(null, c.asked)
        assertFalse(c.off)
        // By the TV's own id, only the name's false: it's the TV's that's asked about.
        val named = Call()
        named.ask("luke", phone, yes = false)
        assertEquals("Living room TV", named.where)
        // One that says it's another of theirs than its key's: the list knows better.
        assertEquals(Outcome.Unknown, Call(id = "Luke1").ask("luke", phone, picked = "Luke1").getOrThrow())
    }
}
