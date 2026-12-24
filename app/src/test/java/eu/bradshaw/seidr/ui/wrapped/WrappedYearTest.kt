package eu.bradshaw.seidr.ui.wrapped

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

class WrappedYearTest {
    private val years = (2000..2099).map(WrappedYear::of)

    /**
     * Every year is as it was first drawn (`wrapped-years.txt`). If this fails, a cover people already
     * have has changed: put it back rather than the file.
     */
    @Test fun `no year ever changes`() {
        val lines = javaClass.getResource("/wrapped-years.txt")!!.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertEquals(years.size, lines.size)
        for ((w, line) in years.zip(lines)) {
            val f = line.split('|')
            assertEquals(f[0].toInt(), w.year)
            same("${w.year} ground", f[1], listOf(w.ground))
            same("${w.year} colours", f[2], listOf(w.pink, w.orange, w.yellow, w.sky, w.blue).map { it.colour })
            same("${w.year} lettering", f[3], w.lettering)
            assertEquals("${w.year} confetti", f[4].toInt(), w.confetti.ordinal)
            assertEquals("${w.year} wave", f[5].toInt(), w.wave.ordinal)
            assertEquals("${w.year} phase", f[6].toFloat(), w.phase, 0.01f)
            assertEquals("${w.year} pitch", f[7].toFloat(), w.pitch, 0.001f)
            val ribbons = f[8].split(';').map { r -> r.split(' ').map { it.toFloat() } }
            assertEquals("${w.year} ribbons", ribbons.size, w.ribbons.size)
            for ((r, was) in w.ribbons.zip(ribbons)) listOf(r.a.x, r.a.y, r.b.x, r.b.y, r.width).zip(was).forEach { (a, b) -> assertEquals("${w.year} ribbon", b, a, 0.11f) }
        }
    }

    private fun same(what: String, was: String, now: List<Color>) = was.split(',').zip(now).forEach { (a, b) ->
        val x = a.toInt(16)
        val y = b.toArgb()
        for (shift in listOf(16, 8, 0)) assertTrue("$what: $a is ${Integer.toHexString(y)}", abs((x shr shift and 0xFF) - (y shr shift and 0xFF)) <= 1)
    }

    @Test fun `neighbours differ in every way`() {
        for ((a, b) in years.zipWithNext()) {
            assertNotEquals(a.confetti, b.confetti)
            assertNotEquals(a.wave, b.wave)
            assertNotEquals(a.lettering, b.lettering)
            assertNotEquals(a.ground, b.ground)
        }
        assertEquals(years.size, years.map { w -> w.ribbons.map { r -> listOf(r.a, r.b) } to listOf(w.ground, w.lettering, w.confetti, w.wave) }.toSet().size)
    }

    @Test fun `words can be read in every year`() {
        for (w in years) {
            for (c in w.lettering + w.brightWords + WrappedColours.Cream) for (under in listOf(w.ground, w.card))
                assertTrue("${w.year}: ${contrast(c, under)}", contrast(c, under) >= 4.5)
            for (c in w.bright + w.loud) assertTrue("${w.year} ink: ${contrast(c, w.ink)}", contrast(c, w.ink) >= 4.5)
        }
    }

    @Test fun `any year has a look`() {
        for (y in listOf(1900, 1999, 2100, 2500)) assertTrue(WrappedYear.of(y).ribbons.size >= 8)
    }

    private fun contrast(a: Color, b: Color): Double {
        fun light(c: Color) = listOf(c.red, c.green, c.blue).map { v -> if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }.let { (r, g, b) -> 0.2126 * r + 0.7152 * g + 0.0722 * b }
        val (hi, lo) = listOf(light(a), light(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }
}
