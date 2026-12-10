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
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.theme.ArtColours
import eu.bradshaw.seidr.ui.theme.ArtScheme
import eu.bradshaw.seidr.ui.theme.artScheme
import eu.bradshaw.seidr.ui.theme.extractArtColours
import eu.bradshaw.seidr.ui.theme.lchToArgb
import eu.bradshaw.seidr.ui.theme.monochromeArtScheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The card's own size in its own dp (see [PictureCard]). */
private const val CARD_W = 360
private const val CARD_H = 560

/** Same model as Now Playing's artwork, so it's usually in Coil's disk cache already. */
private const val ART_SIZE = 900
/** What the colour analysis wants (as `ArtColourLoader`). */
private const val SAMPLE_PX = 112
private const val FINE_PX = 224

/** A cover and the colours picked from it; [colours] null for monochrome art. */
private class CardArt(val picture: ImageBitmap, val colours: ArtColours?)

private suspend fun loadArt(context: Context, id: String): CardArt? {
    val request = ImageRequest.Builder(context).data(CoverArt(id, ART_SIZE)).size(ART_SIZE).allowHardware(false).build()
    val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return null
    return withContext(Dispatchers.Default) {
        val full = result.image.toBitmap()
        fun pixels(px: Int) = Bitmap.createScaledBitmap(full, px, maxOf(1, px * full.height / full.width), true)
            .let { b -> IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) } }
        CardArt(full.asImageBitmap(), extractArtColours(pixels(SAMPLE_PX), pixels(FINE_PX)))
    }
}

/**
 * The card's colour. Mostly the app's wash for the art, but a splash (grey art with
 * one vivid colour) gets a dark shade of that colour: on screen the wash stays grey
 * so the colour is only in the controls, but a card all grey looks like no colour at all.
 */
private fun cardWash(colours: ArtColours?, scheme: ArtScheme): Color =
    if (colours?.splash == true) Color(lchToArgb(colours.washTone.coerceIn(20.0, 26.0), (colours.accentChroma * 0.45).coerceIn(14.0, 36.0), colours.accentHue))
    else scheme.wash

/** Loading, then the cover (null when the song has none or it couldn't be loaded). */
private sealed interface ArtState {
    data object Loading : ArtState
    data class Ready(val art: CardArt?) : ArtState
}

/**
 * A song as a picture to share (the song ⋮ menu's Share): its cover, title,
 * artist and album on a wash from the cover's colours, with the app's name.
 */
@Composable
fun ShareSongDialog() {
    val actions = LocalActions.current
    val song = actions.shareSong ?: return
    val context = LocalContext.current
    val dismiss = { actions.shareSong = null }
    val art by produceState<ArtState>(ArtState.Loading, song.coverArt) {
        value = ArtState.Ready(song.coverArt?.let { runCatching { loadArt(context.applicationContext, it) }.getOrNull() })
    }
    val ready = art as? ArtState.Ready
    val scheme = ready?.art?.colours?.let(::artScheme) ?: monochromeArtScheme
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
                // Nothing to show until the cover's in: the card is the picture, and it mustn't change once shared.
                if (ready != null) SongCard(song, ready.art?.picture, scheme, cardWash(ready.art?.colours, scheme), layer,
                    (if (byHeight) Modifier.fillMaxHeight() else Modifier.fillMaxWidth()).aspectRatio(ratio, matchHeightConstraintsFirst = byHeight))
            }
            Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        sharing = true
                        actions.launch {
                            try {
                                sharePicture(context, layer, listOfNotNull(song.title, song.artistLine.ifBlank { null }).joinToString(" - "))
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
private fun SongCard(song: Song, picture: ImageBitmap?, art: ArtScheme, top: Color, layer: GraphicsLayer, modifier: Modifier) {
    val s = art.scheme
    // Darkens towards the foot, where the name sits.
    val wash = Brush.verticalGradient(listOf(top, lerp(top, Color.Black, 0.45f)))
    PictureCard(CARD_W, CARD_H, layer, RoundedCornerShape(20.dp), modifier) {
        Column(Modifier.fillMaxSize().background(wash).padding(24.dp)) {
            val coverShape = RoundedCornerShape(12.dp)
            if (picture != null) Image(picture, null, Modifier.fillMaxWidth().aspectRatio(1f).clip(coverShape), contentScale = ContentScale.Crop)
            else Cover(null, Modifier.fillMaxWidth().aspectRatio(1f), shape = coverShape)
            Spacer(Modifier.height(20.dp))
            Text(song.title, color = s.onSurface, fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Black,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (song.artistLine.isNotBlank()) Text(song.artistLine, Modifier.padding(top = 4.dp), color = s.primary, fontSize = 18.sp,
                lineHeight = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val album = listOfNotNull(song.album?.takeIf { it.isNotBlank() }, song.year?.toString()).joinToString(" · ")
            if (album.isNotEmpty()) Text(album, Modifier.padding(top = 2.dp), color = s.onSurfaceVariant, fontSize = 14.sp,
                lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Image(painterResource(R.drawable.wordmark), stringResource(R.string.app_name), Modifier.height(18.dp),
                    colorFilter = ColorFilter.tint(s.onSurface))
                Text(SITE, color = s.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

