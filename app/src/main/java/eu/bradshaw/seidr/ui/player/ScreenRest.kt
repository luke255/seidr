package eu.bradshaw.seidr.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Looks after a screen Now Playing keeps on (`Settings.keepAwake`), so nothing burns
 * in, playing or paused (when the screensaver may come on as well): left alone for two minutes, the controls (the same pixels, song after song) fade
 * out and the rest dims. Side by side, the song moves to the middle of the height they leave
 * ([middle]) and both draw in a little; the artwork and the song then swap sides every few
 * minutes ([artwork], [song]), and stay as they are when it's woken. Lyrics are being read, so
 * that waits for a break in them, or the next song ([reading]). Stacked, there's no other
 * side: it draws in a little, and every minute moves somewhere else in the room that leaves
 * ([picture]). The first press or touch only brings it back.
 *
 * It moves in steps, not all the time: a TV's GPU has better things to do.
 */
@Stable
internal class ScreenRest {
    var resting by mutableStateOf(false)
        private set
    private var spot by mutableIntStateOf(0)
    private var touches by mutableIntStateOf(0)
    /** The key that woke it: the rest of that press does nothing either. */
    private var waking: Int? = null

    /** How far into resting it is (0..1), and where the picture has moved to. */
    private lateinit var depth: State<Float>
    private lateinit var place: State<Offset>

    /** The song's on the left, and the artwork on the right. */
    private var swapped by mutableStateOf(false)
    /** Both fade out to swap, as they'd cross over each other. */
    private val shown = Animatable(1f)

    private var song: String? = null
    private var canSwap: () -> Boolean = { true }

    /** What's playing, and whether the sides can swap now without losing anyone's place. */
    internal fun reading(song: String?, canSwap: () -> Boolean) {
        this.song = song
        this.canSwap = canSwap
    }

    private suspend fun swap() {
        val during = song
        while (!canSwap() && song == during) delay(LOOK_MS)
        shown.animateTo(0f, tween(SWAP_FADE_MS))
        swapped = !swapped
        shown.animateTo(1f, tween(SWAP_FADE_MS))
    }

    @Composable
    internal fun Run(on: Boolean) {
        // A dialog or menu has the keys, and they'd be seen to do nothing here.
        val focused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(on, focused) {
            resting = false
            // Woken (or stopped) halfway through a swap.
            if (shown.value < 1f) shown.animateTo(1f, tween(WAKE_MS))
            if (on && focused) snapshotFlow { touches }.collectLatest {
                if (shown.value < 1f) shown.animateTo(1f, tween(WAKE_MS))
                delay(AFTER_MS)
                resting = true
                coroutineScope {
                    launch { while (true) { spot = (spot + 1) % SPOTS.size; delay(MOVE_MS) } }
                    launch { while (true) { delay(SWAP_MS); swap() } }
                }
            }
        }
        depth = animateFloatAsState(if (resting) 1f else 0f, tween(if (resting) SETTLE_MS else WAKE_MS), label = "rest")
        place = animateOffsetAsState(SPOTS[spot], tween(SETTLE_MS), label = "place")
    }

    /** True if it was resting, so that's all this did. */
    internal fun touch(): Boolean = resting.also { resting = false; touches++ }

    internal fun key(e: KeyEvent): Boolean {
        val code = e.nativeKeyEvent.keyCode
        // The volume and the media keys do their job without it waking.
        if (code in VOLUME || code in MEDIA) return false
        if (e.type == KeyEventType.KeyDown) {
            if (touch()) waking = code
            return code == waking
        }
        return (code == waking).also { if (it) waking = null }
    }

    private var pane by mutableIntStateOf(0)
    private var middle by mutableFloatStateOf(0f)

    /** Side by side: for the song's name and how far it's got, inside [song]. With the controls gone, it's centred. */
    val centred: Modifier = Modifier
        .onPlaced { middle = it.positionInParent().y + it.size.height / 2f }
        .graphicsLayer {
            translationY = (pane / 2f - middle) * depth.value
            val scale = 1f - SIDE_SHRINK * depth.value
            scaleX = scale
            scaleY = scale
        }

    /** For what's around the artwork, the song's name and how far it's got. */
    val controls: Modifier = Modifier.graphicsLayer { alpha = 1f - depth.value }

    /** Side by side: for the artwork, and what's beside it. [by]: how far it goes to be on the other side. */
    fun artwork(by: Dp): Modifier = side(by, SIDE_SHRINK)
    fun song(by: Dp): Modifier = side(-by, 0f).onSizeChanged { pane = it.height }

    private fun side(by: Dp, shrink: Float) = Modifier.graphicsLayer {
        alpha = shown.value
        translationX = if (swapped) by.toPx() else 0f
        val scale = 1f - shrink * depth.value
        scaleX = scale
        scaleY = scale
    }

    /** Stacked: for everything but the background. */
    val picture: Modifier = Modifier.graphicsLayer {
        val scale = 1f - SHRINK * depth.value
        scaleX = scale
        scaleY = scale
        translationX = place.value.x * size.width * SHRINK / 2 * depth.value
        translationY = place.value.y * size.height * SHRINK / 2 * depth.value
    }

    /** For the whole screen. */
    val screen: Modifier = Modifier
        .drawWithContent {
            drawContent()
            if (depth.value > 0f) drawRect(Color.Black, alpha = DIM * depth.value)
        }
        .onPreviewKeyEvent(::key)
        .pointerInput(this) {
            awaitPointerEventScope {
                var woke = false
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    if (e.type == PointerEventType.Press && touch()) woke = true
                    // A long drag counts as being there.
                    else if (e.type == PointerEventType.Release) touch()
                    if (woke) {
                        e.changes.forEach { it.consume() }
                        if (e.changes.none { it.pressed }) woke = false
                    }
                }
            }
        }

    internal companion object {
        const val AFTER_MS = 120_000L
        const val MOVE_MS = 60_000L
        const val SWAP_MS = 5 * 60_000L
        private const val SWAP_FADE_MS = 800
        /** The quiet a swap needs in lyrics: both fades, and time to find the next line. */
        const val QUIET_MS = 2 * SWAP_FADE_MS + 1_400L
        private const val LOOK_MS = 250L
        private const val SETTLE_MS = 2_000
        private const val WAKE_MS = 250
        private const val SHRINK = 0.14f
        private const val SIDE_SHRINK = 0.08f
        private const val DIM = 0.35f
        /** Where the picture goes, from -1 to 1 each way: every edge and corner, each far from the last. */
        val SPOTS = listOf(
            Offset(0f, 0f), Offset(1f, -1f), Offset(-1f, 1f), Offset(1f, 0f), Offset(-1f, -1f),
            Offset(1f, 1f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f),
        )
        /** `KeyEvent.isMediaSessionKey`, which came with Android 12. */
        private val MEDIA = setOf(
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            android.view.KeyEvent.KEYCODE_MEDIA_STOP, android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            android.view.KeyEvent.KEYCODE_MEDIA_REWIND, android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, android.view.KeyEvent.KEYCODE_MEDIA_RECORD,
            android.view.KeyEvent.KEYCODE_HEADSETHOOK,
        )
        private val VOLUME = setOf(
            android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_MUTE,
        )
    }
}

/** [on]: Now Playing is showing, and left alone it should rest. */
@Composable
internal fun rememberScreenRest(on: Boolean): ScreenRest = remember { ScreenRest() }.also { it.Run(on) }

/** Keeps the screen on while [on]. Counted, so two of these don't undo each other as `View.keepScreenOn` would. */
internal fun Modifier.keepAwake(on: Boolean) = if (on) keepScreenOn() else this
