package eu.bradshaw.seidr.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class EdgeScrollTest {
    private fun at(y: Float, bottom: Float = 1000f) = edgeScroll(y, 0f, bottom, 100f)

    @Test fun fasterTheNearerTheEdge() {
        assertEquals(0f, at(500f)); assertEquals(0f, at(100f)); assertEquals(0f, at(900f))
        assertEquals(-0.5f, at(50f)); assertEquals(0.5f, at(950f))
        assertEquals(-1f, at(-300f)); assertEquals(1f, at(2000f))
    }

    @Test fun aListTooShortToScrollStaysStill() = assertEquals(0f, at(10f, bottom = 150f))
}
