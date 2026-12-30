package eu.bradshaw.seidr.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class CallBackTest {
    /** A port nothing listens at, as a firewall that says no would have it. */
    private fun wall() = ServerSocket(0).use { it.localPort }
    private val here = listOf("127.0.0.1")

    @Test fun `one that answers isn't asked to call back`() {
        ServerSocket(0).use { there ->
            val s = CallBack.connect(here, there.localPort, callsBack = true) { _, _ -> error("asked") }
            assertNotNull(s)
            s!!.close()
        }
    }

    @Test fun `one that can't be called calls back, and a stranger's call isn't taken for it`() {
        var closed = false
        val s = CallBack.connect(here, wall(), callsBack = true) { request, port ->
            thread {
                Socket("127.0.0.1", port).use { it.getOutputStream().write(ByteArray(64) { 'x'.code.toByte() }) }
                Socket("127.0.0.1", port).getOutputStream().write(CallBack.preface(request) + "hello".toByteArray())
            }
            Closeable { closed = true }
        }!!
        // What follows is the handshake's, untouched.
        val said = ByteArray(5)
        java.io.DataInputStream(s.getInputStream()).readFully(said)
        assertEquals("hello", said.decodeToString())
        assertEquals(0, s.soTimeout)
        assertTrue("it's not advertised any more", closed)
        s.close()
    }

    @Test fun `one from before it is never asked`() =
        assertNull(CallBack.connect(here, wall(), callsBack = false) { _, _ -> error("asked") })

    @Test fun `nor waited for, where nothing can be asked`() {
        val from = System.nanoTime()
        assertNull(CallBack.connect(here, wall(), callsBack = true) { _, _ -> null })
        assertTrue((System.nanoTime() - from) / 1_000_000 < CallBack.BACK_MS / 2)
    }

    @Test fun `asked in vain, a firewall is to blame, unless nobody was home`() {
        // Turned away: it isn't open there.
        assertNull(CallBack.connect(here, wall(), callsBack = true) { _, _ -> Closeable {} })
        // Nothing goes there at all.
        assertThrows(KeptOutException::class.java) { CallBack.connect(listOf("255.255.255.255"), 1, callsBack = true) { _, _ -> Closeable {} } }
    }

    @Test fun `it's what Seiðr for Linux takes`() {
        val request = CallBack.request()
        assertTrue(request, Regex("[0-9a-f]{32}").matches(request))
        assertEquals("SLCB$request", CallBack.preface(request).decodeToString())
    }
}
