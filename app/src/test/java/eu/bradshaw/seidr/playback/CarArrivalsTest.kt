package eu.bradshaw.seidr.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarArrivalsTest {
    private val car = CarArrivals()

    @Test fun `it arrives each time Android Auto connects, however soon`() {
        assertFalse(car.arrived(false, controller = false))
        assertTrue(car.arrived(true, controller = false))
        // Its controllers come, and go when nothing's been pressed for a while: it's there all along.
        assertFalse(car.arrived(true, controller = true))
        assertFalse(car.arrived(true, controller = false))
        assertTrue(car.there)
        assertFalse(car.arrived(true, controller = true))
        // A dropped line, back at once, with the last one's controller still there.
        assertFalse(car.arrived(false, controller = true))
        assertFalse(car.there)
        assertTrue(car.arrived(true, controller = true))
    }

    @Test fun `without Android Auto to ask, its controllers say`() {
        assertTrue(car.arrived(null, controller = true))
        assertFalse(car.arrived(null, controller = true))
        assertFalse(car.arrived(null, controller = false))
        assertTrue(car.arrived(null, controller = true))
    }

    @Test fun `one that was there already hasn't just arrived`() {
        assertTrue(car.arrived(null, controller = true))
        assertFalse(car.arrived(true, controller = true))
    }
}
