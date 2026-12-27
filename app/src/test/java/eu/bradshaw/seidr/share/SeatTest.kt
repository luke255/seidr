package eu.bradshaw.seidr.share

import eu.bradshaw.seidr.playback.CarArrivals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** No way into anyone's queue while a car's connected. As in PlaybackService: [says] is what's heard of the car. */
class SeatTest {
    private val car = CarArrivals()
    private val shown = mutableListOf<String?>()
    private val seat = Seat<String, String>({ car.there }) { shown += it }

    private fun says(signal: Boolean?, controller: Boolean = false) {
        if (car.arrived(signal, controller)) { seat.withdraw(); seat.leave() }
    }

    private fun joined(a: String = "ask") { assertTrue(seat.ask(a)); assertEquals("in", seat.take(a) { "in" }) }

    @Test fun `with no car, asking and being let in work`() {
        says(false)
        joined()
        assertEquals("in", seat.guest)
        assertNull(seat.asking)
        assertEquals(listOf("ask", null), shown)
        // One at a time.
        assertFalse(seat.ask("another"))
    }

    // Listen together, Listening now, and someone found by Bluetooth: all of them ask.
    @Test fun `in the car, nobody can be asked`() {
        says(true)
        assertFalse(seat.ask("ask"))
        assertNull(seat.asking)
        assertTrue(shown.isEmpty())
        says(false)
        assertTrue(seat.ask("ask"))
    }

    @Test fun `without Android Auto to ask, its controllers close it too`() {
        says(null, controller = true)
        assertFalse(seat.ask("ask"))
    }

    // The answer comes from the server, over Wi-Fi or over Bluetooth: all of them take the seat.
    @Test fun `a request still waiting when the car connects is withdrawn, and a late yes does nothing`() {
        assertTrue(seat.ask("ask"))
        says(true)
        assertNull(seat.asking)
        assertNull(seat.take("ask") { fail("let in"); "in" })
        // Nor once the car's gone.
        says(false)
        assertNull(seat.take("ask") { fail("let in"); "in" })
        assertNull(seat.guest)
    }

    @Test fun `a yes that comes before anyone's been told of the car does nothing`() {
        assertTrue(seat.ask("ask"))
        // Known, but the request's not withdrawn yet.
        car.arrived(true, controller = false)
        assertNull(seat.take("ask") { fail("let in"); "in" })
        assertNull(seat.guest)
    }

    @Test fun `a yes to an earlier request doesn't answer this one`() {
        assertTrue(seat.ask("first"))
        assertEquals("first", seat.withdraw())
        assertTrue(seat.ask("second"))
        assertNull(seat.take("first") { fail("let in"); "in" })
        assertEquals("second", seat.asking)
    }

    @Test fun `the car connecting ends the visit, and a line that comes back doesn't bring it back`() {
        joined()
        says(true)
        assertNull(seat.guest)
        assertNull(seat.take("ask") { fail("let in"); "in" })
        says(false)
        assertNull(seat.take("ask") { fail("let in"); "in" })
    }

    @Test fun `after a restart in the car there's no place to come back to, and none to be had`() {
        joined()
        val car = CarArrivals()
        val again = Seat<String, String>({ car.there })
        assertTrue(again.free)
        // Android Auto's answer comes a moment after the start: whatever was asked by then goes.
        assertTrue(again.ask("ask"))
        assertTrue(car.arrived(true, controller = false))
        assertNull(again.take("ask") { fail("let in"); "in" })
    }
}
