package eu.bradshaw.seidr.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import eu.bradshaw.seidr.connect.old.ConnectChannel as OldChannel
import eu.bradshaw.seidr.connect.old.ConnectKeys as OldKeys
import eu.bradshaw.seidr.connect.old.ConnectMessage as OldMessage
import eu.bradshaw.seidr.connect.old.SignedInOrOutException as OldSignedInOrOut

/** The last release (`old/`) with this version, each way round: what goes on working, and what's meant not to. */
class OldAndNewTest {
    private val account = ConnectKeys.account("robin", "pw")
    private val own = ConnectKeys.own(account, ByteArray(32) { 7 })
    private val tv = ConnectKeys.newKeyPair()
    private val phone = ConnectKeys.newKeyPair()

    private fun <H, C> pair(host: (Socket) -> H, controller: (Socket) -> C): Pair<Result<H>, Result<C>> = ServerSocket(0).use { server ->
        var h: Result<H>? = null
        val t = thread { server.accept().use { s -> s.soTimeout = 3_000; h = runCatching { host(s) } } }
        val c = Socket("127.0.0.1", server.localPort).use { s -> s.soTimeout = 3_000; runCatching { controller(s) }.also { t.join(5_000) } }
        h!! to c
    }

    @Test
    fun anOldOwnDeviceIsKnownForOneAndNotCalled() {
        // What it advertises is recognised, so it can be said to need updating; what this one does isn't, there.
        assertEquals(OldKeys.tag(OldKeys.account("robin", "pw")), ConnectKeys.oldTag(account))
        assertNotEquals(OldKeys.tag(OldKeys.account("robin", "pw")), own.tag)
    }

    @Test
    fun anOldOwnDevicesCallIsntTaken() {
        val (host, controller) = pair({ ConnectChannel.accept(it, own, guests = true) { tv } }, { OldChannel.open(it, account, isHost = false) })
        assertTrue(host.exceptionOrNull() is SignedInOrOutException)
        // Which it understands: "has signed in or out", rather than nothing at all.
        assertTrue(controller.exceptionOrNull() is OldSignedInOrOut)
    }

    @Test
    fun anOldDevicePlaysOnThisOneAsAGuest() {
        val (host, controller) = pair({ s ->
            val ch = ConnectChannel.accept(s, own, guests = true) { tv }
            val hello = ch.receive() as ConnectMessage.Hello
            ch.send(ConnectMessage.Hello("tv", "TV"))
            Triple(hello.name, (ch.receive() as ConnectMessage.Guest).session, ch.guest!!.code)
        }, { s ->
            val ch = OldChannel.dialGuest(s)
            ch.send(OldMessage.Hello("fold", "Fold"))
            ch.receive()
            ch.send(OldMessage.Guest("https://m.example", "robin", "pw", "visit"))
            ch.guest!!.code
        })
        assertEquals(Triple("Fold", "visit", controller.getOrThrow()), host.getOrThrow())
    }

    @Test
    fun thisOnePlaysOnAnOldDeviceAsAGuest() {
        val (host, controller) = pair({ s ->
            val ch = OldChannel.accept(s, account, guests = true) { tv }
            val hello = ch.receive() as OldMessage.Hello
            ch.send(OldMessage.Hello("tv", "TV"))
            hello.name to (ch.receive() as OldMessage.Guest).session
        }, { s ->
            val ch = ConnectChannel.dialGuest(s)
            ch.send(ConnectMessage.Hello("fold", "Fold"))
            ch.receive().also { ch.send(ConnectMessage.Guest("https://m.example", "robin", "pw", "visit")) }
        })
        assertEquals("Fold" to "visit", host.getOrThrow())
        assertEquals("TV", (controller.getOrThrow() as ConnectMessage.Hello).name)
    }

    /** An old sender takes a refusal for a device it couldn't reach, as it did when these only hung up. */
    @Test
    fun anOldSenderIsRefusedWithoutHarm() {
        val (host, controller) = pair({ ConnectChannel.accept(it, own, guests = false) { tv } }, { s ->
            val ch = OldChannel.dialGuest(s)
            ch.send(OldMessage.Hello("fold", "Fold"))
            ch.receive()
        })
        assertTrue(host.exceptionOrNull() is SignedInOrOutException)
        assertTrue(controller.getOrThrow() is OldMessage.Ended)
    }

    @Test
    fun aSharedQueuesLineWorksEitherWay() {
        val note = eu.bradshaw.seidr.share.ShareNote(ask = eu.bradshaw.seidr.share.Ask("visit", "tab", "robin", "fold"))
        val (a, _) = pair({ s -> ConnectChannel.accept(s, own, sharer = { phone.public.encoded }) { tv }.receive() },
            { s -> OldChannel.dialShare(s, "visit", phone, tv.public.encoded).send(OldMessage.Shared(note)) })
        assertEquals(note, (a.getOrThrow() as ConnectMessage.Shared).note)
        val (b, _) = pair({ s -> OldChannel.accept(s, account, sharer = { phone.public.encoded }) { tv }.receive() },
            { s -> ConnectChannel.dialShare(s, "visit", phone, tv.public.encoded).send(ConnectMessage.Shared(note)) })
        assertEquals(note, (b.getOrThrow() as OldMessage.Shared).note)
    }
}
