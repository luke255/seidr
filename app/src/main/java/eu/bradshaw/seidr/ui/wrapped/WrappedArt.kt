package eu.bradshaw.seidr.ui.wrapped

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.bradshaw.seidr.data.WrappedPage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** The one colour every year shares; the rest are [WrappedYear]'s. */
internal object WrappedColours {
    val Cream = Color(0xFFF8F1E1)
}

/** Out fast, in gently. [t] is clamped to 0..1. */
internal fun easeOut(t: Float): Float = t.coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }

/**
 * One strip of ribbon, unrolling from [from] to [to]: dp from the corner at
 * ([cx], [cy]) (0 or 1 each), so a scene keeps its shape on any window.
 */
internal class Strip(
    val cx: Int, val cy: Int, val from: Offset, val to: Offset, val width: Float,
    a: Accent, b: Accent, val delay: Float = 0f, val tail: Boolean = true,
) {
    val colours = a.blend(b)
}

/** What's drawn behind a page or card: its ribbons, and where its waveform runs (a share of the height) if it has one. */
internal enum class WrappedScene(
    val ribbons: (WrappedYear) -> List<Strip> = { emptyList() },
    val wave: Float? = null,
    /** The part confetti falls in, as shares of the size. */
    val confettiTo: Offset = Offset(1f, 1f),
    /** Confetti goes faint in the middle, where the words are. */
    val clearMiddle: Boolean = true,
    val onCard: Boolean = false,
) {
    INTRO(::crossed, wave = 0.7f),
    MINUTES(::cornered, wave = 0.76f),
    /** The same two, without the waveform. */
    CROSSED(::crossed),
    CORNERED(::cornered),
    HUNG(::hung),
    CONFETTI,
    /** The shared card: round the photo, clear of the words. */
    CARD(::card, confettiTo = Offset(1f, 0.5f), clearMiddle = false, onCard = true),
    CARD_WIDE(::cardWide, confettiTo = Offset(0.36f, 0.75f), clearMiddle = false, onCard = true);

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

private fun crossed(look: WrappedYear) = with(look) {
    listOf(
        Strip(0, 1, Offset(-30f, -40f), Offset(120f, -170f), 44f, blue, blue, tail = false),
        Strip(0, 1, Offset(-40f, -190f), Offset(150f, -20f), 40f, sky, blue, 0.15f),
        Strip(1, 1, Offset(40f, -150f), Offset(-190f, -30f), 46f, pink, orange, 0.3f),
        Strip(1, 0, Offset(40f, 20f), Offset(-120f, 110f), 38f, yellow, orange, 0.2f),
    )
}

private fun cornered(look: WrappedYear) = with(look) {
    listOf(
        Strip(1, 0, Offset(20f, -30f), Offset(-110f, 130f), 44f, sky, blue),
        Strip(1, 0, Offset(40f, 150f), Offset(-170f, 70f), 34f, pink, pink, 0.2f),
        Strip(0, 1, Offset(-30f, -90f), Offset(170f, -24f), 48f, yellow, orange, 0.1f),
        Strip(0, 1, Offset(20f, 40f), Offset(70f, -150f), 36f, blue, sky, 0.3f),
    )
}

private fun hung(look: WrappedYear) = with(look) {
    listOf(
        Strip(0, 0, Offset(-40f, 130f), Offset(130f, 64f), 40f, orange, pink),
        Strip(0, 0, Offset(60f, -30f), Offset(20f, 170f), 34f, yellow, yellow, 0.2f),
        Strip(1, 1, Offset(30f, -50f), Offset(-150f, -130f), 46f, blue, sky, 0.1f),
        Strip(1, 1, Offset(-40f, 40f), Offset(-90f, -160f), 36f, pink, orange, 0.3f),
    )
}

private fun card(look: WrappedYear) = with(look) {
    listOf(
        Strip(0, 0, Offset(262f, -30f), Offset(318f, 104f), 34f, yellow, orange),
        Strip(0, 0, Offset(-30f, 190f), Offset(170f, 292f), 34f, blue, sky, tail = false),
        Strip(0, 0, Offset(180f, 270f), Offset(22f, 300f), 30f, yellow, yellow),
        Strip(0, 0, Offset(400f, 130f), Offset(180f, 230f), 38f, pink, orange, tail = false),
        Strip(0, 0, Offset(180f, 220f), Offset(336f, 296f), 34f, blue, sky),
    )
}

private fun cardWide(look: WrappedYear) = with(look) {
    listOf(
        Strip(0, 0, Offset(560f, -30f), Offset(632f, 70f), 30f, yellow, orange),
        Strip(0, 0, Offset(-30f, 130f), Offset(110f, 220f), 30f, blue, sky, tail = false),
        Strip(0, 0, Offset(110f, 190f), Offset(238f, 128f), 34f, orange, pink),
        Strip(0, 0, Offset(110f, 220f), Offset(234f, 276f), 30f, blue, sky),
    )
}

private class Flake(val x: Float, val y: Float, val size: Float, val colour: Int, val fall: Float, val spin: Float, val turn: Float)

private fun flakes(seed: Int, count: Int): List<Flake> = Random(seed).let { r ->
    List(count) {
        Flake(r.nextFloat(), r.nextFloat(), 5f + r.nextFloat() * 8f, r.nextInt(4),
            6f + r.nextFloat() * 16f, 0.4f + r.nextFloat() * 1.2f, r.nextFloat() * 2 * PI.toFloat())
    }
}

/**
 * [scene]'s ribbons, confetti and waveform, as [LocalWrappedYear] has them. [unrolled] is how far the
 * ribbons have come in (0..1) and [seconds] keeps the rest moving; both are read
 * while drawing, so a frame costs no recomposition. [over] goes on top of it all, to fade it.
 */
@Composable
internal fun WrappedBackdrop(scene: WrappedScene, modifier: Modifier, confetti: Int = 24, unrolled: () -> Float = { 1f }, seconds: () -> Float = { 0f }, over: Brush? = null) {
    val look = LocalWrappedYear.current
    val strips = remember(scene, look) { scene.ribbons(look) }
    val falling = remember(scene, confetti) { flakes(scene.ordinal + 11, confetti) }
    val path = remember { Path() }
    val piece = remember(look) { look.confetti.path() }
    Canvas(modifier) {
        drawRect(if (scene.onCard) look.card else look.ground)
        val t = seconds()
        val shown = unrolled()
        scene.wave?.let {
            wave(look, 0f, size.width, (if (size.width > size.height * 1.2f) WIDE_WAVE else it) * size.height, 70 * density * easeOut(shown), density * 0.92f, t,
                waveBrush(look, 0f, size.width, 0f), path)
        }
        for (s in strips) {
            // The longest delay still finishes as `shown` reaches 1.
            val p = easeOut(shown * 1.3f - s.delay)
            if (p > 0f) strip(s, p, path)
        }
        for (f in falling) flake(scene, f, look.bright[f.colour], t, shown, piece)
        if (over != null) drawRect(over)
    }
}

private fun DrawScope.strip(s: Strip, p: Float, path: Path) {
    val corner = Offset(s.cx * size.width, s.cy * size.height)
    val a = corner + s.from * density
    val full = corner + s.to * density
    ribbon(a, lerp(a, full, p), s.width * density, s.tail, Brush.linearGradient(s.colours, a, full), path)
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

private fun DrawScope.flake(scene: WrappedScene, f: Flake, colour: Color, t: Float, shown: Float, piece: Path) {
    val h = size.height * scene.confettiTo.y + 40 * density
    val y = (f.y * h + t * f.fall * density) % h - 20 * density
    val c = Offset(f.x * size.width * scene.confettiTo.x, y)
    val r = f.size * density * shown.coerceIn(0f, 1f)
    val angle = f.turn + t * f.spin
    // Tumbling: one axis narrows and widens as it turns over.
    val flip = 0.35f + 0.65f * abs(cos(t * f.spin * 1.7f + f.turn))
    // 0 in the middle, 1 by the edges.
    val out = maxOf(abs(c.x / size.width - 0.5f) / 0.5f, abs(y / size.height - 0.5f) / 0.5f)
    piece(piece, c, r, angle, flip, colour, if (scene.clearMiddle) 0.15f + 0.85f * ((out - 0.6f) / 0.3f).coerceIn(0f, 1f) else 1f)
}

/** One piece, 1 from its middle to its corners. */
internal fun Confetti.path(): Path = Path().apply {
    fun points(count: Int, radius: (Int) -> Float) {
        for (i in 0 until count) {
            val a = i * 2 * PI.toFloat() / count
            val r = radius(i)
            if (i == 0) moveTo(cos(a) * r, sin(a) * r) else lineTo(cos(a) * r, sin(a) * r)
        }
        close()
    }
    when (this@path) {
        Confetti.TRIANGLES -> points(3) { 1f }
        Confetti.DISCS -> addOval(Rect(Offset.Zero, 0.7f))
        Confetti.STRIPS -> addRect(Rect(-0.35f, -1f, 0.35f, 1f))
        Confetti.RINGS -> {
            fillType = PathFillType.EvenOdd
            addOval(Rect(Offset.Zero, 0.87f))
            addOval(Rect(Offset.Zero, 0.53f))
        }
        Confetti.STARS -> points(8) { if (it % 2 == 0) 1.15f else 0.4f }
    }
}

/** A [piece] of confetti (see [path]), [r] big, narrowed by [flip] as it tumbles. */
internal fun DrawScope.piece(piece: Path, c: Offset, r: Float, angle: Float, flip: Float, colour: Color, alpha: Float) {
    if (r <= 0f || alpha <= 0f) return
    withTransform({
        translate(c.x, c.y)
        rotate(angle * 180 / PI.toFloat(), Offset.Zero)
        scale(flip * r, r, Offset.Zero)
    }) { drawPath(piece, colour, alpha = alpha) }
}

/** The waveform's colours from [from] to [to], fading out over [spill] beyond each. */
internal fun waveBrush(look: WrappedYear, from: Float, to: Float, spill: Float): Brush {
    val colours = look.waveColours
    if (spill <= 0f) return Brush.horizontalGradient(colours, from, to)
    val whole = to - from + 2 * spill
    val stops = colours.mapIndexed { i, c -> (spill + (to - from) * i / colours.lastIndex) / whole to c }
    return Brush.horizontalGradient(
        0f to colours.first().copy(alpha = 0f), *stops.toTypedArray(), 1f to colours.last().copy(alpha = 0f),
        startX = from - spill, endX = to + spill,
    )
}

/** The year's kind of waveform across [from] to [to], up to [tall] high about [y]. [unit] is its scale: a bar is 6 wide and 11.8 from the next. */
internal fun DrawScope.wave(look: WrappedYear, from: Float, to: Float, y: Float, tall: Float, unit: Float, t: Float, brush: Brush, path: Path) {
    val step = 11.8f * unit
    /** How high it is [i] bars along, 0..1. */
    fun swell(i: Float) = 0.3f + 0.7f * abs(sin(i * look.pitch + look.phase) * cos(i * 0.11f + 1f))
    fun height(i: Float) = (tall * swell(i) * (0.7f + 0.3f * sin(t * 3.1f + i * 0.9f))).coerceAtLeast(6f * unit)
    when (look.wave) {
        Wave.BARS -> for (i in ceil(from / step).toInt()..(to / step).toInt()) {
            val h = height(i.toFloat())
            drawRoundRect(brush, Offset(i * step - 3 * unit, y - h / 2), Size(6 * unit, h), CornerRadius(3 * unit))
        }
        Wave.DOTS -> {
            val apart = 16 * unit
            val dots = ArrayList<Offset>()
            for (i in ceil(from / apart).toInt()..(to / apart).toInt()) {
                val up = (height(i * 1.35f) / 2 / (14 * unit)).roundToInt()
                for (j in -up..up) dots += Offset(i * apart, y + j * 14 * unit)
            }
            drawPoints(dots, PointMode.Points, brush, 8.4f * unit, StrokeCap.Round)
        }
        Wave.LINES -> for (share in LINES) {
            path.rewind()
            var x = from
            while (x <= to + 5 * unit) {
                val up = tall / 2 * swell(x / step) * (0.85f + 0.15f * sin(t * 2f + x / unit * 0.03f)) * share
                if (x == from) path.moveTo(x, y + up) else path.lineTo(x, y + up)
                x += 5 * unit
            }
            drawPath(path, brush, style = Stroke(5 * unit))
        }
    }
}

private val LINES = floatArrayOf(1f, 0.5f, -0.5f, -1f)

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
