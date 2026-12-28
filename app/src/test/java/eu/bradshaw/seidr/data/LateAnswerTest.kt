package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.TinyServer
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LateAnswerTest {
    private val asks = AtomicInteger()
    private val asked = CountDownLatch(1)
    private val newer = CountDownLatch(1)
    private fun list(name: String) = TinyServer.ok(""""playlist":{"id":"p","name":"$name"}""")
    private val server = TinyServer { _, _ ->
        when (asks.incrementAndGet()) {
            1 -> { asked.countDown(); newer.await(5, TimeUnit.SECONDS); list("old") }
            2 -> list("new")
            else -> null
        }
    }

    /** An edit looks at its list again at once, and a look from before it may still be on its way. */
    @Test
    fun anOlderAnswerNeverTakesANewerOnesPlace() = runBlocking {
        val client = server.client()
        val old = async(Dispatchers.IO) { client.api.getPlaylist("p").ok().playlist?.name }
        asked.await(5, TimeUnit.SECONDS)
        assertEquals("new", client.api.getPlaylist("p").ok().playlist?.name)
        newer.countDown()
        assertEquals("new", old.await())
        // Out of reach: as last seen.
        assertEquals("new", client.api.getPlaylist("p").ok().playlist?.name)
    }
}
