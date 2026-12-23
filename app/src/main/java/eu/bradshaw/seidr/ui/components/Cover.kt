package eu.bradshaw.seidr.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.platform.LocalContext
import eu.bradshaw.seidr.ui.LocalIsTv
import eu.bradshaw.seidr.sync.stableCoverId
import kotlinx.coroutines.delay
import eu.bradshaw.seidr.CoverArt
import eu.bradshaw.seidr.Graph
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.flow.first

/** Coil's default crossfade, which the image loader turns on. */
private const val CROSSFADE_MS = 200L

/** Up to this size, art is for rows of a list. */
private const val ROW_SIZE = 120

/** Album/playlist/artist art by Subsonic cover id, or a placeholder. */
@Composable
fun Cover(
    id: String?,
    modifier: Modifier = Modifier,
    size: Int = 300,
    shape: Shape = RectangleShape,
    artist: Boolean = false,
) {
    // The image keeps to its bounds by itself: a square needs no clip (a layer each, in a long list).
    Box((if (shape === RectangleShape) modifier else modifier.clip(shape)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        if (id == null) {
            Placeholder(artist)
        } else {
            // Navidrome restamps a cover id whenever its album or playlist changes (each
            // song added to a playlist), so the same card gets a new id. Keep the picture
            // it showed underneath until the new one has loaded and faded in, rather
            // than dropping to the placeholder: that drop is a flicker.
            var shown by remember { mutableStateOf<String?>(null) }
            var loaded by remember { mutableStateOf<String?>(null) }
            val behind = shown?.takeIf { it != id && stableCoverId(it) == stableCoverId(id) }
            if (behind != null) AsyncImage(
                model = CoverArt(behind, size),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // Until it's in, or if it's out of reach: the old picture if there is one (it's still the
            // right one). Not Coil's SubcomposeAsyncImage, which has slots for this: composing each
            // cover apart from its row costs a list on a slow TV too much.
            if (loaded != id && behind == null) Placeholder(artist)
            // A list scrolled by remote makes rows faster than they'd fade in, each fade redrawing
            // every frame: on a TV they just appear.
            val context = LocalContext.current
            val fade = size > ROW_SIZE || !LocalIsTv.current
            val model = remember(id, size, fade) {
                CoverArt(id, size).let { if (fade) it else ImageRequest.Builder(context).data(it).crossfade(false).build() }
            }
            CoverImage(model, Modifier.fillMaxSize(), onSuccess = { loaded = id })
            // Let go of the old picture once the crossfade over it has finished.
            LaunchedEffect(loaded) {
                if (loaded != id) return@LaunchedEffect
                if (behind != null) delay(CROSSFADE_MS)
                shown = loaded
            }
        }
    }
}

/**
 * [model] filling its space, or nothing if it can't be had; then tried again once the server's back
 * within reach. One that's in, or on its way, costs nothing more and is left alone.
 */
@Composable
fun CoverImage(model: Any, modifier: Modifier = Modifier, onSuccess: () -> Unit = {}) {
    val status = Graph.get(LocalContext.current).status
    // The server's returns as this try began, so one that gives up after it's back goes again at once.
    var began by remember(model) { mutableIntStateOf(status.returns.value) }
    var failed by remember(model) { mutableStateOf(false) }
    key(began) {
        AsyncImage(model, null, modifier, contentScale = ContentScale.Crop, onSuccess = { onSuccess() }, onError = { failed = true })
    }
    if (failed) LaunchedEffect(model, began) {
        began = status.returns.first { it != began }
        failed = false
    }
}

@Composable
private fun Placeholder(artist: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(
            if (artist) Icons.Filled.Person else Icons.Filled.MusicNote, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxSize(0.4f),
        )
    }
}

/** The classic playlist header: four distinct album covers in a square. */
@Composable
fun Mosaic(coverIds: List<String>, modifier: Modifier = Modifier, fallback: String? = null) {
    val ids = coverIds.distinct().take(4)
    if (ids.size < 4) {
        Cover(ids.firstOrNull() ?: fallback, modifier.aspectRatio(1f), size = 600)
        return
    }
    Column(modifier.aspectRatio(1f)) {
        Row(Modifier.weight(1f)) {
            Cover(ids[0], Modifier.weight(1f).fillMaxSize())
            Cover(ids[1], Modifier.weight(1f).fillMaxSize())
        }
        Row(Modifier.weight(1f)) {
            Cover(ids[2], Modifier.weight(1f).fillMaxSize())
            Cover(ids[3], Modifier.weight(1f).fillMaxSize())
        }
    }
}

@Composable
fun ArtistImage(id: String?, modifier: Modifier = Modifier) =
    Cover(id, modifier, shape = CircleShape, artist = true)
