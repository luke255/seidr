package eu.bradshaw.seidr.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerStatusTest {
    @Test fun `counts each time the server comes back, and nothing else`() {
        val status = ServerStatus(CoroutineScope(Dispatchers.Unconfined))
        assertEquals(0, status.returns.value)
        status.reportSuccess()
        assertEquals(0, status.returns.value)
        status.reportFailure(); status.setNetwork(false)
        assertEquals(0, status.returns.value)
        status.setNetwork(true)
        assertEquals("a network, but no server yet", 0, status.returns.value)
        status.reportSuccess()
        assertEquals(1, status.returns.value)
        status.setNetwork(false); status.setNetwork(true)
        assertEquals(2, status.returns.value)
    }
}
