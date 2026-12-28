package eu.bradshaw.seidr.ui.wrapped

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import eu.bradshaw.seidr.data.WrappedRules
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.components.Cover
import eu.bradshaw.seidr.ui.theme.ArtScheme
import eu.bradshaw.seidr.ui.theme.lchToArgb
import eu.bradshaw.seidr.ui.theme.vividDarkScheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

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

/** A Wrapped! playlist's page: that year's own colours, whatever the app's theme. */
fun wrappedLook(year: Int): ArtScheme = with(WrappedYear.of(year)) {
    // The usual dark scheme sits on a darker page than this, so everything that lies on it goes up a little.
    fun tone(l: Double, chroma: Double = 34.0) = Color(lchToArgb(l, chroma, groundHue))
    val scheme = vividDarkScheme(hue = accentHue, secondaryHue = groundHue, neutralHue = groundHue, neutralChroma = 24.0).copy(
        primary = loud, onPrimary = ink, surfaceTint = loud, secondaryContainer = tone(42.0),
        background = ground, surface = ground, onBackground = WrappedColours.Cream, onSurface = WrappedColours.Cream, onSurfaceVariant = tone(84.0, 18.0),
        surfaceContainerLowest = tone(18.0), surfaceContainerLow = tone(22.0), surfaceContainer = tone(28.0),
        surfaceContainerHigh = tone(32.0), surfaceContainerHighest = tone(36.0), surfaceBright = tone(38.0), surfaceVariant = tone(40.0), outlineVariant = tone(44.0),
    )
    ArtScheme(scheme, ground)
}

/** Behind that page: the story's ribbons and confetti, faint enough to read a track list over. */
@Composable
fun WrappedPageBackdrop(year: Int, modifier: Modifier) {
    val look = WrappedYear.of(year)
    CompositionLocalProvider(LocalWrappedYear provides look) {
        // A layer of its own, so a frame redraws this and not the page.
        WrappedBackdrop(WrappedScene.CROSSED, modifier.graphicsLayer(), seconds = rememberWrappedClock(),
            over = remember(look) { Brush.verticalGradient(listOf(look.ground.copy(alpha = 0.68f), look.ground.copy(alpha = 0.76f))) })
    }
}

/** A playlist's cover in a list: the moving one for the user's own Wrapped!s and their folder, else its picture. */
@Composable
fun PlaylistCover(id: String, coverArt: String?, modifier: Modifier, size: Int = 300) {
    val wrapped by LocalActions.current.graph.library.wrapped.collectAsStateWithLifecycle()
    val year = if (id == WrappedRules.FOLDER) WrappedYear.NONE else wrapped.find { it.id == id }?.year
    if (year != null) WrappedCover(year, modifier) else Cover(coverArt, modifier, size = size)
}

/**
 * A Wrapped! playlist's cover, drawn: ribbons, confetti, a waveform and [year],
 * all gently moving, as [WrappedYear] has them. It's laid out on a 600-unit square and scaled to fit.
 * [ground] off leaves out the background, to sit straight on the page: then
 * whatever would run off the edge fades away instead, up to [spill] units
 * beyond the square.
 */
@Composable
fun WrappedCover(year: Int, modifier: Modifier, ground: Boolean = true, spill: Float = 30f) {
    val t = rememberWrappedClock()
    val measurer = rememberTextMeasurer()
    val painter = remember(measurer, year, ground, spill) { CoverPainter(WrappedYear.of(year), measurer, if (ground) null else spill) }
    Box(modifier) {
        Canvas(Modifier.fillMaxSize().graphicsLayer()) { with(painter) { paint(t()) } }
    }
}

/** [year]'s cover as a still JPEG, for apps that can only show a picture. Off the main thread. */
fun wrappedPicture(context: Context, year: Int): ByteArray {
    val picture = ImageBitmap(STILL_SIDE, STILL_SIDE)
    val measurer = TextMeasurer(createFontFamilyResolver(context), Density(1f), LayoutDirection.Ltr)
    val painter = CoverPainter(WrappedYear.of(year), measurer, null)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(picture), Size(STILL_SIDE.toFloat(), STILL_SIDE.toFloat())) {
        with(painter) { paint(0f) }
    }
    return ByteArrayOutputStream().also { picture.asAndroidBitmap().compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
}

private const val STILL_SIDE = 1000
private const val SIDE = WrappedYear.SIDE.toFloat()

/** Draws [look]'s cover. [spill]: with no ground, fading out up to this far beyond the square; null draws the ground. */
private class CoverPainter(private val look: WrappedYear, measurer: TextMeasurer, private val spill: Float?) {
    private val words = listOfNotNull("Wrapped!", "${look.year}".takeIf { look.year != WrappedYear.NONE }).mapIndexed { i, s ->
        measurer.measure(s, TextStyle(look.lettering[i], 100.sp, FontWeight.Black), density = Density(1f))
    }
    private val wave = waveBrush(look, 0f, SIDE, spill ?: 0f)
    private val piece = look.confetti.path()
    private val path = Path()

    fun DrawScope.paint(t: Float) {
        scale(size.minDimension / SIDE, Offset.Zero) {
            if (spill != null) contents(t)
            else clipRect(0f, 0f, SIDE, SIDE) {
                drawRect(look.ground, size = Size(SIDE, SIDE))
                contents(t)
            }
        }
    }

    private fun DrawScope.contents(t: Float) {
        wave(look, -(spill ?: 0f), SIDE + (spill ?: 0f), 318f, 120f, 1f, t, wave, path)
        look.ribbons.forEachIndexed { i, r -> ribbon(r, i, t) }
        for (f in look.flakes) flake(f, t)
        word(words[0], 120f, 486f)
        words.getOrNull(1)?.let { word(it, 466f, 262f) }
    }

    /** Swaying a little about where it lies, each in its own time. */
    private fun DrawScope.ribbon(r: CoverRibbon, i: Int, t: Float) {
        // With no edge to cut it off it ends there itself: further out at the sides, as above and below are the page's bar and title.
        val (from, to) = if (spill == null) 0f to 1f else inside(r, minOf(spill, 60f)) ?: return
        val full = r.b - r.a
        val along = full / full.getDistance()
        val across = Offset(-along.y, along.x)
        val sway = 0.55f + (i % 4) * 0.12f
        val a = r.a + full * from + across * (5f * sin(t * sway + i * 1.9f))
        val b = r.a + full * to + across * (7f * sin(t * sway * 1.2f + i * 2.6f + 1f))
        val last = r.colours.lastIndex
        val brush = if (from > 0f || to < 1f) Brush.linearGradient(
            *Array(r.colours.size) { k ->
                val at = k / last.toFloat()
                val alpha = minOf(if (from > 0f) at / 0.4f else 1f, if (to < 1f) (1f - at) / 0.4f else 1f, 1f)
                at to r.colours[k].copy(alpha = alpha)
            }, start = a, end = b,
        ) else Brush.linearGradient(r.colours, a, b)
        ribbon(a, b, r.width, r.tail && to == 1f, brush, path)
    }

    /** The part of [r]'s length within the square, or [beyond] its sides. Null if it hardly shows. */
    private fun inside(r: CoverRibbon, beyond: Float): Pair<Float, Float>? {
        var from = 0f
        var to = 1f
        fun cut(at: Float, by: Float, low: Float, high: Float) {
            if (by == 0f) { if (at !in low..high) to = -1f; return }
            val p = (low - at) / by
            val q = (high - at) / by
            from = maxOf(from, minOf(p, q))
            to = minOf(to, maxOf(p, q))
        }
        val d = r.b - r.a
        cut(r.a.x, d.x, -beyond, SIDE + beyond)
        cut(r.a.y, d.y, 0f, SIDE)
        return if ((to - from) * d.getDistance() < r.width / 2) null else from to to
    }

    private fun DrawScope.flake(f: CoverFlake, t: Float) {
        val y = (f.y + 30f + t * f.fall) % (SIDE + 60f) - 30f
        // In and out gently at the top and bottom, for when there's no edge to hide it.
        val alpha = (minOf(y, SIDE - y) / 40f).coerceIn(0f, 1f)
        piece(piece, Offset(f.x, y), f.size, f.turn + t * f.spin, 0.45f + 0.55f * abs(cos(t * f.spin * 1.3f + f.turn)), f.colour, alpha)
    }

    /** [text] centred on [y], [width] across whatever the font. */
    private fun DrawScope.word(text: TextLayoutResult, y: Float, width: Float) {
        val s = width / text.size.width
        translate(SIDE / 2 - width / 2, y - text.size.height * s / 2) { scale(s, Offset.Zero) { drawText(text) } }
    }
}
