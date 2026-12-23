@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package eu.bradshaw.seidr

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.WindowRecomposerFactory
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import eu.bradshaw.seidr.connect.Peer
import eu.bradshaw.seidr.data.TrackOrder
import eu.bradshaw.seidr.data.TrackSort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** The app's frame clock, slowed while filming: the film is sped back up to a true 60 fps. */
object DemoTime {
    private var slow = 1.0
    private var real0 = System.nanoTime()
    private var virt0 = real0
    @Synchronized fun virt(real: Long = System.nanoTime()): Long = virt0 + ((real - real0) / slow).toLong()
    @Synchronized fun slow(by: Double) { val r = System.nanoTime(); virt0 = virt(r); real0 = r; slow = by }
}

class DemoInit : android.content.ContentProvider() {
    override fun onCreate(): Boolean {
        fun peer(name: String, kind: String, guest: Boolean = false, cast: Boolean = false) = Peer(name, name, emptyList(), 1, kind, guest, cast)
        Demo.random = kotlin.random.Random(1)
        Demo.wave = { 0 } // still until filming starts, so it always starts the same
        Demo.host = "music.example.com"
        Demo.devices = listOf(
            peer("Luke's Z Fold8", Peer.KIND_PHONE),
            peer("Living Room TV", Peer.KIND_TV), peer("Quest 3", Peer.KIND_HEADSET), peer("Pixel 9", Peer.KIND_PHONE, guest = true),
            peer("Kitchen speaker", Peer.KIND_SPEAKER, cast = true), peer("Downstairs", Peer.KIND_SPEAKER_GROUP, cast = true),
        )
        WindowRecomposerPolicy.setFactory(WindowRecomposerFactory { root ->
            val base = AndroidUiDispatcher.CurrentThread
            val frames = base[MonotonicFrameClock]!!
            val clock = object : MonotonicFrameClock {
                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = frames.withFrameNanos { onFrame(DemoTime.virt(it)) }
            }
            val ctx = base + clock
            val r = Recomposer(ctx)
            CoroutineScope(ctx).launch(start = CoroutineStart.UNDISPATCHED) { r.runRecomposeAndApplyChanges() }
            root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) { r.cancel() }
            })
            r
        })
        return true
    }
    override fun query(a: android.net.Uri, b: Array<String>?, c: String?, d: Array<String>?, e: String?) = null
    override fun getType(uri: android.net.Uri) = null
    override fun insert(uri: android.net.Uri, values: android.content.ContentValues?) = null
    override fun delete(uri: android.net.Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: android.net.Uri, v: android.content.ContentValues?, s: String?, a: Array<String>?) = 0
}

/** What's on screen, by what it says: the label or description TalkBack would read. */
object DemoFind {
    class Spot(val view: View, val x: Float, val y: Float, val label: String)

    fun windows(): List<View> = WindowInspector.getGlobalWindowViews().filter { it.isShown && it.width > 0 }
    fun top(): View = windows().last()

    private fun roots(v: View): List<RootForTest> =
        listOfNotNull(v as? RootForTest) + if (v is ViewGroup) (0 until v.childCount).flatMap { roots(v.getChildAt(it)) } else emptyList()

    /** Everything showing in the front window, in screen pixels. */
    fun all(): List<Spot> = top().let { w ->
        val o = IntArray(2).also(w::getLocationOnScreen)
        roots(w).flatMap { root -> root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }.flatMap { n ->
            val b = n.boundsInWindow
            if (b.width < 2 || b.height < 2) emptyList()
            else (n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
                .map { Spot(w, o[0] + b.center.x, o[1] + b.center.y, it) }
        }
    }

    /**
     * [target] is `50%,80%` (of the screen), or a label: `Library`, or `More#2` for the second
     * from the top; `Daniel@94%` is that far across the screen, level with it. Exactly one must match, so a changed screen stops the film rather than spoiling it.
     */
    fun find(target: String): Result<Spot> {
        val w = top()
        Regex("""([\d.]+)%,([\d.]+)%""").matchEntire(target)?.let {
            val main = windows().first { v -> v.width > 500 }
            return Result.success(Spot(w, main.width * it.groupValues[1].toFloat() / 100, main.height * it.groupValues[2].toFloat() / 100, target))
        }
        Regex("""(.+)@([\d.]+)%""").matchEntire(target)?.let { m ->
            val main = windows().first { v -> v.width > 500 }
            return find(m.groupValues[1]).map { Spot(it.view, main.width * m.groupValues[2].toFloat() / 100, it.y, target) }
        }
        val nth = Regex("""(.+)#(\d+)""").matchEntire(target)
        val label = nth?.groupValues?.get(1) ?: target
        val all = all()
        val found = all.filter { it.label == label }.distinctBy { it.x.toInt() / 8 to it.y.toInt() / 8 }.sortedWith(compareBy({ it.y }, { it.x }))
        val i = nth?.groupValues?.get(2)?.toInt()
        return when {
            found.isEmpty() -> Result.failure(Exception("nothing says \"$label\". On screen: " + all.map { it.label }.distinct().take(60)))
            i != null -> found.getOrNull(i - 1)?.let { Result.success(it) } ?: Result.failure(Exception("only ${found.size} say \"$label\""))
            found.size > 1 -> Result.failure(Exception("${found.size} things say \"$label\" (at ${found.map { "${it.x.toInt()},${it.y.toInt()}" }}): add #1, #2…"))
            else -> Result.success(found[0])
        }
    }
}

/**
 * Plays files/demo.txt, one line a step (see scripts/showcase/README.md). Logs DONE, or
 * FAILED and why, under the tag Demo.
 */
class DemoReceiver : BroadcastReceiver() {
    private class Op(val at: Double, val f: List<String>)
    private class Failed(message: String) : Exception(message)

    override fun onReceive(context: Context, intent: Intent) {
        val lines = File(context.filesDir, "demo.txt").readLines().map(::words).filter { it.isNotEmpty() && !it[0].startsWith("#") }
        CoroutineScope(Dispatchers.Main).launch {
            try { play(Graph.get(context), lines) } catch (e: Exception) { DemoTime.slow(1.0); Log.i(TAG, "FAILED: ${e.message}") }
        }
    }

    /** Split at spaces, but not within "quotes". */
    private fun words(line: String) = Regex(""""([^"]*)"([#@]\S+)?|\S+""").findAll(line.trim())
        .map { m -> if (m.value.startsWith('"')) m.groupValues[1] + m.groupValues[2] else m.value }.toList()

    private suspend fun play(graph: Graph, lines: List<List<String>>) {
        var slow = 1.0; var end = 0.0
        val ops = mutableListOf<Op>()
        for (l in lines) when (l[0]) {
            "slow" -> slow = l[1].toDouble()
            "at" -> ops += Op(l[1].toDouble(), l.drop(2))
            "end" -> end = l[1].toDouble()
            "hold", "run" -> ops += Op(0.0, l)
            "presets" -> { Demo.presetSeconds = l[1].toDouble(); Demo.presets = l.drop(2) }
            "before" -> before(graph, l.drop(1))
            else -> throw Failed("unknown step ${l[0]}")
        }
        // Stand the song still from the first frame, not just once filming starts.
        ops.filter { it.at == 0.0 && it.f[0] in listOf("hold", "run") }.forEach { hold(graph, it.f[1].ms()) }
        delay(700)
        if (end > 0) film(graph, slow, end, ops) else Log.i(TAG, "DONE")
    }

    private fun String.ms() = (toDouble() * 1000).toLong()

    /** Gets to where the film starts, in real time. */
    private suspend fun before(graph: Graph, f: List<String>) {
        when (f[0]) {
            "tap" -> { val s = wait(f[1]); touch(s, listOf(MotionEvent.ACTION_DOWN)); delay(60); touch(s, listOf(MotionEvent.ACTION_UP)); delay(900) }
            // drag TARGET DX% DY% SECONDS, slow to a stop so nothing's flung
            "drag" -> {
                val s = wait(f[1]); val main = DemoFind.windows().first { it.width > 500 }
                val dx = f[2].removeSuffix("%").toFloat() / 100 * main.width; val dy = f[3].removeSuffix("%").toFloat() / 100 * main.height
                val down = SystemClock.uptimeMillis(); val dur = f[4].ms()
                send(s.view, MotionEvent.ACTION_DOWN, down, down, s.x, s.y)
                do {
                    delay(8)
                    val now = SystemClock.uptimeMillis(); val p = ((now - down).toFloat() / dur).coerceAtMost(1f)
                    send(s.view, MotionEvent.ACTION_MOVE, down, now, s.x + dx * p, s.y + dy * p)
                } while (p < 1f)
                repeat(12) { delay(16); send(s.view, MotionEvent.ACTION_MOVE, down, SystemClock.uptimeMillis(), s.x + dx, s.y + dy) }
                send(s.view, MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), s.x + dx, s.y + dy)
                delay(600)
            }
            "wait" -> wait(f[1])
            "sleep" -> delay(f[1].ms())
            // Each person's choices, where the pictures want something other than the usual.
            "settings" -> graph.settings.run {
                setTheme(f[1]); setLibraryGrid(true); setPlaylistSortDefault(TrackOrder(TrackSort.CUSTOM))
                graph.wrappedSeen.mark(f[2].toInt()); graph.visPrefs.setShowStats(false)
            }
            "pause" -> if (graph.player.ui.value.showPause) graph.player.playPause()
            // Just now, so they come after the playlists were made: Recent goes by either.
            "plays" -> { val now = System.currentTimeMillis(); graph.playlistPlays.take(graph.user.value!!, f.drop(1).withIndex().associate { (i, id) -> id to now - (i + 1) * 100L }) }
            else -> throw Failed("unknown step before ${f[0]}")
        }
    }

    private suspend fun wait(target: String): DemoFind.Spot {
        val until = SystemClock.uptimeMillis() + 15_000
        while (true) {
            val r = DemoFind.find(target)
            r.getOrNull()?.let { return it }
            if (SystemClock.uptimeMillis() > until) throw Failed(r.exceptionOrNull()!!.message!!)
            delay(200)
        }
    }

    private var pressed = 0L
    private fun touch(s: DemoFind.Spot, actions: List<Int>) {
        val now = SystemClock.uptimeMillis()
        for (a in actions) { if (a == MotionEvent.ACTION_DOWN) pressed = now; send(s.view, a, pressed, now, s.x, s.y) }
    }

    private suspend fun film(graph: Graph, slow: Double, end: Double, ops: List<Op>) {
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        val live = mutableMapOf<Op, Live>()
        flash(true)
        DemoTime.slow(slow)
        var t0 = 0L
        var frames = 0
        val ch = Choreographer.getInstance()
        ch.postFrameCallback(object : Choreographer.FrameCallback {
            override fun doFrame(n: Long) {
                try {
                    if (++frames == MARK) { flash(false); t0 = DemoTime.virt(n); Demo.wave = { it - t0 } }
                    if (frames >= MARK) {
                        val t = (DemoTime.virt(n) - t0) / 1e9
                        for (op in ops) if (t >= op.at) step(graph, op, t - op.at, live)
                        if (t >= end) { flash(true); DemoTime.slow(1.0); done.complete(Unit); return }
                    }
                    ch.postFrameCallback(this)
                } catch (e: Exception) { done.completeExceptionally(e) }
            }
        })
        done.await()
        delay(1000)
        flash(false)
        Log.i(TAG, "DONE")
    }

    private class Live(val spot: DemoFind.Spot?, val down: Long) { var done = false }

    private fun step(graph: Graph, op: Op, t: Double, live: MutableMap<Op, Live>) {
        val f = op.f
        when (f[0]) {
            "hold" -> if (op !in live) { live[op] = Live(null, 0); hold(graph, f[1].ms()) }
            "run" -> if (op !in live) { live[op] = Live(null, 0); run(f[1].ms()) }
            // Something the film is there to show: without it, it fails.
            "see" -> if (op !in live) {
                live[op] = Live(null, 0)
                val all = DemoFind.all().map { it.label }
                if (all.none { it.matches(Regex(f[1])) }) throw Failed("at ${op.at}: nothing on screen like ${f[1]}: ${all.distinct().take(60)}")
            }
            "tap" -> gesture(op, t, 0.07, live) { Offset.Zero }
            // drag TARGET DX% DY% SECONDS [HELD FIRST]
            "drag" -> {
                val dur = f[4].toDouble(); val hold = f.getOrNull(5)?.toDouble() ?: 0.0
                val main = DemoFind.windows().first { it.width > 500 }
                val by = Offset(f[2].removeSuffix("%").toFloat() / 100 * main.width, f[3].removeSuffix("%").toFloat() / 100 * main.height)
                gesture(op, t, dur + hold, live) {
                    val p = ((it - hold) / dur).coerceIn(0.0, 1.0)
                    by * (p * p * p * (10 + p * (-15 + 6 * p))).toFloat() // minimum jerk: how a hand moves
                }
            }
            else -> throw Failed("unknown step at ${op.at}: ${f[0]}")
        }
    }

    private fun gesture(op: Op, t: Double, dur: Double, live: MutableMap<Op, Live>, by: (Double) -> Offset) {
        val now = DemoTime.virt() / 1_000_000
        val l = live[op]
        if (l == null) {
            val s = DemoFind.find(op.f[1]).getOrElse { throw Failed("at ${op.at}: ${it.message}") }
            live[op] = Live(s, now)
            send(s.view, MotionEvent.ACTION_DOWN, now, now, s.x, s.y)
        } else if (!l.done) {
            val s = l.spot!!
            val p = by(t.coerceAtMost(dur))
            send(s.view, MotionEvent.ACTION_MOVE, l.down, now, s.x + p.x, s.y + p.y)
            if (t >= dur) { l.done = true; send(s.view, MotionEvent.ACTION_UP, l.down, now + 1, s.x + p.x, s.y + p.y) }
        }
    }

    private fun send(v: View, action: Int, down: Long, now: Long, x: Float, y: Float) {
        val o = IntArray(2).also(v::getLocationOnScreen)
        val e = MotionEvent.obtain(down, now, action, x - o[0], y - o[1], 0)
        e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        v.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun current(graph: Graph) = graph.player.ui.value.let { it.queue.getOrNull(it.index)?.key?.toString() }

    /** Holds this song at [ms]; any other plays from its start. */
    private fun hold(graph: Graph, ms: Long) {
        val home = current(graph); var other: String? = null; var from = 0L
        Demo.position = {
            val c = current(graph)
            if (c == home) { other = null; ms } else { if (c != other) { other = c; from = DemoTime.virt() }; (DemoTime.virt() - from) / 1_000_000 }
        }
    }

    private fun run(ms: Long) { val from = DemoTime.virt(); Demo.position = { ms + (DemoTime.virt() - from) / 1_000_000 } }

    /** A magenta strip in the status bar (cropped off), to find the film's start and end. */
    private fun flash(on: Boolean) {
        val v = DemoFind.windows().last { it.width > 500 } // the visualiser is a window in front of the app
        v.overlay.clear()
        if (on) v.overlay.add(ColorDrawable(Color.MAGENTA).apply { setBounds(0, 0, v.width, 100) })
        v.invalidate()
    }

    private companion object { const val TAG = "Demo"; const val MARK = 60 }
}
