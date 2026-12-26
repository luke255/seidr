package eu.bradshaw.seidr.sync

import eu.bradshaw.seidr.data.ServerConfig
import eu.bradshaw.seidr.data.ServerStatus
import eu.bradshaw.seidr.data.api.NotSubsonicException
import eu.bradshaw.seidr.data.api.ResponseStore
import eu.bradshaw.seidr.data.api.ServerAwayException
import eu.bradshaw.seidr.data.api.SubsonicClient
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.PendingEdit
import eu.bradshaw.seidr.data.db.PendingScrobble
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.concurrent.thread

/** Something other than the server answering for it (a proxy, a captive portal) loses no plays and no edits. */
class ServerAwayTest {
    private val page = "<!DOCTYPE html><html></html>"
    private val fine = """{"subsonic-response":{"status":"ok"}}"""
    private fun refusal(code: Int) = """{"subsonic-response":{"status":"failed","error":{"code":$code,"message":"no"}}}"""

    /** Every answer that isn't the server's own. */
    private val strangers = listOf(502 to page, 503 to page, 504 to "", 500 to page, 429 to "", 403 to page, 200 to page, 200 to """{"login":"needed"}""")

    @Volatile private var answer = 200 to fine
    @Volatile private var asked = 0

    // A real socket: a pretend server among OkHttp's interceptors would answer before the client's own see anything.
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    @Suppress("unused") private val server = thread(isDaemon = true) {
        while (true) {
            val s = try { socket.accept() } catch (_: IOException) { return@thread }
            s.use {
                val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val head = generateSequence { input.readLine() }.takeWhile { l -> l.isNotEmpty() }.toList()
                // Not a request (a connection opened and dropped).
                if (head.isEmpty()) return@use
                val length = head.firstOrNull { l -> l.startsWith("Content-Length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                repeat(length) { input.read() }
                asked++
                val (code, body) = answer
                it.getOutputStream().write("HTTP/1.1 $code x\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
            }
        }
    }

    @After fun close() = socket.close()

    private val status = ServerStatus(CoroutineScope(Dispatchers.Unconfined))
    private val client = SubsonicClient({ ServerConfig("http://127.0.0.1:${socket.localPort}", "sam", "pw") }, "salt", OkHttpClient(),
        ResponseStore(Files.createTempDirectory("away").toFile()), status)

    private val queue = object : EditQueue {
        val list = mutableListOf<PendingEdit>()
        var next = 1L
        override suspend fun insertEdit(edit: PendingEdit) { list += edit.copy(id = next++) }
        override suspend fun edits() = list.toList()
        override suspend fun noteEdit(id: Long, before: Int) { list.replaceAll { if (it.id == id) it.copy(before = before) else it } }
        override suspend fun deleteEdit(id: Long) { list.removeAll { it.id == id } }
    }
    private val editor = PlaylistEditor({ client.strict }, queue) {}

    private val waiting = (1L..3L).map { PendingScrobble(id = it, songId = "s$it", time = it, owner = "o") }
    private suspend fun leftAfterReplay(): List<Long> {
        val left = waiting.map { it.id }.toMutableList()
        Plays.replay(client.strict, waiting) { left -= it }
        return left
    }

    @Test fun `a play is kept unless the server itself turns it down`() = runBlocking {
        for (a in strangers + (200 to refusal(40)) + (200 to refusal(50))) {
            answer = a
            assertEquals("$a", Plays.Sent.LATER, Plays.send(client.strict, "s", 1))
        }
        answer = 200 to refusal(70)
        assertEquals(Plays.Sent.REFUSED, Plays.send(client.strict, "s", 1))
        answer = 200 to fine
        assertEquals(Plays.Sent.DONE, Plays.send(client.strict, "s", 1))
    }

    @Test fun `waiting plays survive a pass, which stops at the first`() = runBlocking {
        for (a in strangers) {
            answer = a
            asked = 0
            assertEquals("$a", listOf(1L, 2L, 3L), leftAfterReplay())
            assertEquals("$a", 1, asked)
        }
        answer = 200 to refusal(70)
        assertEquals(emptyList<Long>(), leftAfterReplay())
        answer = 200 to fine
        assertEquals(emptyList<Long>(), leftAfterReplay())
    }

    @Test fun `edits are queued, and stay queued until the server answers`() = runBlocking {
        for (a in strangers) {
            answer = a
            queue.list.clear()
            assertEquals("$a", EditResult.Queued, editor.add("p", listOf("x")))
            assertEquals("$a", EditResult.Queued, editor.add("p", listOf("y", "z")))
            assertEquals("$a", EditResult.Queued, editor.remove("p", "x", 0))
            assertEquals("$a", EditResult.Queued, editor.rename("p", "n"))
            assertEquals("$a", listOf("x", "y", "z", "x", null), queue.list.map { it.songId })
            assertTrue("$a", editor.delete("p") is EditResult.Failed)
            assertEquals("$a", null, editor.songsOf("p"))
            editor.replayPending()
            assertEquals("$a", 5, queue.list.size)
        }
        answer = 200 to """{"subsonic-response":{"status":"ok","playlist":{"id":"p","name":"n","songCount":0}}}"""
        editor.replayPending()
        assertTrue(queue.list.isEmpty())
    }

    @Test fun `the strict client says which it was, and screens still get their last-seen copy`() = runBlocking {
        assertEquals("ok", client.api.getPlaylists().ok().status)
        answer = 502 to page
        assertTrue(runCatching { client.strict.getPlaylists() }.exceptionOrNull() is ServerAwayException)
        assertFalse(status.reachable.value)
        status.reportSuccess()
        assertEquals("ok", client.api.getPlaylists().ok().status)
        answer = 200 to page
        assertTrue(runCatching { client.strict.getPlaylists() }.exceptionOrNull() is NotSubsonicException)
    }
}
