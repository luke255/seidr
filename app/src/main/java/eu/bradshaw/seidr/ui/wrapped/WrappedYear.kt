package eu.bradshaw.seidr.ui.wrapped

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import eu.bradshaw.seidr.ui.theme.lchToArgb
import eu.bradshaw.seidr.ui.theme.maxChroma
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** A vivid colour that remembers how it was made, so two can be mixed by hue. */
internal class Accent(val tone: Double, val hue: Double) {
    val colour = Color(lchToArgb(tone, FULL, hue))

    /** The way to [to] by the hues between them: straight through RGB goes grey. */
    fun blend(to: Accent): List<Color> {
        val turn = mod(to.hue - hue + 180, 360.0) - 180
        return List(STEPS) { i ->
            val t = i / (STEPS - 1.0)
            Color(lchToArgb(tone + (to.tone - tone) * t, FULL, hue + turn * t))
        }
    }

    private companion object {
        /** More chroma than any of them can have: it's lowered to fit. */
        const val FULL = 112.0
        const val STEPS = 7
    }
}

internal enum class Confetti { TRIANGLES, DISCS, STRIPS, RINGS, STARS }

internal enum class Wave { BARS, DOTS, LINES }

/** One of a cover's ribbons, on its 600-unit square; an end outside the square runs off it. [tail]: [b] has a notch. */
internal class CoverRibbon(val a: Offset, val b: Offset, val width: Float, from: Accent, to: Accent, val tail: Boolean) {
    val colours: List<Color> = from.blend(to)
}

internal class CoverFlake(val x: Float, val y: Float, val size: Float, val colour: Color, val turn: Float, val fall: Float, val spin: Float)

/**
 * How a year's Wrapped! looks (pure, tested), worked out from the year alone, so every device
 * draws the same and no year has to be designed.
 *
 * **It must never change for a year that's been**: `WrappedYearTest` holds every one to what
 * it was. That's why the random numbers are our own ([Dice]), not Kotlin's, which may change.
 *
 * The parts go round in cycles of 7 layouts, 4 harmonies, 5 kinds of confetti, 3 waves and 11
 * pairs of lettering. Those share no factors, so neighbours differ in every one, and it's
 * thousands of years before the same set comes round. The hue takes a golden angle a year.
 */
internal class WrappedYear private constructor(val year: Int) {
    /** Years from the first one made. */
    private val n = year - 2026
    private val dice = Dice(n)

    /** Skips hues 55 to 130, which are brown and olive when dark. */
    private val hue = mod(130 + mod(FIRST_HUE + n * 137.508, 360.0) * 285 / 360, 360.0)

    /** Behind everything. */
    val ground = Color(lchToArgb(25.0, 58.0, hue))
    /** The shared card, which lies on [ground]. */
    val card = Color(lchToArgb(31.0, 58.0, hue))
    /** Text on [loud] and on the brights. */
    val ink = Color(lchToArgb(8.0, 30.0, hue))

    private val away = HARMONIES[n.mod(HARMONIES.size)]
    private val accents = away.mapIndexed { i, o -> vivid(hue + o, if (i == 4) 54.0 else 60.0, if (i == 4) -6 else 0) }

    /** Pink, orange, yellow, sky and blue in 2026; whatever's as far apart in other years. */
    val pink get() = accents[0]
    val orange get() = accents[1]
    val yellow get() = accents[2]
    val sky get() = accents[3]
    val blue get() = accents[4]

    val bright: List<Color> = listOf(yellow, pink, sky, orange).map { it.colour }
    /** [bright], light enough to read as words on [ground]. */
    val brightWords: List<Color> = listOf(yellow, pink, sky, orange).map(::words)
    /** The one that stands out: big numbers and names, and buttons. */
    val loud: Color get() = brightWords[0]
    val accentHue: Double get() = yellow.hue
    val groundHue: Double get() = hue

    /** "Wrapped!", then the year. */
    val lettering: List<Color> = LETTERING[n.mod(LETTERING.size)].map { i ->
        if (i < 0) WrappedColours.Cream else Color(lchToArgb(89.0, 48.0, hue + away[i]))
    }

    val confetti = Confetti.entries[n.mod(Confetti.entries.size)]
    val wave = Wave.entries[n.mod(Wave.entries.size)]
    /** Along the waveform. */
    val waveColours: List<Color> = pink.blend(orange) + orange.blend(yellow).drop(1)

    // In this order, as each takes from the dice.
    val ribbons: List<CoverRibbon> = ribbons()
    val phase = (dice.next() * 6).toFloat()
    val pitch = (0.2 + dice.next() * 0.22).toFloat()
    val flakes = List(28) { i ->
        CoverFlake((dice.next() * SIDE).toFloat(), (dice.next() * SIDE).toFloat(), (8 + dice.next() * 14).toFloat(), bright[i % 4],
            (dice.next() * 6.28).toFloat(), (8 + dice.next() * 14).toFloat(), ((0.3 + dice.next() * 0.8) * if (i % 2 == 0) 1 else -1).toFloat())
    }

    private class Line(val ax: Double, val ay: Double, val bx: Double, val by: Double, val width: Double, val from: Accent, val to: Accent, val tail: Boolean = true)

    private fun ribbons(): List<CoverRibbon> {
        val layout = n.mod(7)
        val lines = when (layout) {
            0 -> scattered()
            1 -> slanted()
            2 -> fanned()
            3 -> folded()
            4 -> woven()
            5 -> upright()
            else -> chevrons()
        }
        // The second time round a layout is the other way about.
        val flip = n.floorDiv(7).mod(2) == 1
        fun x(v: Double) = (if (flip) SIDE - v else v).toFloat()
        // The scattered ones are already placed clear of the words.
        return (if (layout == 0) lines else lines.mapNotNull(::clearOfWords)).map {
            CoverRibbon(Offset(x(it.ax), it.ay.toFloat()), Offset(x(it.bx), it.by.toFloat()), it.width.toFloat(), it.from, it.to, it.tail)
        }
    }

    private fun scattered() = listOf(
        Line(112.0, 505.0, 112.0, 222.0, 40.0, blue, blue, false),
        Line(410.0, 222.0, 566.0, 350.0, 38.0, blue, blue),
        Line(-30.0, 425.0, 272.0, 232.0, 46.0, blue, sky),
        Line(-30.0, 535.0, 112.0, 394.0, 46.0, yellow, orange, false),
        Line(352.0, 212.0, 508.0, 428.0, 44.0, pink, orange, false),
        Line(34.0, 440.0, 398.0, 250.0, 48.0, pink, orange),
        Line(630.0, 164.0, 440.0, 240.0, 44.0, orange, yellow),
        Line(284.0, 612.0, 630.0, 467.0, 46.0, orange, yellow),
        Line(542.0, 388.0, 458.0, 630.0, 46.0, sky, blue),
        Line(470.0, -10.0, 296.0, 46.0, 36.0, orange, orange),
        Line(600.0, -28.0, 520.0, 58.0, 38.0, sky, blue),
    )

    private fun slanted(): List<Line> {
        val angle = rad(-26 - dice.next() * 14)
        val dx = cos(angle)
        val dy = sin(angle)
        val pairs = listOf(pink to orange, blue to sky, orange to yellow)
        return List(12) { i ->
            val k = i - 5.5
            val along = (dice.next() - 0.5) * 220
            val half = 100 + dice.next() * 170
            val width = 36 + dice.next() * 12
            val s = if (dice.next() < 0.5) half else -half
            val x = 300 - dy * k * 67 + dx * along
            val y = 300 + dx * k * 67 + dy * along
            val (from, to) = pairs[(i - 5).mod(3)]
            Line(x - dx * s, y - dy * s, x + dx * s, y + dy * s, width, from, to)
        }
    }

    private fun fanned(): List<Line> {
        val y = 290 + dice.next() * 50
        val pairs = listOf(blue to sky, pink to orange, orange to yellow, sky to blue, pink to pink, yellow to orange)
        val left = List(6) { k ->
            val a = rad(-65 + k * 26 + (dice.next() - 0.5) * 6)
            val l = if (k == 2) 440.0 else 300 + dice.next() * 170
            Line(-50.0, y, -50 + cos(a) * l, y + sin(a) * l, 44.0, pairs[k].first, pairs[k].second)
        }
        val corner = List(3) { k ->
            val a = rad(196.0 + k * 32)
            val l = 170 + dice.next() * 110
            Line(640.0, 640.0, 640 + cos(a) * l, 640 + sin(a) * l, 40.0, pairs[k + 1].first, pairs[k + 1].second)
        }
        return left + corner +
            Line(640.0, 250.0, 470 + dice.next() * 30, 215 + dice.next() * 20, 38.0, orange, yellow) +
            Line(640.0, 390.0, 470 + dice.next() * 30, 330 + dice.next() * 20, 38.0, pink, orange)
    }

    private fun folded(): List<Line> {
        val folds = 5 + floor(dice.next() * 2).toInt()
        val pairs = listOf(pink to orange, blue to sky, orange to yellow)
        fun zigzag(x: Double, high: Double, low: Double, count: Int, step: Double, width: Double, first: Int) = List(count) { i ->
            val up = i % 2 == 0
            val (from, to) = pairs[(i + first) % 3]
            Line(x + i * step, if (up) low else high, x + (i + 1) * step, if (up) high else low, width, from, to, i == count - 1)
        }
        return zigzag(-40.0, 218.0, 392.0, folds, 680.0 / folds, 46.0, 0) + zigzag(-30.0, 530.0, 620.0, 2, 80.0, 38.0, 1) +
            zigzag(530.0, 530.0, 620.0, 1, 100.0, 38.0, 2) + zigzag(-20.0, -20.0, 44.0, 4, 160.0, 28.0, 1)
    }

    private fun woven(): List<Line> {
        val tilt = 40 + dice.next() * 10
        val pairs = listOf(pink to orange, blue to sky, orange to yellow, sky to blue)
        return (-20..640 step 106).flatMap { row ->
            (-10..640 step 150).map { column ->
                val a = rad(if ((column + 10) / 150 % 2 == 0) -tilt else tilt)
                val half = 74 + dice.next() * 46
                val x = column + (dice.next() - 0.5) * 36 + if (row % 4 != 0) 20 else 0
                val y = row + (dice.next() - 0.5) * 24
                val (from, to) = pairs[floor(dice.next() * 4).toInt()]
                Line(x - cos(a) * half, y - sin(a) * half, x + cos(a) * half, y + sin(a) * half, 38.0, from, to)
            }
        }
    }

    private fun upright(): List<Line> {
        val pairs = listOf(blue to sky, pink to orange, orange to yellow)
        return (0 until 9).flatMap { i ->
            val x = 20.0 + i * 70
            fun line(from: Double, to: Double, pair: Int) = pairs[pair % 3].let { (a, b) -> Line(x, from, x, to, 38.0, a, b) }
            val up = dice.next() < 0.5
            val l = 95 + dice.next() * 105
            listOf(
                if (up) line(404.0, 404 - l, i) else line(196.0, 196 + l, i),
                // Longer either side of the year.
                line(640.0, if (x < 140 || x > 450) 440 + dice.next() * 110 else 536 + dice.next() * 20, i + 1),
                line(-30.0, 18 + dice.next() * 36, i + 2),
            )
        }
    }

    private fun chevrons(): List<Line> {
        val pairs = listOf(blue to sky, pink to orange, orange to yellow, sky to blue)
        val first = floor(dice.next() * 4).toInt()
        val arm = 88 + dice.next() * 18
        return (0 until 6).flatMap { i ->
            val x = 10.0 + i * 122
            val (a, b) = pairs[(i + first) % 4]
            listOf(Line(x - arm, 302 - arm, x + 10, 312.0, 40.0, a, b, false), Line(x - arm, 302 + arm, x + 10, 292.0, 40.0, a, b, false))
        } + (0 until 5).flatMap { i ->
            val x = 20.0 + i * 140
            val (a, b) = pairs[(i + first + 2) % 4]
            listOf(Line(x - 50, 640.0, x + 30, 560.0, 34.0, a, b, false), Line(x - 50, -46.0, x + 30, 34.0, 34.0, a, b, false))
        }
    }

    /** The longest part of [l] that touches neither word, or null if there's too little of it. */
    private fun clearOfWords(l: Line): Line? {
        val dx = l.bx - l.ax
        val dy = l.by - l.ay
        val length = hypot(dx, dy)
        val room = l.width / 2 + 4
        var start = -1
        var from = 0
        var to = -1
        var s = 0
        while (s <= length) {
            val x = l.ax + dx * s / length
            val y = l.ay + dy * s / length
            if (WORDS.any { x > it[0] - room && x < it[2] + room && y > it[1] - room && y < it[3] + room }) start = -1
            else {
                if (start < 0) start = s
                if (to < 0 || s - start > to - from) { from = start; to = s }
            }
            s += 4
        }
        if (to < 0 || to - from < l.width * 1.25) return null
        return Line(l.ax + dx * from / length, l.ay + dy * from / length, l.ax + dx * to / length, l.ay + dy * to / length,
            l.width, l.from, l.to, l.tail || to < length - 5)
    }

    companion object {
        /** The folder of all of them, whose cover has no year on it: a look none of them has, as none is from before 1900. */
        const val NONE = 1895
        /** A cover is drawn on a square this big, then scaled. */
        const val SIDE = 600.0
        private const val FIRST_HUE = (300 - 130) * 360.0 / 285

        /** Degrees from the ground's hue to each of the five. */
        private val HARMONIES = listOf(
            listOf(63, 109, 142, -28, -4),
            listOf(-62, -100, -140, 38, 8),
            listOf(125, 160, 195, -75, -45),
            listOf(180, 215, 85, -40, -15),
        )
        /** Which of the five "Wrapped!" and the year are a pale tint of; -1 is cream. */
        private val LETTERING = listOf(
            listOf(-1, -1), listOf(2, 2), listOf(-1, 0), listOf(3, 3), listOf(1, -1), listOf(4, 4),
            listOf(2, 3), listOf(0, 0), listOf(-1, 2), listOf(1, 1), listOf(3, -1),
        )
        /** Where the two words are: left, top, right, bottom. */
        private val WORDS = listOf(doubleArrayOf(46.0, 64.0, 554.0, 186.0), doubleArrayOf(156.0, 414.0, 444.0, 520.0))

        private val made = ConcurrentHashMap<Int, WrappedYear>()
        fun of(year: Int): WrappedYear = made.getOrPut(year) { WrappedYear(year) }

        private fun rad(degrees: Double) = degrees * Math.PI / 180

        /** [hue] at the tone where it's most vivid, kept light enough for the ground. */
        private fun vivid(hue: Double, lowest: Double, shift: Int): Accent {
            val h = mod(floor(hue + 0.5), 360.0)
            val tone = (42..88).maxBy { maxChroma(it.toDouble(), h) }
            return Accent((tone + shift).toDouble().coerceIn(lowest, 86.0), mod(hue, 360.0))
        }

        private fun words(a: Accent) = Color(lchToArgb(maxOf(a.tone, 82.0), 112.0, a.hue))
    }
}

/** The year whose colours the Wrapped! screens are drawn in. */
internal val LocalWrappedYear = staticCompositionLocalOf<WrappedYear> { error("no year") }

private fun mod(a: Double, b: Double): Double = ((a % b) + b) % b

/** Random numbers from 0 to 1, the same for a [seed] for good (mulberry32). */
private class Dice(seed: Int) {
    private var s = (seed xor 0x5e1d) * -0x61c8864f

    fun next(): Double {
        s += 0x6d2b79f5
        var t = (s xor (s ushr 15)) * (s or 1)
        t = t xor (t + (t xor (t ushr 7)) * (t or 61))
        return (t xor (t ushr 14)).toUInt().toDouble() / 4294967296.0
    }
}
