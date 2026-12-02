package eu.bradshaw.seidr.ui.wrapped

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.bradshaw.seidr.data.WrappedPage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** Wrapped!'s own colours, whatever the app's theme. */
internal object WrappedColours {
    val Night = Color(0xFF1B1547)
    val Violet = Color(0xFF2C2170)
    val Cream = Color(0xFFF8F1E1)
    val Pink = Color(0xFFFF3D9A)
    val Orange = Color(0xFFFF6F2C)
    val Yellow = Color(0xFFFFC61A)
    val Sky = Color(0xFF1FA2FF)
    val Blue = Color(0xFF2350E0)
    val Bright = listOf(Yellow, Pink, Sky, Orange)
}

/** Out fast, in gently. [t] is clamped to 0..1. */
internal fun easeOut(t: Float): Float = t.coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }

/**
 * One strip of ribbon, unrolling from [from] to [to]: dp from the corner at
 * ([cx], [cy]) (0 or 1 each), so a scene keeps its shape on any window.
 */
internal class Strip(
    val cx: Int, val cy: Int, val from: Offset, val to: Offset, val width: Float,
    val a: Color, val b: Color, val delay: Float = 0f, val tail: Boolean = true,
)

/** What's drawn behind a page or card: its ribbons, and where its waveform runs (a share of the height) if it has one. */
internal enum class WrappedScene(
    private val ribbons: () -> List<Strip> = { emptyList() },
    val wave: Float? = null,
    val ground: Color = WrappedColours.Night,
    /** The part confetti falls in, as shares of the size. */
    val confettiTo: Offset = Offset(1f, 1f),
    /** Confetti goes faint in the middle, where the words are. */
    val clearMiddle: Boolean = true,
) {
    INTRO({ crossed }, wave = 0.7f),
    MINUTES({ cornered }, wave = 0.76f),
    /** The same two, without the waveform. */
    CROSSED({ crossed }),
    CORNERED({ cornered }),
    HUNG({ hung }),
    CONFETTI,
    /** The shared card: round the photo, clear of the words. */
    CARD({ card }, ground = WrappedColours.Violet, confettiTo = Offset(1f, 0.5f), clearMiddle = false),
    CARD_WIDE({ cardWide }, ground = WrappedColours.Violet, confettiTo = Offset(0.36f, 0.75f), clearMiddle = false);

    val strips: List<Strip> by lazy { ribbons() }

    companion object {
        /** Ribbons come from a different corner each time, and stay off the lists that run down a page's left. */
        fun of(page: WrappedPage) = when (page) {
            WrappedPage.INTRO -> INTRO
            WrappedPage.MINUTES -> MINUTES
            WrappedPage.MONTHS, WrappedPage.ARTISTS -> HUNG
            WrappedPage.GENRES, WrappedPage.SONGS -> CROSSED
            WrappedPage.ALBUM, WrappedPage.TOP_SONG -> CORNERED
            WrappedPage.SUMMARY -> CONFETTI
        }
    }
}

private val crossed = with(WrappedColours) {
    listOf(
        Strip(0, 1, Offset(-30f, -40f), Offset(120f, -170f), 44f, Blue, Blue, tail = false),
        Strip(0, 1, Offset(-40f, -190f), Offset(150f, -20f), 40f, Sky, Blue, 0.15f),
        Strip(1, 1, Offset(40f, -150f), Offset(-190f, -30f), 46f, Pink, Orange, 0.3f),
        Strip(1, 0, Offset(40f, 20f), Offset(-120f, 110f), 38f, Yellow, Orange, 0.2f),
    )
}

private val cornered = with(WrappedColours) {
    listOf(
        Strip(1, 0, Offset(20f, -30f), Offset(-110f, 130f), 44f, Sky, Blue),
        Strip(1, 0, Offset(40f, 150f), Offset(-170f, 70f), 34f, Pink, Pink, 0.2f),
        Strip(0, 1, Offset(-30f, -90f), Offset(170f, -24f), 48f, Yellow, Orange, 0.1f),
        Strip(0, 1, Offset(20f, 40f), Offset(70f, -150f), 36f, Blue, Sky, 0.3f),
    )
}

private val hung = with(WrappedColours) {
    listOf(
        Strip(0, 0, Offset(-40f, 130f), Offset(130f, 64f), 40f, Orange, Pink),
        Strip(0, 0, Offset(60f, -30f), Offset(20f, 170f), 34f, Yellow, Yellow, 0.2f),
        Strip(1, 1, Offset(30f, -50f), Offset(-150f, -130f), 46f, Blue, Sky, 0.1f),
        Strip(1, 1, Offset(-40f, 40f), Offset(-90f, -160f), 36f, Pink, Orange, 0.3f),
    )
}

private val card = with(WrappedColours) {
    listOf(
        Strip(0, 0, Offset(262f, -30f), Offset(318f, 104f), 34f, Yellow, Orange),
        Strip(0, 0, Offset(-30f, 190f), Offset(170f, 292f), 34f, Blue, Sky, tail = false),
        Strip(0, 0, Offset(180f, 270f), Offset(22f, 300f), 30f, Yellow, Yellow),
        Strip(0, 0, Offset(400f, 130f), Offset(180f, 230f), 38f, Pink, Orange, tail = false),
        Strip(0, 0, Offset(180f, 220f), Offset(336f, 296f), 34f, Blue, Sky),
    )
}

private val cardWide = with(WrappedColours) {
    listOf(
        Strip(0, 0, Offset(560f, -30f), Offset(632f, 70f), 30f, Yellow, Orange),
        Strip(0, 0, Offset(-30f, 130f), Offset(110f, 220f), 30f, Blue, Sky, tail = false),
        Strip(0, 0, Offset(110f, 190f), Offset(238f, 128f), 34f, Orange, Pink),
        Strip(0, 0, Offset(110f, 220f), Offset(234f, 276f), 30f, Blue, Sky),
    )
}

private class Flake(val x: Float, val y: Float, val size: Float, val colour: Color, val fall: Float, val spin: Float, val turn: Float)

private fun flakes(seed: Int, count: Int): List<Flake> = Random(seed).let { r ->
    List(count) {
        Flake(r.nextFloat(), r.nextFloat(), 5f + r.nextFloat() * 8f, WrappedColours.Bright[r.nextInt(4)],
            6f + r.nextFloat() * 16f, 0.4f + r.nextFloat() * 1.2f, r.nextFloat() * 2 * PI.toFloat())
    }
}

/**
 * [scene]'s ribbons, confetti and waveform. [unrolled] is how far the ribbons
 * have come in (0..1) and [seconds] keeps the rest moving; both are read
 * while drawing, so a frame costs no recomposition. [over] goes on top of it all, to fade it.
 */
@Composable
internal fun WrappedBackdrop(scene: WrappedScene, modifier: Modifier, confetti: Int = 24, unrolled: () -> Float = { 1f }, seconds: () -> Float = { 0f }, over: Brush? = null) {
    val falling = remember(scene, confetti) { flakes(scene.ordinal + 11, confetti) }
    val path = remember { Path() }
    Canvas(modifier) {
        drawRect(scene.ground)
        val t = seconds()
        val shown = unrolled()
        scene.wave?.let { waveform((if (size.width > size.height * 1.2f) WIDE_WAVE else it) * size.height, t, easeOut(shown)) }
        for (s in scene.strips) {
            // The longest delay still finishes as `shown` reaches 1.
            val p = easeOut(shown * 1.3f - s.delay)
            if (p > 0f) strip(s, p, path)
        }
        for (f in falling) flake(scene, f, t, shown, path)
        if (over != null) drawRect(over)
    }
}

private fun DrawScope.strip(s: Strip, p: Float, path: Path) {
    val corner = Offset(s.cx * size.width, s.cy * size.height)
    val a = corner + s.from * density
    val full = corner + s.to * density
    ribbon(a, lerp(a, full, p), s.width * density, s.tail, Brush.linearGradient(listOf(s.a, s.b), a, full), path)
}

/** A strip of ribbon from [a] to [b], with a notch cut in that end for a [tail]. */
internal fun DrawScope.ribbon(a: Offset, b: Offset, width: Float, tail: Boolean, brush: Brush, path: Path) {
    val d = (b - a) / hypot(b.x - a.x, b.y - a.y).coerceAtLeast(0.01f)
    val n = Offset(-d.y, d.x) * (width / 2)
    path.rewind()
    path.moveTo(a.x - n.x, a.y - n.y)
    path.lineTo(b.x - n.x, b.y - n.y)
    if (tail) (b - d * (width * 0.4f)).let { path.lineTo(it.x, it.y) }
    path.lineTo(b.x + n.x, b.y + n.y)
    path.lineTo(a.x + n.x, a.y + n.y)
    path.close()
    drawPath(path, brush)
}

private fun DrawScope.flake(scene: WrappedScene, f: Flake, t: Float, shown: Float, path: Path) {
    val h = size.height * scene.confettiTo.y + 40 * density
    val y = (f.y * h + t * f.fall * density) % h - 20 * density
    val c = Offset(f.x * size.width * scene.confettiTo.x, y)
    val r = f.size * density * shown.coerceIn(0f, 1f)
    val angle = f.turn + t * f.spin
    // Tumbling: one axis narrows and widens as it turns over.
    val flip = 0.35f + 0.65f * abs(cos(t * f.spin * 1.7f + f.turn))
    // 0 in the middle, 1 by the edges.
    val out = maxOf(abs(c.x / size.width - 0.5f) / 0.5f, abs(y / size.height - 0.5f) / 0.5f)
    triangle(c, r, angle, flip, f.colour, if (scene.clearMiddle) 0.15f + 0.85f * ((out - 0.6f) / 0.3f).coerceIn(0f, 1f) else 1f, path)
}

/** A piece of confetti, [r] from its middle [c] to its corners, narrowed by [flip]. */
internal fun DrawScope.triangle(c: Offset, r: Float, angle: Float, flip: Float, colour: Color, alpha: Float, path: Path) {
    path.rewind()
    repeat(3) { i ->
        val a = angle + i * 2.0943952f
        val x = c.x + cos(a) * r * flip
        val y = c.y + sin(a) * r
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    drawPath(path, colour, alpha = alpha)
}

/** The waveform's colour [at] (0..1) along it. */
internal fun waveColour(at: Float): Color =
    if (at < 0.5f) androidx.compose.ui.graphics.lerp(WrappedColours.Pink, WrappedColours.Orange, at * 2)
    else androidx.compose.ui.graphics.lerp(WrappedColours.Orange, WrappedColours.Yellow, at * 2 - 1)

private fun DrawScope.waveform(y: Float, t: Float, shown: Float) {
    val step = 11 * density
    val w = 5 * density
    val count = (size.width / step).toInt() + 1
    for (i in 0 until count) {
        val x = i * step
        val swell = 0.35f + 0.65f * abs(sin(i * 0.37f) * cos(i * 0.13f + 1f))
        val beat = 0.65f + 0.35f * sin(t * 3.1f + i * 0.9f)
        val h = (70 * density * swell * beat * shown).coerceAtLeast(w)
        drawRoundRect(waveColour(i / count.toFloat()), Offset(x, y - h / 2), Size(w, h), CornerRadius(w / 2))
    }
}

/** The waveform's height in a window wider than it's tall, where the words come further down. */
private const val WIDE_WAVE = 0.86f

/** A ribbon end: a notch cut out of the right side. Behind a top genre's name. */
internal object RibbonShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val notch = with(density) { 12.dp.toPx() }
        val rtl = layoutDirection == LayoutDirection.Rtl
        fun x(v: Float) = if (rtl) size.width - v else v
        return Outline.Generic(Path().apply {
            moveTo(x(0f), 0f)
            lineTo(x(size.width), 0f)
            lineTo(x(size.width - notch), size.height / 2)
            lineTo(x(size.width), size.height)
            lineTo(x(0f), size.height)
            close()
        })
    }
}
