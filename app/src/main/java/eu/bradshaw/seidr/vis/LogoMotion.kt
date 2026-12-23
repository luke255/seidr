package eu.bradshaw.seidr.vis

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How luke255's logo moves: its red, green and blue circles are the music's
 * bass, mids and treble (lowest to highest, in light as in sound). A band's
 * hits swell and brighten its own circle, which stays where it is, so the
 * overlaps mix whatever's playing and the middle is white only when it all
 * hits at once. When a quiet passage breaks into a loud one ([dropping]) the three fly
 * apart, go once round each other and slam back together. In silence it's
 * the plain logo, dimmed and still.
 *
 * Pure: [step] with each frame's audio, then read [circles] and [shade].
 */
class LogoMotion {
    /** Red, green, blue: each one's x, y (down), radius, all in the logo's own units about its white middle, and light, 0..1. */
    val circles = FloatArray(12)
    /** How much of the logo's one gradient to draw: it belongs to the three together, so it goes as they part. */
    var shade = 1f
        private set
    /** 0 in silence, 1 with music. */
    var alive = 0f
        private set
    val dropping get() = drop >= 0f

    private val bands = arrayOf(
        // Slow to fade, to twitchy. The weights even out how much less there is of higher sounds.
        Band(weight = 1f, full = 1f, decay = 2.6f),
        Band(weight = 1.2f, full = 0.6f, decay = 3.2f),
        Band(weight = 5f, full = 0.7f, decay = 5f),
    )

    // Two one-pole filters each, one after the other.
    private var low1 = 0f; private var low2 = 0f
    private var cut1 = 0f; private var cut2 = 0f
    private var mid1 = 0f; private var mid2 = 0f
    private var high1 = 0f; private var high2 = 0f

    // Spotting a drop: how loud it is now, its recent peak, and what that has usually been lately.
    private var loud = 0f
    private var peak = 0f
    private var usual = 0f
    private var above = 0f
    private var heard = 0f
    private var silent = 0f
    private var rested = REST_S
    /** Seconds into a drop, or -1. */
    private var drop = -1f
    /** The white it lands in, fading. */
    private var landing = 0f

    init { place() }

    /** Moves on by [dt] seconds, in which [frames] stereo frames of [pcm] at [rate] Hz became audible. */
    fun step(pcm: FloatArray, frames: Int, rate: Int, dt: Float) {
        if (frames > 0 && rate > 0) listen(pcm, frames, rate, frames / rate.toFloat())
        alive = ease(alive, if (silent > 0.15f || heard == 0f) 0f else 1f, dt, 0.35f)
        val most = bands.maxOf { it.recent }
        for (b in bands) b.move(dt, most, alive)
        landing = (landing - dt / LANDING_S).coerceAtLeast(0f)
        if (dropping) {
            drop += dt
            if (drop >= DROP_S) {
                drop = -1f
                landing = 1f
            }
        }
        place()
    }

    private fun listen(pcm: FloatArray, frames: Int, rate: Int, seconds: Float) {
        val aLow = pole(BASS_HZ, rate); val aCut = pole(MID_FROM_HZ, rate); val aTop = pole(MID_TO_HZ, rate); val aHigh = pole(TREBLE_HZ, rate)
        var all = 0f; var bass = 0f; var mids = 0f; var treble = 0f
        for (i in 0 until frames) {
            val x = (pcm[2 * i] + pcm[2 * i + 1]) * 0.5f
            low1 += (x - low1) * aLow; low2 += (low1 - low2) * aLow
            cut1 += (x - cut1) * aCut
            val m1 = x - cut1
            cut2 += (m1 - cut2) * aCut
            val m2 = m1 - cut2
            mid1 += (m2 - mid1) * aTop; mid2 += (mid1 - mid2) * aTop
            high1 += (x - high1) * aHigh
            val h1 = x - high1
            high2 += (h1 - high2) * aHigh
            val h2 = h1 - high2
            all += x * x; bass += low2 * low2; mids += mid2 * mid2; treble += h2 * h2
        }
        bands[0].hear(sqrt(bass / frames), seconds)
        bands[1].hear(sqrt(mids / frames), seconds)
        bands[2].hear(sqrt(treble / frames), seconds)
        watch(sqrt(all / frames), seconds)
    }

    /** Whether this is the moment a quiet passage breaks into a loud one. */
    private fun watch(level: Float, dt: Float) {
        rested += dt
        if (level < SILENCE) {
            silent += dt
            // A breath before the drop is part of it; a pause or a gap isn't, or every play would be one.
            if (silent > 1f) { heard = 0f; loud = 0f; peak = 0f; usual = 0f; above = 0f }
        } else {
            silent = 0f
        }
        if (silent > 1f) return
        loud = ease(loud, level, dt, 0.15f)
        // Peaks, not the average: between sparse kicks it's quiet too, and each isn't a drop.
        peak = max(loud, peak * exp(-dt))
        if (heard < SETTLE_S) usual = max(usual, peak)
        heard += dt
        above = if (loud > usual * DROP_RATIO) above + dt else 0f
        if (heard > SETTLE_S && above > 0.08f && rested > REST_S && !dropping) {
            drop = 0f; rested = 0f; above = 0f
        }
        usual = ease(usual, peak, dt, 3f)
    }

    private fun place() {
        var apart = 0f
        var turn = 0f
        if (dropping) {
            val u = (drop / DROP_S).coerceIn(0f, 1f)
            // Out in a burst, round, and back faster and faster.
            val back = ((u - 0.6f) / 0.4f).coerceIn(0f, 1f)
            apart = smooth(u / 0.3f) * (1f - back * back * back)
            turn = 2f * PI.toFloat() * smooth(u)
        }
        shade = 1f - apart
        val c = cos(turn); val s = sin(turn)
        for (i in 0..2) {
            val b = bands[i]
            val reach = 1f + APART * apart / CENTRE
            val x = HOME[2 * i] * reach; val y = HOME[2 * i + 1] * reach
            circles[4 * i] = x * c - y * s
            circles[4 * i + 1] = x * s + y * c
            circles[4 * i + 2] = RADIUS * (1f + SWELL * b.swell)
            circles[4 * i + 3] = max(b.light, max(0.85f * apart, landing)).coerceIn(0f, 1f)
        }
    }

    private class Band(
        val weight: Float,
        /** How far over its average is a full hit. */
        val full: Float,
        val decay: Float,
    ) {
        private var average = 0f
        /** Its loudest of late, weighted, to compare with the others'. */
        var recent = 0f
            private set
        private var hit = 0f
        var swell = 0f
            private set
        var light = REST
            private set

        fun hear(level: Float, dt: Float) {
            if (average == 0f) average = level
            val over = ((level / average.coerceAtLeast(1e-4f) - 1.08f) / full).coerceIn(0f, 1f)
            hit = max(hit, over)
            average = ease(average, level, dt, 2f)
            recent = max(level * weight, recent * exp(-dt / 1.5f))
        }

        fun move(dt: Float, most: Float, alive: Float) {
            // Against the others too: next to a real bass line, the rumble in a quiet intro is nothing.
            val present = if (most < SILENCE) 0f else smooth((recent / most - 0.08f) / 0.35f)
            val now = hit * present * alive
            hit = (hit - dt * decay).coerceAtLeast(0f)
            swell = ease(swell, now, dt, 0.04f)
            // Light swells rather than strobes: it's a big white middle, and some people are sensitive to flashing.
            val lit = REST + ((DARK + (1f - DARK) * present * (0.3f + 0.7f * now)) - REST) * alive
            light = ease(light, lit, dt, if (lit > light) 0.06f else 0.22f)
        }
    }

    companion object {
        /** The logo's own measures: its circles, and how far their centres are from the white middle. */
        const val RADIUS = 231.4f
        const val CENTRE = 173.6f
        private val HOME = floatArrayOf(-150.3f, -86.8f, 150.3f, -86.8f, 0f, CENTRE)
        /** Nothing it draws is further than this from the middle. */
        const val REACH = 700f

        /** Each circle's light in silence, and with music playing but nothing in its band. */
        const val REST = 0.6f
        const val DARK = 0.3f
        private const val SWELL = 0.16f
        /** How much further out they fly in a drop. */
        private const val APART = 150f
        const val DROP_S = 1.8f
        private const val LANDING_S = 0.9f
        /** Drops are only special if they're rare. */
        private const val REST_S = 15f
        private const val SETTLE_S = 4f
        private const val DROP_RATIO = 1.6f
        private const val SILENCE = 1e-3f

        private const val BASS_HZ = 150f
        private const val MID_FROM_HZ = 250f
        private const val MID_TO_HZ = 2_500f
        private const val TREBLE_HZ = 4_000f

        /** A one-pole low-pass's step for a cut-off of [hz]: the same sound whatever the file's sample rate. */
        fun pole(hz: Float, rate: Int): Float = 1f - exp(-2f * PI.toFloat() * hz / rate)

        private fun ease(from: Float, to: Float, dt: Float, over: Float) = to + (from - to) * exp(-dt / over)
        private fun smooth(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3f - 2f * t) }
    }
}
