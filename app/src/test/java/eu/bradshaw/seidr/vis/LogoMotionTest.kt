package eu.bradshaw.seidr.vis

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

class LogoMotionTest {
    private val motion = LogoMotion()
    private var at = 0L

    /** Plays [seconds] of [sound] (seconds since the start → sample), calling [each] after every frame. */
    private fun play(seconds: Float, rate: Int = 48_000, fps: Int = 60, each: () -> Unit = {}, sound: (Double) -> Double) {
        val n = rate / fps
        val pcm = FloatArray(n * 2)
        repeat((seconds * fps).toInt()) {
            for (i in 0 until n) {
                val v = sound(at++ / rate.toDouble()).toFloat()
                pcm[2 * i] = v; pcm[2 * i + 1] = v
            }
            motion.step(pcm, n, rate, 1f / fps)
            each()
        }
    }

    private fun tone(hz: Double, t: Double) = sin(2 * PI * hz * t)
    /** A short burst of [hz] every half second. */
    private fun pulse(hz: Double, t: Double) = tone(hz, t) * exp(-(t % 0.5) * 14)
    private fun light(i: Int) = motion.circles[4 * i + 3]

    /** The brightest each circle got. */
    private fun brightest(rate: Int = 48_000, sound: (Double) -> Double): FloatArray {
        val most = FloatArray(3)
        play(4f, rate, sound = sound)
        play(4f, rate, each = { for (i in 0..2) most[i] = maxOf(most[i], light(i)) }, sound = sound)
        return most
    }

    @Test fun `it's a fixed meter, the same whatever came before`() {
        val quiet = LogoMotionTest()
        play(6f) { 0.6 * tone(55.0, it) }
        quiet.play(6f) { 0.06 * quiet.tone(55.0, it) }
        assertTrue(light(0) > quiet.light(0) + 0.2f)
        play(3f) { 0.15 * tone(55.0, it) }
        quiet.play(3f) { 0.15 * quiet.tone(55.0, it) }
        // Louder than it had been was a drop, so the bass may be another circle's by now.
        assertEquals((0..2).maxOf(quiet::light), (0..2).maxOf(::light), 0.02f)
    }

    @Test fun `silence is the plain logo, still`() {
        val still = motion.circles.copyOf()
        play(2f) { 0.0 }
        assertArrayEquals(still, motion.circles, 0.01f)
        assertEquals(1f, motion.shade, 0f)
        assertEquals(LogoMotion.CENTRE, hypot(still[0], still[1]), 0.1f)
        assertEquals(LogoMotion.REST, still[3], 0f)
    }

    @Test fun `each band lights its own circle, at any sample rate`() {
        for (rate in listOf(44_100, 48_000, 96_000, 192_000)) for ((i, hz) in listOf(55.0, 800.0, 8_000.0).withIndex()) {
            val fresh = LogoMotionTest()
            val most = fresh.brightest(rate) { 0.4 * fresh.pulse(hz, it) }
            assertTrue("$hz Hz at $rate: ${most.toList()}", most[i] > LogoMotion.REST + 0.12f)
            for (j in 0..2) if (j != i) assertTrue("$hz Hz at $rate: ${most.toList()}", most[j] < LogoMotion.REST + 0.05f)
        }
    }

    @Test fun `all three at once is white in the middle`() {
        val most = brightest { 1.2 * pulse(55.0, it) + 0.8 * pulse(800.0, it) + 0.3 * pulse(8_000.0, it) }
        assertTrue(most.toList().toString(), most.all { it > 0.8f })
    }

    @Test fun `a steady beat, or music after a pause, isn't a drop`() {
        val none = { assertFalse(motion.dropping) }
        play(20f, each = none) { 0.5 * pulse(55.0, it) }
        play(3f, each = none) { 0.0 }
        play(10f, each = none) { 0.8 * tone(200.0, it) }
    }

    @Test fun `the circles stay where they are, however hard it hits`() {
        val home = motion.circles.copyOf()
        play(8f, each = {
            for (i in 0..2) for (j in 0..1) assertEquals(home[4 * i + j], motion.circles[4 * i + j], 0.01f)
        }) { 0.5 * pulse(55.0, it) + 0.2 * pulse(8_000.0, it) }
    }

    @Test fun `quiet breaking into loud is one drop, which lands back in place`() {
        var drops = 0
        var was = false
        var furthest = 0f
        val count = {
            if (motion.dropping && !was) drops++
            was = motion.dropping
            for (i in 0..2) furthest = maxOf(furthest, hypot(motion.circles[4 * i], motion.circles[4 * i + 1]) + motion.circles[4 * i + 2])
        }
        play(8f, each = count) { 0.1 * tone(400.0, it) }
        assertEquals(0, drops)
        play(10f, each = count) { 0.4 * tone(55.0, it) + 0.3 * tone(400.0, it) }
        assertEquals(1, drops)
        assertTrue("$furthest", furthest > 500f && furthest + 5f < LogoMotion.REACH)
        play(4f, each = count) { 0.0 }
        assertEquals(-150.3f, motion.circles[0], 1f)
        assertEquals(-86.8f, motion.circles[1], 1f)
    }

    @Test fun `each drop hands every circle's band on, clockwise`() {
        // Red, green, blue is clockwise: the bass goes from one to the next, and then round again.
        for (bass in listOf(0, 1, 2, 0)) {
            play(8f) { 0.04 * tone(55.0, it) }
            assertFalse(motion.dropping)
            val was = motion.circles.copyOf()
            play(12f, each = {
                // It goes over smoothly, with no jump in size.
                for (i in 0..2) assertEquals(was[4 * i + 2], motion.circles[4 * i + 2], 12f)
                motion.circles.copyInto(was)
            }) { 0.5 * tone(55.0, it) }
            for (i in 0..2) assertEquals("$bass", i == (bass + 1) % 3, light(i) > 0.9f)
        }
    }

    @Test fun `a breath before the drop doesn't hide it`() {
        play(8f) { 0.1 * tone(400.0, it) }
        play(0.5f) { 0.0 }
        var dropped = false
        play(1f, each = { dropped = dropped || motion.dropping }) { 0.5 * tone(55.0, it) }
        assertTrue(dropped)
    }

    @Test fun `it moves alike at 30 and 60 frames a second`() {
        val slow = LogoMotionTest()
        play(6f) { 0.5 * pulse(55.0, it) }
        slow.play(6f, fps = 30) { 0.5 * slow.pulse(55.0, it) }
        assertEquals(motion.circles[2], slow.motion.circles[2], 8f)
    }
}
