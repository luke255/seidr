package eu.bradshaw.seidr.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import eu.bradshaw.seidr.CoverArt
import androidx.compose.material3.ColorScheme
import eu.bradshaw.seidr.ui.theme.ArtColours
import eu.bradshaw.seidr.ui.theme.LocalColourful
import eu.bradshaw.seidr.ui.theme.ArtScheme
import eu.bradshaw.seidr.ui.theme.artScheme
import eu.bradshaw.seidr.ui.theme.monochromeArtScheme
import eu.bradshaw.seidr.ui.theme.extractArtColours
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Colours per cover id; a null [colours] means monochrome art. Failed loads aren't cached. */
private class Picked(val colours: ArtColours?)

private val cache = LruCache<String, Picked>(200)

/** Same model as the big artwork, so this reads Coil's disk cache rather than the network. */
private const val ART_SIZE = 900
/** The main analysis runs at 112px; thin coloured text (Adele 21) needs 224px. */
private const val SAMPLE_PX = 112
private const val FINE_PX = 224

private suspend fun load(context: Context, id: String): Picked? {
    cache.get(id)?.let { return it }
    val request = ImageRequest.Builder(context)
        .data(CoverArt(id, ART_SIZE))
        .size(FINE_PX)
        .allowHardware(false)
        .build()
    val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return null
    return withContext(Dispatchers.Default) {
        val fine = result.image.toBitmap()
        val small = Bitmap.createScaledBitmap(fine, SAMPLE_PX, SAMPLE_PX * fine.height / fine.width, true)
        Picked(extractArtColours(small.pixels(), fine.pixels())).also { cache.put(id, it) }
    }
}

private fun Bitmap.pixels(): IntArray = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

/**
 * How long Now Playing takes to move to a new track: the colours and the cover's
 * slide both finish this long after the last change, eased out so a change
 * mid-way carries on without a stall.
 */
internal const val ART_CHANGE_MS = 1320

/**
 * True for a moment after the screen comes back into view (app resumed, screen
 * turned on). A track change that shows up then happened while nobody was
 * looking, so Now Playing shows the new cover and colours as they are instead
 * of animating to them. Not true on first show: that keeps its usual fade.
 */
@Composable
internal fun rememberJustBack(): () -> Boolean {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state = remember { longArrayOf(0L, 0L) } // [stopped (0/1), back at]
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> state[0] = 1
                Lifecycle.Event.ON_START -> if (state[0] == 1L) { state[0] = 0; state[1] = SystemClock.uptimeMillis() }
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return { state[1] != 0L && SystemClock.uptimeMillis() - state[1] < JUST_BACK_MS }
}

/** Long enough for the new cover's colours to load from Coil's caches. */
private const val JUST_BACK_MS = 1500

/** A [SchemeFade]'s timing: [ART_CHANGE_MS], or a snap when the change happened while the screen was away ([rememberJustBack]). */
internal fun artFadeProgress(justBack: Boolean): AnimationSpec<Float> =
    if (justBack) snap() else tween(ART_CHANGE_MS, easing = EaseOutCubic)

/**
 * The one rule for colours from cover art, used everywhere (Now Playing, the
 * visualiser, album and playlist pages, full-screen art, a playlist picture's
 * frame, shared cards): the art's [artScheme], or grey for black-and-white art.
 */
fun artLookOf(colours: ArtColours?): ArtScheme = colours?.let(::artScheme) ?: monochromeArtScheme

/**
 * Now Playing's look when there's no art look to use ([look] null: no art, not loaded,
 * or Neutral): grey, or under Neutral the theme on its own background.
 */
fun lookOrDefault(look: ArtScheme?, colourful: Boolean, base: ColorScheme): ArtScheme =
    look ?: if (colourful) monochromeArtScheme else ArtScheme(base, base.background)

/**
 * The look for the cover [id] ([artLookOf]). Null under Neutral, for a null [id], or if
 * the art can't be loaded: a page then keeps the app's theme, Now Playing goes to
 * [lookOrDefault]. While a new cover loads the previous look stays, so skipping
 * tracks doesn't flash back to the theme.
 */
@Composable
fun rememberArtLook(id: String?): ArtScheme? {
    val context = LocalContext.current
    val shown = id?.takeIf { LocalColourful.current }
    var picked by remember { mutableStateOf(shown?.let { cache.get(it) }) }
    LaunchedEffect(shown) {
        picked = if (shown == null) null else load(context.applicationContext, shown)
    }
    return remember(picked) { picked?.let { artLookOf(it.colours) } }
}

/** [rememberArtLook] once, for the cover [id]: null under Neutral ([colourful] false) or if it can't be loaded. */
suspend fun loadArtLook(context: Context, id: String, colourful: Boolean): ArtScheme? =
    if (!colourful) null else load(context.applicationContext, id)?.let { artLookOf(it.colours) }
