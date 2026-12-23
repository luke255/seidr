package eu.bradshaw.seidr.connect

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import eu.bradshaw.seidr.data.apart

/**
 * Follows what found mDNS services say about themselves. Main thread, callbacks too.
 *
 * Android 14 tells us when one changes. Before, each has to be asked, one at a time (a second
 * question while one's open is refused), so they're queued and asked again now and then.
 */
class ServiceWatcher(private val context: Context, private val nsd: NsdManager) {
    /** One service being followed, until [stop]. */
    interface Watch { fun stop() }

    private val main = Handler(Looper.getMainLooper())

    /** Null if it can't be followed. [failed]: nor can it after all. */
    fun watch(info: NsdServiceInfo, updated: (NsdServiceInfo) -> Unit, lost: () -> Unit, failed: () -> Unit): Watch? =
        if (Build.VERSION.SDK_INT >= 34) follow(info, updated, lost, failed) else Asked(info, updated).also { it.ask() }

    @RequiresApi(34)
    private fun follow(info: NsdServiceInfo, updated: (NsdServiceInfo) -> Unit, lost: () -> Unit, failed: () -> Unit): Watch? {
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(error: Int) = failed()
            override fun onServiceUpdated(info: NsdServiceInfo) = updated(info)
            override fun onServiceLost() = lost()
            override fun onServiceInfoCallbackUnregistered() {}
        }
        return runCatching { nsd.registerServiceInfoCallback(info, context.mainExecutor, callback) }.map {
            object : Watch { override fun stop() { runCatching { nsd.unregisterServiceInfoCallback(callback) } } }
        }.getOrNull()
    }

    // --- Before Android 14 -----------------------------------------------------------

    private var asker = nsd
    private val queue = ArrayDeque<Asked>()
    private var asking: Any? = null

    private inner class Asked(val info: NsdServiceInfo, val updated: (NsdServiceInfo) -> Unit) : Watch {
        var stopped = false
        fun ask() { if (!stopped && this !in queue) { queue += this; next() } }
        override fun stop() { stopped = true; queue -= this }
    }

    @Suppress("DEPRECATION")
    private fun next() {
        if (asking != null) return
        val one = queue.removeFirstOrNull() ?: return
        val turn = Any()
        asking = turn
        fun done(answer: NsdServiceInfo?) {
            if (asking !== turn) return
            main.removeCallbacksAndMessages(turn)
            asking = null
            if (!one.stopped) {
                answer?.let(one.updated)
                main.postDelayed({ one.ask() }, if (answer != null) AGAIN_MS else RETRY_MS)
            }
            next()
        }
        // One that has gone may never answer, and holds up everyone after it: start afresh without it.
        main.postAtTime({ asker = context.apart().getSystemService(NsdManager::class.java); done(null) }, turn, android.os.SystemClock.uptimeMillis() + ANSWER_MS)
        runCatching {
            asker.resolveService(one.info, object : NsdManager.ResolveListener {
                override fun onServiceResolved(info: NsdServiceInfo) { main.post { done(info) } }
                override fun onResolveFailed(info: NsdServiceInfo, error: Int) { main.post { done(null) } }
            })
        }.onFailure { main.post { done(null) } }
    }

    private companion object {
        const val ANSWER_MS = 5_000L
        const val RETRY_MS = 3_000L
        /** Someone starting to use a TV, or leaving it, shows this long after at most. */
        const val AGAIN_MS = 15_000L
    }
}
