package eu.bradshaw.seidr.connect

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.edit
import kotlin.math.sign

/**
 * This device's volume, as controllers see and change it.
 *
 * Usually that's Android's media volume, level for level. A TV playing
 * through a receiver or soundbar (HDMI ARC) is different: Android sends it
 * full-scale sound and ignores `setStreamVolume`, and the TV's own buttons
 * work by passing the presses on over the cable (CEC). `adjustStreamVolume`
 * does the same for an app, one press at a time. Android only knows the
 * receiver's level when the receiver can report it in a way the TV trusts
 * (then the media volume follows it); otherwise no app can read it.
 *
 * A receiver takes presses slower than a held volume key sends them, and works
 * through every one, long after the key's let go. So they're paced ([StepPacer]),
 * and the level shown is the one it reports.
 *
 * [VolumeRules] holds the decisions. Main thread only.
 */
class HostVolume(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    private val rules = VolumeRules(followed = prefs.getBoolean(FOLLOWS, false)) { prefs.edit { putBoolean(FOLLOWS, true) } }
    private val media = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    private val level get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    private val max get() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    private fun output(): VolumeRules.Output {
        val d = runCatching { audio.getAudioDevicesForAttributes(media).firstOrNull() }.getOrNull()
        val link = when (d?.type) {
            AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> VolumeRules.Link.ARC
            AudioDeviceInfo.TYPE_HDMI -> VolumeRules.Link.HDMI
            else -> VolumeRules.Link.OTHER
        }
        return VolumeRules.Output(d?.type ?: -1, link)
    }

    private val pacer = StepPacer()
    private val handler = Handler(Looper.getMainLooper())
    private val send = Runnable { step() }
    private val settled = Runnable { tell() }
    private val listeners = mutableListOf<() -> Unit>()

    /** [changed] is called when presses have moved the level, sooner than anyone would look. */
    fun listen(changed: () -> Unit) { listeners += changed }
    private fun tell() = listeners.toList().forEach { it() }

    /** What controllers are told now. */
    fun shown(): VolumeRules.Shown = SystemClock.elapsedRealtime().let { now -> rules.shown(output(), pacer.level(level, now), max, now) }

    /** A controller last told [told] asks for [asked], or for a press one way or the other ([pressed], as in [RemoteOp.Volume]). */
    fun set(asked: Int, pressed: Int, told: Int) {
        val out = output()
        val before = level
        when (val a = rules.ask(out, asked, pressed, told, before, max)) {
            is VolumeRules.Action.Level -> {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, a.level, 0)
                rules.didSet(out, a.level, before, level)?.let(::press)
            }
            is VolumeRules.Action.Step -> press(a.up)
            VolumeRules.Action.None -> {}
        }
    }

    private fun press(up: Boolean) { pacer.press(up, SystemClock.elapsedRealtime())?.let { handler.postDelayed(send, it) } }

    private fun step() {
        val up = pacer.take(level, SystemClock.elapsedRealtime()) ?: return
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
        tell()
        handler.removeCallbacks(settled)
        handler.postDelayed(settled, StepPacer.SETTLE_MS)
    }

    private companion object {
        const val FOLLOWS = "arc_volume_follows"
    }
}

/**
 * [HostVolume]'s decisions: pure but for what it remembers about the output in use.
 * [followed]: this TV's receiver has reported its level before, so it's believed from the
 * start; [onFollows] is told the first time one does.
 */
class VolumeRules(private var followed: Boolean = false, private val onFollows: () -> Unit = {}) {
    enum class Link { ARC, HDMI, OTHER }
    data class Output(val type: Int, val link: Link)

    /** [stepsOnly]: a level can't be set, only nudged; [level] may then be a stand-in ([STAND_IN]). */
    data class Shown(val level: Int, val max: Int, val stepsOnly: Boolean)

    sealed interface Action {
        data class Level(val level: Int) : Action
        data class Step(val up: Boolean) : Action
        data object None : Action
    }

    private var output: Output? = null
    private var since = 0L
    private var lastLevel = -1
    /** The media volume has moved on this output, so it's the receiver's own level. */
    private var follows = false
    /** This HDMI output ignored a level, so it only takes steps. */
    private var deaf = false

    private fun stepsOnly(o: Output) = o.link == Link.ARC || (o == output && deaf)

    private fun use(o: Output, now: Long) {
        if (o == output) return
        output = o; since = now; lastLevel = -1; follows = followed && o.link == Link.ARC; deaf = false
    }

    fun shown(o: Output, level: Int, max: Int, now: Long): Shown {
        use(o, now)
        if (!stepsOnly(o)) return Shown(level, max, stepsOnly = false)
        // Each output has a level of its own, and the two are read apart: a change just after a switch means nothing.
        if (now - since < SETTLE_MS) lastLevel = level
        else if (level != lastLevel) {
            if (lastLevel >= 0 && !follows) {
                follows = true
                if (o.link == Link.ARC) { followed = true; onFollows() }
            }
            lastLevel = level
        }
        return if (follows) Shown(level, max, stepsOnly = true) else Shown(STAND_IN, STAND_IN_MAX, stepsOnly = true)
    }

    /**
     * What to do about a controller asking for [asked], having been told [told].
     * Where only steps work, whatever's asked is one step that way. 1.16 and
     * earlier send just a level, even for a key press ([pressed] is 0), and then a
     * step too few beats a receiver at full blast.
     */
    fun ask(o: Output, asked: Int, pressed: Int, told: Int, level: Int, max: Int): Action = when {
        stepsOnly(o) -> when {
            pressed != 0 -> Action.Step(up = pressed > 0)
            asked > told || (asked == told && asked >= max) -> Action.Step(up = true)
            asked < told || asked <= 0 -> Action.Step(up = false)
            else -> Action.None
        }
        // Already at an end, for all Android knows: it may be an HDMI output that only takes steps.
        o.link == Link.HDMI && asked == level && (asked >= max || asked <= 0) -> Action.Step(up = asked > 0)
        else -> Action.Level(asked.coerceIn(0, max))
    }

    /** After setting [asked], with the level [before] and [after]: the step to take instead (true: up) if an HDMI output ignored it. */
    fun didSet(o: Output, asked: Int, before: Int, after: Int): Boolean? {
        if (o.link != Link.HDMI || asked == before || after != before) return null
        if (o == output) { deaf = true; lastLevel = after }
        return (asked - before).sign > 0
    }

    companion object {
        /** Told to controllers when the real level can't be known: the middle, so there's room to ask for either way. */
        const val STAND_IN = 50
        const val STAND_IN_MAX = 100
        private const val SETTLE_MS = 3_000L
    }
}

/**
 * Presses for a receiver, as fast as it keeps up with and no faster (pure). While a
 * key's held only its latest press waits, so the volume stops when the key's let go.
 * Android moves its own number on with each press and puts it right when the receiver
 * answers, so until then the level is the last one that had settled.
 */
class StepPacer {
    private var waiting: Boolean? = null
    private var last = -SETTLE_MS
    private var settled = 0

    /** A press [up] or down at [now]. How long until [take]; null if that's already coming. */
    fun press(up: Boolean, now: Long): Long? {
        val coming = waiting != null
        waiting = up
        return if (coming) null else (last + GAP_MS - now).coerceIn(0, GAP_MS)
    }

    /** Time to send one: which way. [level] is Android's, just before. */
    fun take(level: Int, now: Long): Boolean? {
        val up = waiting ?: return null
        waiting = null
        settled = level
        last = now
        return up
    }

    /** The receiver's level, as far as it's known, when Android says [level]. */
    fun level(level: Int, now: Long): Int = if (now - last < SETTLE_MS) settled else level

    companion object {
        /** Measured with a Denon: at this gap it stops with the presses; at 120 ms it ran on for a second. */
        const val GAP_MS = 200L
        /** Its answer is in by now. */
        const val SETTLE_MS = 350L
    }
}
