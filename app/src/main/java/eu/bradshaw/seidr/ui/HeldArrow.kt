package eu.bradshaw.seidr.ui

import android.os.SystemClock
import android.view.Choreographer
import android.view.KeyEvent

/**
 * Keeps a held arrow from outrunning the screen. On a slow TV its repeats arrive
 * faster than a list can scroll, and once the focused row is out of sight Compose
 * makes every row between it and the screen again for each further step, so it only
 * falls further behind. A repeat is dropped while the last step hasn't been drawn, or
 * what it reached isn't on screen yet. Single presses always count.
 */
object HeldArrow {
    private var drawing = false
    private var hiddenUntil = 0L

    /** From [EdgeBringIntoView], each frame a list is scrolling to what has focus: [hidden] is none of it showing yet. */
    fun scrolling(hidden: Boolean) {
        // It runs out by itself, in case that scroll never gets there.
        hiddenUntil = if (hidden) SystemClock.uptimeMillis() + WAIT_MS else 0L
    }

    /** The arrow being handled now is a repeat. */
    var repeating = false
        private set

    /** True if [event] should be dropped. */
    fun drops(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.keyCode !in ARROWS) return false
        repeating = event.repeatCount > 0
        if (event.repeatCount > 0 && (drawing || SystemClock.uptimeMillis() < hiddenUntil)) return true
        if (!drawing) {
            drawing = true
            Choreographer.getInstance().postFrameCallback { drawing = false }
        }
        return false
    }

    private val ARROWS = KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
    private const val WAIT_MS = 150L
}
