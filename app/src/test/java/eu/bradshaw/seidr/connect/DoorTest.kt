package eu.bradshaw.seidr.connect

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class DoorTest {
    private class Line : Closeable { var closed = false; override fun close() { closed = true } }

    private fun TestScope.at(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test fun `whoever isn't in in time is hung up on, whatever they've said`() = runTest {
        val door = Door(backgroundScope)
        val idle = Line(); val real = Line(); val person = Line()
        door.come("a", idle, 15_000)
        door.come("b", real, 15_000).letIn()
        // Somebody's comparing a code.
        val slow = door.come("c", person, 15_000)
        at(10_000)
        slow.within(130_000)
        at(6_000)
        assertTrue(idle.closed)
        assertFalse(real.closed || person.closed)
        at(130_000)
        assertTrue(person.closed)
        assertFalse(real.closed)
        // Too late to be given longer.
        slow.within(1_000)
    }

    @Test fun `one address can't have every place`() = runTest {
        val door = Door(backgroundScope, most = 6, each = 3)
        val mallory = List(5) { Line().also { l -> door.come("mallory", l, 15_000) } }
        assertEquals(listOf(true, true, false, false, false), mallory.map { it.closed })
        val others = List(6) { i -> Line().also { l -> door.come("other $i", l, 15_000) } }
        // Whoever has most gives way, and with one each whoever's been here longest.
        assertEquals(0, mallory.count { !it.closed })
        assertEquals(0, others.count { it.closed })
    }

    @Test fun `those who say nothing don't hold up anybody else's work`() = runBlocking {
        val door = Door(this, most = 70, each = 70)
        val hold = CountDownLatch(1)
        // More than Dispatchers.IO has threads for.
        repeat(70) { launch(door.threads) { hold.await() } }
        val done = CountDownLatch(1)
        launch(kotlinx.coroutines.Dispatchers.IO) { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        hold.countDown()
    }
}
