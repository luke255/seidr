package eu.bradshaw.seidr.ui.wrapped

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.WrappedStats
import eu.bradshaw.seidr.data.WrappedTop
import eu.bradshaw.seidr.ui.components.Cover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Formatter
import java.util.Locale

/** The card's own size in its own dp; drawn at any size, and shared at [SHARE_SCALE] px to each. */
private const val CARD_LONG = 640
private const val CARD_SHORT = 360
private const val SHARE_SCALE = 3

/** Where someone sent the picture can find the app. */
private const val SITE = "seidr.bradshaw.eu"

/** A card's width for its height, upright or [wide]. */
internal fun cardRatio(wide: Boolean) = if (wide) CARD_LONG / CARD_SHORT.toFloat() else CARD_SHORT / CARD_LONG.toFloat()

/**
 * The year on one card, which is also the picture that's shared. It's laid out
 * at a fixed size and scaled to fit, so it looks the same on every screen and
 * in the picture ([layer], recorded full size whatever size it shows at).
 */
@Composable
internal fun WrappedSummaryCard(year: Int, stats: WrappedStats, art: String?, wide: Boolean, layer: GraphicsLayer, modifier: Modifier) {
    val w = if (wide) CARD_LONG else CARD_SHORT
    val h = if (wide) CARD_SHORT else CARD_LONG
    BoxWithConstraints(
        modifier.clip(RoundedCornerShape(16.dp)).drawWithContent {
            // Before recording: in there, `size` is the picture's.
            val sx = w * SHARE_SCALE / size.width
            val sy = h * SHARE_SCALE / size.height
            layer.record(IntSize(w * SHARE_SCALE, h * SHARE_SCALE)) {
                scale(sx, sy, Offset.Zero) { this@drawWithContent.drawContent() }
            }
            drawContent()
        },
    ) {
        val scaled = Density(constraints.maxWidth / w.toFloat(), fontScale = 1f)
        CompositionLocalProvider(LocalDensity provides scaled) {
            Box(Modifier.size(w.dp, h.dp)) {
                WrappedBackdrop(if (wide) WrappedScene.CARD_WIDE else WrappedScene.CARD, Modifier.fillMaxSize(), confetti = 12)
                if (wide) Row(Modifier.fillMaxSize().padding(24.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Column(Modifier.width(200.dp).fillMaxHeight()) {
                        Heading(year)
                        Spacer(Modifier.height(14.dp))
                        Photo(art, 168)
                        Spacer(Modifier.weight(1f))
                        Wordmark()
                    }
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceEvenly) { Numbers(stats) }
                } else Column(Modifier.fillMaxSize().padding(24.dp)) {
                    Heading(year)
                    Spacer(Modifier.height(18.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Photo(art, 190) }
                    Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.SpaceEvenly) { Numbers(stats) }
                    Wordmark()
                }
            }
        }
    }
}

@Composable
private fun Heading(year: Int) {
    Text("Wrapped!", color = WrappedColours.Cream, fontSize = 38.sp, lineHeight = 40.sp, fontWeight = FontWeight.Black)
    Text("$year", color = WrappedColours.Yellow, fontSize = 38.sp, lineHeight = 40.sp, fontWeight = FontWeight.Black)
}

@Composable
private fun Photo(art: String?, side: Int) {
    Cover(art, Modifier.rotate(-3f).size(side.dp), size = 600, shape = RoundedCornerShape(10.dp), artist = true)
}

@Composable
private fun Wordmark() {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Image(painterResource(R.drawable.wordmark), stringResource(R.string.app_name), Modifier.height(20.dp),
            colorFilter = ColorFilter.tint(colorResource(R.color.brand_yellow)))
        Text(SITE, color = WrappedColours.Cream, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun Numbers(s: WrappedStats) {
    if (s.topArtists.isNotEmpty() || s.topSongs.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (s.topArtists.isNotEmpty()) TopColumn(stringResource(R.string.wrapped_top_artists), s.topArtists, Modifier.weight(1f))
        if (s.topSongs.isNotEmpty()) TopColumn(stringResource(R.string.wrapped_top_songs), s.topSongs, Modifier.weight(1f))
    }
    val genre = s.topGenres.firstOrNull()?.name
    if (s.minutes != null || genre != null) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        s.minutes?.let { Fact(stringResource(R.string.wrapped_minutes_label), number(it), WrappedColours.Yellow, Modifier.weight(1f)) }
        genre?.let { Fact(stringResource(R.string.wrapped_top_genre), it, WrappedColours.Pink, Modifier.weight(1f)) }
    }
}

@Composable
private fun Label(text: String) = Text(text, color = WrappedColours.Cream.copy(alpha = 0.75f), fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
private fun TopColumn(label: String, top: List<WrappedTop>, modifier: Modifier) {
    Column(modifier) {
        Label(label)
        Spacer(Modifier.height(4.dp))
        top.forEachIndexed { i, t ->
            Row {
                Text(number(i + 1L), Modifier.width(16.dp), color = WrappedColours.Bright[i % 4], fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Black)
                Text(t.name, color = WrappedColours.Cream, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String, colour: Color, modifier: Modifier) {
    Column(modifier) {
        Label(label)
        FitText(value, 26f, colour)
    }
}

/** "28 Jan – 30 Nov 2026", in the user's language. Null without both dates. */
internal fun dateRange(context: Context, from: LocalDate?, to: LocalDate?): String? {
    if (from == null || to == null) return null
    // Midday, so neither end slips into the day before.
    fun ms(d: LocalDate) = d.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    return DateUtils.formatDateRange(context, Formatter(StringBuilder(), Locale.getDefault()), ms(from), ms(to),
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH, "UTC").toString()
}

/** Offers the card recorded in [layer] to Android's share sheet. Throws if it can't be drawn or saved. */
internal suspend fun shareCard(context: Context, layer: GraphicsLayer, year: Int) {
    val drawn = layer.toImageBitmap().asAndroidBitmap()
    val file = withContext(Dispatchers.IO) {
        File(context.cacheDir, "wrapped").apply { mkdirs() }.resolve("Wrapped-$year.png").also { f ->
            // It may be a hardware bitmap, which can't always be written out.
            val bitmap = drawn.copy(Bitmap.Config.ARGB_8888, false) ?: error("no picture")
            f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The share sheet's preview reads the picture from here.
    send.clipData = ClipData.newRawUri(null, uri)
    context.startActivity(Intent.createChooser(send, null))
}
