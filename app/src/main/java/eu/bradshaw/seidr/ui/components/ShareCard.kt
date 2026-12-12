package eu.bradshaw.seidr.ui.components

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import eu.bradshaw.seidr.CoverArt
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.ui.screens.LovedArt
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.player.loadArtLook
import eu.bradshaw.seidr.ui.player.lookOrDefault
import eu.bradshaw.seidr.ui.theme.ArtScheme
import eu.bradshaw.seidr.ui.theme.LocalColourful
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** The card's own size in its own dp (see [PictureCard]). */
private const val CARD_W = 360
private const val CARD_H = 560

/** Same model as Now Playing's artwork, so it's usually in Coil's disk cache already. */
private const val ART_SIZE = 900

/**
 * What a shared card shows: [title], then [line] in the accent colour (artist,
 * or who made the playlist), then [facts]. [covers] is one cover or four for a
 * mosaic (see [cardCovers]); [loved] draws Loved's heart instead. The picture is
 * shared as [name].png.
 */
data class ShareCard(
    val title: String,
    val line: String?,
    val facts: String?,
    val covers: List<String>,
    val name: String,
    val loved: Boolean = false,
)

/** A song's card: its cover, title, artist, album and year. */
fun songCard(song: Song) = ShareCard(
    title = song.title,
    line = song.artistLine.ifBlank { null },
    facts = listOfNotNull(song.album?.takeIf { it.isNotBlank() }, song.year?.toString()).joinToString(" · ").ifEmpty { null },
    covers = listOfNotNull(song.coverArt),
    name = listOfNotNull(song.title, song.artistLine.ifBlank { null }).joinToString(" - "),
)

/** The covers [Mosaic] would show for [coverIds]: four, or else the first (or [fallback]). */
fun cardCovers(coverIds: List<String>, fallback: String?): List<String> {
    val ids = coverIds.distinct().take(4)
    return if (ids.size == 4) ids else listOfNotNull(ids.firstOrNull() ?: fallback)
}

/** The picture on the card, and the look from its cover ([look] null: none, so [lookOrDefault]'s). */
private class CardArt(val picture: ImageBitmap?, val look: ArtScheme?)

internal suspend fun loadBitmap(context: Context, id: String, px: Int): Bitmap? {
    val request = ImageRequest.Builder(context).data(CoverArt(id, ART_SIZE)).size(px).allowHardware(false).build()
    return (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap()
}

/** One cover, or four as a 2x2 mosaic (a tile that won't load stays dark). Null when there's nothing to show. */
private suspend fun loadPicture(context: Context, covers: List<String>): Bitmap? = coroutineScope {
    if (covers.isEmpty()) null
    else if (covers.size == 1) loadBitmap(context, covers[0], ART_SIZE)
    else {
        val half = ART_SIZE / 2
        val tiles = covers.map { async { runCatching { loadBitmap(context, it, half) }.getOrNull() } }.awaitAll()
        if (tiles.all { it == null }) null
        else Bitmap.createBitmap(ART_SIZE, ART_SIZE, Bitmap.Config.ARGB_8888).also { out ->
            val canvas = android.graphics.Canvas(out)
            canvas.drawColor(android.graphics.Color.rgb(30, 30, 30))
            tiles.forEachIndexed { i, b ->
                if (b == null) return@forEachIndexed
                val x = (i % 2) * half
                val y = (i / 2) * half
                canvas.drawBitmap(b, null, android.graphics.Rect(x, y, x + half, y + half), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            }
        }
    }
}

/**
 * The card's picture, and its look by the app's one rule ([loadArtLook]): only a
 * single cover has one; a mosaic or Loved's heart counts as no art, as in Now Playing.
 */
private suspend fun loadArt(context: Context, card: ShareCard, colourful: Boolean): CardArt = coroutineScope {
    val look = card.covers.singleOrNull()?.takeIf { !card.loved }?.let { async { runCatching { loadArtLook(context, it, colourful) }.getOrNull() } }
    val picture = if (card.loved) null else runCatching { loadPicture(context, card.covers) }.getOrNull()
    CardArt(picture?.asImageBitmap(), look?.await())
}

/** Loading, then the art (null when there's none or it couldn't be loaded). */
private sealed interface ArtState {
    data object Loading : ArtState
    data class Ready(val art: CardArt) : ArtState
}

/**
 * A song, album or playlist as a picture to share (Share as picture, in their ⋮
 * menus): its art, title and who it's by, in Now Playing's colours for that art
 * (the app's one rule: [lookOrDefault]), with the app's name.
 */
@Composable
fun ShareCardDialog() {
    val actions = LocalActions.current
    val card = actions.shareCard ?: return
    val context = LocalContext.current
    val dismiss = { actions.shareCard = null }
    val colourful = LocalColourful.current
    val art by produceState<ArtState>(ArtState.Loading, card, colourful) {
        value = ArtState.Ready(loadArt(context.applicationContext, card, colourful))
    }
    val ready = art as? ArtState.Ready
    // Now Playing's colours for the art, by the app's one rule.
    val scheme = lookOrDefault(ready?.art?.look, colourful, MaterialTheme.colorScheme)
    val layer = rememberGraphicsLayer()
    var sharing by remember { mutableStateOf(false) }
    val failed = stringResource(R.string.common_share_failed)

    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.8f)).safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val ratio = CARD_W / CARD_H.toFloat()
                val byHeight = maxWidth / maxHeight > ratio
                // Nothing to show until the art's in: the card is the picture, and it mustn't change once shared.
                if (ready != null) CardFace(card, ready.art.picture, scheme, layer,
                    (if (byHeight) Modifier.fillMaxHeight() else Modifier.fillMaxWidth()).aspectRatio(ratio, matchHeightConstraintsFirst = byHeight))
            }
            Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        sharing = true
                        actions.launch {
                            try {
                                sharePicture(context, layer, card.name)
                                dismiss()
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                actions.toast(failed)
                            } finally {
                                sharing = false
                            }
                        }
                    },
                    modifier = Modifier.focusRing(CircleShape),
                    enabled = ready != null && !sharing,
                    colors = ButtonDefaults.buttonColors(scheme.scheme.primary, scheme.scheme.onPrimary),
                    contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                ) {
                    Icon(Icons.Outlined.Share, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.common_share))
                }
                TextButton(onClick = dismiss, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                    Text(stringResource(R.string.common_close))
                }
            }
        }
    }
}

@Composable
private fun CardFace(card: ShareCard, picture: ImageBitmap?, art: ArtScheme, layer: GraphicsLayer, modifier: Modifier) {
    val s = art.scheme
    // Darkens towards the foot, where the name sits.
    val wash = Brush.verticalGradient(listOf(art.wash, lerp(art.wash, Color.Black, 0.45f)))
    PictureCard(CARD_W, CARD_H, layer, RoundedCornerShape(20.dp), modifier) {
        Column(Modifier.fillMaxSize().background(wash).padding(24.dp)) {
            val coverShape = RoundedCornerShape(12.dp)
            val square = Modifier.fillMaxWidth().aspectRatio(1f)
            when {
                // In the app's theme, as everywhere else.
                card.loved -> LovedArt(square.clip(coverShape))
                picture != null -> Image(picture, null, square.clip(coverShape), contentScale = ContentScale.Crop)
                else -> Cover(null, square, shape = coverShape)
            }
            Spacer(Modifier.height(20.dp))
            Text(card.title, color = s.onSurface, fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Black,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            card.line?.let {
                Text(it, Modifier.padding(top = 4.dp), color = s.primary, fontSize = 18.sp,
                    lineHeight = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            card.facts?.let {
                Text(it, Modifier.padding(top = 2.dp), color = s.onSurfaceVariant, fontSize = 14.sp,
                    lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Image(painterResource(R.drawable.wordmark), stringResource(R.string.app_name), Modifier.height(18.dp),
                    colorFilter = ColorFilter.tint(s.onSurface))
                Text(SITE, color = s.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}
