package eu.bradshaw.seidr.ui.wrapped

import android.animation.ValueAnimator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.components.Cover
import eu.bradshaw.seidr.ui.theme.ArtScheme
import eu.bradshaw.seidr.ui.theme.vividDarkScheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Whether something covers the screens (Now Playing, a story): what moves on them can stop. */
val LocalCovered = staticCompositionLocalOf { { false } }

/** Rest between frames, then wait for the screen's next: 60 a second, on a 120 Hz screen too. */
private const val REST_MS = 10L

/** Seconds, running only while they can be seen; still if animations are off (battery saver turns them off too). Read it while drawing. */
@Composable
internal fun rememberWrappedClock(): () -> Float {
    val seconds = remember { mutableFloatStateOf(0f) }
    val covered = LocalCovered.current
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle, covered) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!ValueAnimator.areAnimatorsEnabled()) return@repeatOnLifecycle
            snapshotFlow { covered() }.collectLatest { hidden ->
                var last = 0L
                while (!hidden) {
                    delay(REST_MS)
                    withFrameNanos { now ->
                        if (last != 0L) seconds.floatValue += ((now - last) / 1e9f).coerceAtMost(0.1f)
                        last = now
                    }
                }
            }
        }
    }
    return remember { { seconds.floatValue } }
}

/** A Wrapped! playlist's page: the story's own colours, whatever the app's theme. */
val WrappedLook: ArtScheme = with(WrappedColours) {
    // Yellow controls on the night's violet.
    val scheme = vividDarkScheme(hue = 85.0, secondaryHue = 295.0, neutralHue = 295.0, neutralChroma = 24.0).copy(
        primary = Yellow, onPrimary = Night, surfaceTint = Yellow,
        background = Night, surface = Night, onBackground = Cream, onSurface = Cream,
    )
    ArtScheme(scheme, Night)
}

/** Behind that page: the story's ribbons and confetti, faint enough to read a track list over. */
@Composable
fun WrappedPageBackdrop(modifier: Modifier) {
    // A layer of its own, so a frame redraws this and not the page.
    WrappedBackdrop(WrappedScene.CROSSED, modifier.graphicsLayer(), seconds = rememberWrappedClock(),
        over = remember { Brush.verticalGradient(listOf(WrappedColours.Night.copy(alpha = 0.68f), WrappedColours.Night.copy(alpha = 0.76f))) })
}

/** A playlist's cover in a list: the moving one for the user's own Wrapped!s, else its picture. */
@Composable
fun PlaylistCover(id: String, coverArt: String?, modifier: Modifier, size: Int = 300) {
    val wrapped by LocalActions.current.graph.library.wrapped.collectAsStateWithLifecycle()
    val year = wrapped.find { it.id == id }?.year
    if (year != null) WrappedCover(year, modifier) else Cover(coverArt, modifier, size = size)
}

/**
 * A Wrapped! playlist's cover, drawn: ribbons, confetti, a waveform and [year],
 * all gently moving. It's laid out on a 600-unit square and scaled to fit.
 * [ground] off leaves out the background, to sit straight on the page: then
 * whatever would run off the edge fades away instead, up to [spill] units
 * beyond the square.
 */
@Composable
fun WrappedCover(year: Int, modifier: Modifier, ground: Boolean = true, spill: Float = 30f) {
    val t = rememberWrappedClock()
    val measurer = rememberTextMeasurer()
    val words = remember(measurer, year) {
        listOf("Wrapped!", "$year").map {
            measurer.measure(it, TextStyle(WrappedColours.Cream, 100.sp, FontWeight.Black), density = Density(1f))
        }
    }
    val path = remember { Path() }
    Box(modifier) {
        Canvas(Modifier.fillMaxSize().graphicsLayer()) {
            if (ground) drawRect(WrappedColours.Night)
            val now = t()
            scale(size.minDimension / SIDE, Offset.Zero) {
                wave(now, if (ground) 0f else spill)
                coverRibbons.forEachIndexed { i, r -> ribbon(r, i, now, !ground, minOf(spill, 60f), path) }
                for (f in coverFlakes) flake(f, now, path)
                word(words[0], 120f, 486f)
                word(words[1], 466f, 262f)
            }
        }
    }
}

private const val SIDE = 600f

/** [offA] and [offB]: that end runs off the square. */
private class CoverRibbon(val a: Offset, val b: Offset, val width: Float, val from: Color, val to: Color,
    val offA: Boolean = false, val offB: Boolean = false, val tail: Boolean = !offB)

/** Back to front, and clear of the words. */
private val coverRibbons = with(WrappedColours) {
    listOf(
        CoverRibbon(Offset(112f, 505f), Offset(112f, 222f), 40f, Blue, Blue, tail = false),
        CoverRibbon(Offset(0f, 187f), Offset(118f, 305f), 44f, Sky, Blue, offA = true),
        CoverRibbon(Offset(410f, 222f), Offset(566f, 350f), 38f, Blue, Blue),
        CoverRibbon(Offset(0f, 406f), Offset(272f, 232f), 46f, Blue, Sky, offA = true),
        CoverRibbon(Offset(0f, 505f), Offset(112f, 394f), 46f, Yellow, Orange, offA = true, tail = false),
        CoverRibbon(Offset(352f, 212f), Offset(508f, 428f), 44f, Pink, Orange, tail = false),
        CoverRibbon(Offset(34f, 440f), Offset(398f, 250f), 48f, Pink, Orange),
        CoverRibbon(Offset(600f, 176f), Offset(440f, 240f), 44f, Orange, Yellow, offA = true),
        CoverRibbon(Offset(88f, 508f), Offset(177f, 600f), 44f, Pink, Pink, offB = true),
        CoverRibbon(Offset(312f, 600f), Offset(600f, 480f), 46f, Orange, Yellow, offA = true, offB = true),
        CoverRibbon(Offset(542f, 388f), Offset(468f, 600f), 46f, Sky, Blue, offB = true),
        CoverRibbon(Offset(440f, 0f), Offset(296f, 46f), 36f, Orange, Orange, offA = true),
        CoverRibbon(Offset(480f, 0f), Offset(508f, 58f), 40f, Pink, Pink, offA = true, tail = false),
        CoverRibbon(Offset(574f, 0f), Offset(520f, 58f), 38f, Sky, Blue, offA = true),
    )
}

private class CoverFlake(val x: Float, val y: Float, val size: Float, val colour: Color, val fall: Float, val spin: Float, val turn: Float)

private val coverFlakes = Random(26).let { r ->
    List(28) {
        CoverFlake(r.nextFloat() * SIDE, r.nextFloat(), 8f + r.nextFloat() * 14f, WrappedColours.Bright[it % 4],
            8f + r.nextFloat() * 14f, (0.3f + r.nextFloat() * 0.8f) * if (it % 2 == 0) 1 else -1, r.nextFloat() * 2 * PI.toFloat())
    }
}

/** Off the left or right: above and below are the page's bar and title, so nothing reaches further that way. */
private fun sideways(p: Offset) = p.x == 0f || p.x == SIDE

/** Swaying a little about where it lies, each in its own time. An end that runs off goes [beyond] further, [fading] or not. */
private fun DrawScope.ribbon(r: CoverRibbon, i: Int, t: Float, fading: Boolean, beyond: Float, path: Path) {
    val full = r.b - r.a
    val along = full / full.getDistance()
    val across = Offset(-along.y, along.x)
    val sway = 0.55f + (i % 4) * 0.12f
    // On its own ground the edge cuts it off, so it goes past in every direction.
    fun past(off: Boolean, p: Offset) = if (off && (!fading || sideways(p))) beyond else 0f
    val a = r.a + across * (5f * sin(t * sway + i * 1.9f)) - along * past(r.offA, r.a)
    val b = r.b + across * (7f * sin(t * sway * 1.2f + i * 2.6f + 1f)) + along * past(r.offB, r.b)
    val brush = if (fading && (r.offA || r.offB)) Brush.linearGradient(
        0f to if (r.offA) r.from.copy(alpha = 0f) else r.from,
        0.4f to lerp(r.from, r.to, 0.4f),
        0.6f to lerp(r.from, r.to, 0.6f),
        1f to if (r.offB) r.to.copy(alpha = 0f) else r.to,
        start = a, end = b,
    ) else Brush.linearGradient(listOf(r.from, r.to), a, b)
    ribbon(a, b, r.width, r.tail, brush, path)
}

private fun DrawScope.flake(f: CoverFlake, t: Float, path: Path) {
    val h = SIDE + 60f
    val y = (f.y * h + t * f.fall) % h - 30f
    // In and out gently at the top and bottom, for when there's no edge to hide it.
    val alpha = (minOf(y, SIDE - y) / 40f).coerceIn(0f, 1f)
    triangle(Offset(f.x, y), f.size, f.turn + t * f.spin, 0.45f + 0.55f * abs(cos(t * f.spin * 1.3f + f.turn)), f.colour, alpha, path)
}

/** Pink to yellow through the middle, beating; [spill] beyond each side and fading there. */
private fun DrawScope.wave(t: Float, spill: Float) {
    val step = 11.8f
    val out = (spill / step).toInt()
    for (i in -out..(SIDE / step).toInt() + out) {
        val x = i * step
        val swell = 0.3f + 0.7f * abs(sin(i * 0.31f) * cos(i * 0.11f + 1f))
        val beat = 0.7f + 0.3f * sin(t * 3.1f + i * 0.9f)
        val h = (120f * swell * beat).coerceAtLeast(6f)
        val beyond = maxOf(-x, x - SIDE)
        val alpha = if (beyond <= 0f || spill == 0f) 1f else (1f - beyond / spill).coerceIn(0f, 1f)
        drawRoundRect(waveColour((x / SIDE).coerceIn(0f, 1f)), Offset(x - 3f, 318f - h / 2), Size(6f, h), CornerRadius(3f), alpha = alpha)
    }
}

/** [text] centred on [y], [width] across whatever the font. */
private fun DrawScope.word(text: TextLayoutResult, y: Float, width: Float) {
    val s = width / text.size.width
    translate(SIDE / 2 - width / 2, y - text.size.height * s / 2) { scale(s, Offset.Zero) { drawText(text) } }
}
