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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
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
 * shared as [name].png. [top] is what the card can list too, if asked to ([topSongs]).
 */
data class ShareCard(
    val title: String,
    val line: String?,
    val facts: String?,
    val covers: List<String>,
    val name: String,
    val loved: Boolean = false,
    val top: List<TopSong> = emptyList(),
)

/** A line of a card's My top songs: [artist] only where it adds something (see [topSongs]). */
data class TopSong(val title: String, val artist: String?)

/** Fewer played songs than this aren't worth a list. */
private const val TOP_MIN = 3
private const val TOP_MAX = 5

/**
 * The most played of [songs], by the login's own play counts, best first (a tie keeps
 * their order); empty when too few have been played. Artists are left out where they're
 * [by] (an album's own). Only songs whose title [shows] (a kid's rules) count.
 */
fun topSongs(songs: List<Song>, by: String? = null, shows: (id: String) -> Boolean = { true }): List<TopSong> =
    songs.filter { (it.playCount ?: 0L) > 0L && it.title.isNotBlank() && shows(it.id) }
        .distinctBy { it.id }
        .sortedByDescending { it.playCount }
        .take(TOP_MAX)
        .takeIf { it.size >= TOP_MIN }.orEmpty()
        .map { s -> TopSong(s.title, s.artistLine.takeIf { it.isNotBlank() && !it.equals(by, ignoreCase = true) }) }

/** [topSongs] for a collection's card, by the rules of whoever's library is on screen. */
@Composable
fun rememberTopSongs(songs: List<Song>, by: String? = null): List<TopSong> {
    val kid = LocalActions.current.graph.browseKids.current
    return remember(songs, by, kid) { topSongs(songs, by) { kid?.showTitle(it) != false } }
}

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
    var listTop by remember(card) { mutableStateOf(false) }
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
                if (ready != null) CardFace(card, listTop, ready.art.picture, scheme, layer,
                    (if (byHeight) Modifier.fillMaxHeight() else Modifier.fillMaxWidth()).aspectRatio(ratio, matchHeightConstraintsFirst = byHeight))
            }
            if (card.top.isNotEmpty()) {
                // The whole line is the switch, so it's one stop for a remote.
                Row(
                    Modifier.padding(top = 12.dp).focusRing(CircleShape).clip(CircleShape)
                        .toggleable(listTop, enabled = ready != null && !sharing, role = Role.Switch) { listTop = it }
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(R.string.share_top_songs), color = Color.White)
                    Switch(listTop, null, colors = SwitchDefaults.colors(
                        checkedTrackColor = scheme.scheme.primary, checkedThumbColor = scheme.scheme.onPrimary))
                }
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
private fun CardFace(card: ShareCard, listTop: Boolean, picture: ImageBitmap?, art: ArtScheme, layer: GraphicsLayer, modifier: Modifier) {
    val s = art.scheme
    // Darkens towards the foot, where the name sits.
    val wash = Brush.verticalGradient(listOf(art.wash, lerp(art.wash, Color.Black, 0.45f)))
    PictureCard(CARD_W, CARD_H, layer, RoundedCornerShape(20.dp), modifier) {
        Column(Modifier.fillMaxSize().background(wash).padding(24.dp)) {
            if (listTop) {
                // The same card, its art and title moved up to make room. An album's songs are only
                // titles, which leaves more of it: the art and the titles are bigger, and long ones wrap.
                val plain = card.top.all { it.artist == null }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CardPicture(card, picture, Modifier.size(if (plain) 148.dp else 132.dp))
                    Column(Modifier.weight(1f)) { Titles(card, s, small = true) }
                }
                Text(stringResource(R.string.share_top_songs), Modifier.padding(top = 20.dp), color = s.onSurfaceVariant, fontSize = 14.sp,
                    lineHeight = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Column(Modifier.weight(1f).padding(top = 10.dp, bottom = 16.dp), verticalArrangement = SpreadLines) {
                    card.top.forEachIndexed { i, t -> TopLine(i + 1, t, s, plain) }
                }
            } else {
                CardPicture(card, picture, Modifier.fillMaxWidth().aspectRatio(1f))
                Spacer(Modifier.height(20.dp))
                Titles(card, s, small = false)
                Spacer(Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Image(painterResource(R.drawable.wordmark), stringResource(R.string.app_name), Modifier.height(18.dp),
                    colorFilter = ColorFilter.tint(s.onSurface))
                Text(SITE, color = s.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun CardPicture(card: ShareCard, picture: ImageBitmap?, modifier: Modifier) {
    val shape = RoundedCornerShape(12.dp)
    when {
        // In the app's theme, as everywhere else.
        card.loved -> LovedArt(modifier.clip(shape))
        picture != null -> Image(picture, null, modifier.clip(shape), contentScale = ContentScale.Crop)
        else -> Cover(null, modifier, shape = shape)
    }
}

/** The card's title, line and facts; [small] beside the art rather than under it. */
@Composable
private fun Titles(card: ShareCard, s: ColorScheme, small: Boolean) {
    Text(card.title, color = s.onSurface, fontSize = if (small) 20.sp else 26.sp, lineHeight = if (small) 24.sp else 30.sp, fontWeight = FontWeight.Black,
        maxLines = if (small) 3 else 2, overflow = TextOverflow.Ellipsis)
    card.line?.let {
        Text(it, Modifier.padding(top = 4.dp), color = s.primary, fontSize = if (small) 15.sp else 18.sp,
            lineHeight = if (small) 19.sp else 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    card.facts?.let {
        Text(it, Modifier.padding(top = 2.dp), color = s.onSurfaceVariant, fontSize = if (small) 12.sp else 14.sp,
            lineHeight = if (small) 16.sp else 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Spreads a card's songs over the room there is, up to a point: three shouldn't drift apart. */
private object SpreadLines : Arrangement.Vertical {
    private val FULL = 264.dp
    private val MOST = 48.dp

    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        val spare = minOf(totalSize, FULL.roundToPx()) - sizes.sum()
        val gap = (spare / (sizes.size - 1).coerceAtLeast(1)).coerceIn(0, MOST.roundToPx())
        var y = 0
        sizes.forEachIndexed { i, h -> outPositions[i] = y; y += h + gap }
    }
}

/** [plain]: nobody in the list has an artist under their title, so there's room for more of it. */
@Composable
private fun TopLine(place: Int, song: TopSong, s: ColorScheme, plain: Boolean) {
    val size = if (plain) 19.sp else 17.sp
    val line = if (plain) 24.sp else 22.sp
    Row {
        Text("%d".format(place), Modifier.width(if (plain) 30.dp else 26.dp), color = s.primary, fontSize = size, lineHeight = line, fontWeight = FontWeight.Black, maxLines = 1)
        Column(Modifier.weight(1f)) {
            Text(song.title, color = s.onSurface, fontSize = size, lineHeight = line, fontWeight = FontWeight.Bold, maxLines = if (plain) 2 else 1, overflow = TextOverflow.Ellipsis)
            song.artist?.let { Text(it, color = s.onSurfaceVariant, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
