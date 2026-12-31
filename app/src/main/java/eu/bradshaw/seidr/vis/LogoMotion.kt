package eu.bradshaw.seidr.vis

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How luke255's logo moves: its red, green and blue circles are the music's
 * bass, mids and treble (lowest to highest, in light as in sound, until a drop). A band's
 * level swells and brightens its own circle, which stays where it is. They're
 * plain meters, the same for every song: nothing adapts, so a circle whose band
 * isn't there is still. When a quiet passage breaks into a loud one ([dropping]) the three fly
 * apart, go once round each other and slam back together, each now with the band of the
 * one before it, clockwise. In silence it's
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
    val dropping get() = drop >= 0f

    private val bands = arrayOf(
        // In dB, from thirty songs of all sorts: each starts to move a little under its band's usual
        // level, and is full at its loudest twentieth. (There's far less of the higher sounds.)
        Band(from = -27f, to = -10f),
        Band(from = -27f, to = -14f),
        Band(from = -42f, to = -27f),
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
    /** How many drops there have been, of three: circle i has band i less this. */
    private var turns = 0
    /** The white it lands in, fading. */
    private var landing = 0f

    init { place() }

    /** Moves on by [dt] seconds, in which [frames] stereo frames of [pcm] at [rate] Hz became audible. */
    fun step(pcm: FloatArray, frames: Int, rate: Int, dt: Float) {
        if (frames > 0 && rate > 0) listen(pcm, frames, rate, frames / rate.toFloat())
        for (b in bands) b.move(dt)
        landing = (landing - dt / LANDING_S).coerceAtLeast(0f)
        if (dropping) {
            drop += dt
            if (drop >= DROP_S) {
                drop = -1f
                landing = 1f
                turns = (turns + 1) % 3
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
        bands[0].level = sqrt(bass / frames)
        bands[1].level = sqrt(mids / frames)
        bands[2].level = sqrt(treble / frames)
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
        // How far each circle has gone over to its next band.
        var over = 0f
        if (dropping) {
            val u = (drop / DROP_S).coerceIn(0f, 1f)
            // Out in a burst, round, and back faster and faster.
            val back = ((u - 0.6f) / 0.4f).coerceIn(0f, 1f)
            apart = smooth(u / 0.3f) * (1f - back * back * back)
            turn = 2f * PI.toFloat() * smooth(u)
            over = smooth(u)
        }
        shade = 1f - apart
        val c = cos(turn); val s = sin(turn)
        for (i in 0..2) {
            val now = bands[(i + 3 - turns) % 3]
            val next = bands[(i + 2 - turns) % 3]
            val swell = now.swell + (next.swell - now.swell) * over
            val reach = 1f + APART * apart / CENTRE
            val x = HOME[2 * i] * reach; val y = HOME[2 * i + 1] * reach
            circles[4 * i] = x * c - y * s
            circles[4 * i + 1] = x * s + y * c
            circles[4 * i + 2] = RADIUS * (1f + SWELL * swell)
            // It goes with the size, eased the same: it swells rather than strobes, as some people are sensitive to flashing.
            circles[4 * i + 3] = max(REST + (1f - REST) * swell, max(0.85f * apart, landing)).coerceIn(0f, 1f)
        }
    }

    /** One circle's meter: still up to [from] dB, full at [to]. */
    private class Band(val from: Float, val to: Float) {
        /** How loud its band is now (RMS). */
        var level = 0f
        var swell = 0f
            private set

        fun move(dt: Float) {
            val db = 20f * log10(level.coerceAtLeast(1e-6f))
            val up = ((db - from) / (to - from)).coerceIn(0f, 1f)
            // Curved, so the loud moments stand out from the ordinary ones.
            val now = up * sqrt(up)
            swell = ease(swell, now, dt, if (now > swell) 0.05f else 0.22f)
        }
    }

    companion object {
        /** The logo's own measures: its circles, and how far their centres are from the white middle. */
        const val RADIUS = 231.4f
        const val CENTRE = 173.6f
        private val HOME = floatArrayOf(-150.3f, -86.8f, 150.3f, -86.8f, 0f, CENTRE)
        /** Nothing it draws is further than this from the middle. */
        const val REACH = 700f

        /** Each circle's light with nothing in its band. */
        const val REST = 0.55f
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
