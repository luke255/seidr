package eu.bradshaw.seidr.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream

class OlderAndroidTest {
    private val bytes = ByteArray(20_000) { it.toByte() }

    @Test fun `reads no more than asked, however little comes at once`() {
        val slow = object : InputStream() {
            val from = bytes.inputStream()
            override fun read() = from.read()
            override fun read(b: ByteArray, off: Int, len: Int) = from.read(b, off, minOf(len, 7))
        }
        assertArrayEquals(bytes.copyOf(10_001), slow.upTo(10_001))
        assertArrayEquals(bytes, bytes.inputStream().upTo(1_000_000))
        assertArrayEquals(ByteArray(0), bytes.inputStream().upTo(0))
    }

    @Test fun `tells addresses from names`() {
        for (s in listOf("192.168.1.20", "10.0.0.255", "::1", "fe80::1%wlan0", "fd00:1:2::3")) assertTrue(s, looksNumeric(s))
        for (s in listOf("", "nas.local", "256.1.1.1", "1.2.3", "1.2.3.4.5", "evil.com:80", "10.0.0.1 ", "dead.beef")) assertFalse(s, looksNumeric(s))
    }
}
