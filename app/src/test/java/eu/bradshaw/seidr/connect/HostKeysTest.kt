package eu.bradshaw.seidr.connect

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import kotlin.concurrent.thread

class HostKeysTest {
    private val kept = mutableMapOf<String, String>()
    private val keys = HostKeys(kept::get, kept::put)
    private val tv = ConnectKeys.newKeyPair().public.encoded
    private val impostor = ConnectKeys.newKeyPair().public.encoded

    @Test
    fun anIdAloneShowsNothing() {
        // Picked by hand it's trusted the first time, but nothing's sent to it unasked.
        assertFalse(keys.changed("tv", impostor))
        assertFalse(keys.isIt("tv", impostor))
    }

    @Test
    fun onceKnownOnlyItsKeyWillDo() {
        keys.remember("tv", tv)
        assertTrue(keys.isIt("tv", tv))
        assertFalse(keys.isIt("tv", impostor))
        assertTrue(keys.changed("tv", impostor))
        // Somebody compared a code.
        keys.remember("tv", impostor)
        assertTrue(keys.isIt("tv", impostor))
    }

    @Test
    fun oneInOnesOwnListNeedntHaveBeenMet() {
        val listed = mutableMapOf("tv" to ConnectKeys.fingerprint(tv))
        val keys = HostKeys(kept::get, kept::put, listed::get)
        assertTrue(keys.isIt("tv", tv))
        // Something else with its id isn't new, but wrong.
        assertTrue(keys.changed("tv", impostor))
        // Its key changed, and the list says so: nobody has to compare anything.
        val again = ConnectKeys.newKeyPair().public.encoded
        keys.remember("tv", tv)
        listed["tv"] = ConnectKeys.fingerprint(again)
        assertFalse(keys.changed("tv", again))
    }

    private fun hello(id: String, key: ByteArray?) = ConnectMessage.Hello(id, "TV", key = key?.let(Base64.getEncoder()::encodeToString))

    /** What the Play on list marks New (`Connect.isNew`). */
    @Test
    fun oneIsNewUntilMetOrListed() {
        val listed = mutableMapOf<String, String>()
        val keys = HostKeys(mutableMapOf<String, String>().let { m -> { id -> m[id] } }, { _, _ -> }, listed::get)
        assertFalse(keys.knows("tv"))
        listed["tv"] = ConnectKeys.fingerprint(tv)
        assertTrue(keys.knows("tv"))
        this.keys.remember("tv", tv)
        assertTrue(this.keys.knows("tv"))
    }

    @Test
    fun onesOwnDeviceSaysItsKey() {
        keys.remember("tv", impostor)
        assertTrue(keys.heard("tv", hello("tv", tv)))
        assertTrue(keys.isIt("tv", tv))
        // An advert is anyone's to write, so another's id can't be given this one's key.
        assertFalse(keys.heard("friends-tv", hello("tv", tv)))
        assertFalse(keys.knows("friends-tv"))
        // Nothing said, nothing learnt.
        assertTrue(keys.heard("tv", hello("tv", null)))
        assertTrue(keys.isIt("tv", tv))
    }

    /** Something between the two passes the first call on to the real one, and answers any other itself. */
    @Test
    fun whateverPassesTheLineOnIsntTakenForTheDevice() {
        val account = ConnectKeys.own(ConnectKeys.account("robin", "pw"), ByteArray(32))
        val real = ServerSocket(0)
        val relay = ServerSocket(0)
        fun own(s: Socket, host: Boolean) = ConnectChannel.open(s, account, isHost = host)
        thread(isDaemon = true) { own(real.accept(), true).let { it.receive(); it.send(hello("tv", tv)) } }
        thread(isDaemon = true) {
            val a = relay.accept()
            val b = Socket("127.0.0.1", real.localPort)
            thread(isDaemon = true) { runCatching { a.getInputStream().copyTo(b.getOutputStream()) } }
            thread(isDaemon = true) { runCatching { b.getInputStream().copyTo(a.getOutputStream()) } }
            while (true) ConnectChannel.accept(relay.accept(), null) { ConnectKeys.newKeyPair() }
        }
        val ch = own(Socket("127.0.0.1", relay.localPort), false)
        ch.send(ConnectMessage.Hello("fold", "Fold"))
        assertTrue(keys.heard("tv", ch.receive() as ConnectMessage.Hello))
        assertTrue(keys.isIt("tv", tv))
        // As the device it might be sent a login by.
        assertFalse(keys.isIt("tv", ConnectChannel.dialGuest(Socket("127.0.0.1", relay.localPort)).guest!!.hostKey))
        real.close(); relay.close()
    }
}
