package eu.bradshaw.seidr.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Whether Android Auto is connected, from Android Auto itself, as `androidx.car.app`'s CarConnection asks it.
 * The session's controllers don't say: the car's appears with the first button pressed there, goes after five
 * minutes without one, and stays a while when it's unplugged.
 */
class CarSignal(private val context: Context, private val scope: CoroutineScope, private val changed: (Boolean?) -> Unit) {
    private val receiver = object : BroadcastReceiver() {
        // Anyone can send this, so it's only ever a reason to look.
        override fun onReceive(context: Context, intent: Intent) = look()
    }

    private var looking: Job? = null

    fun start() {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(UPDATED), ContextCompat.RECEIVER_EXPORTED)
        look()
    }

    fun close() = context.unregisterReceiver(receiver)

    private fun look() {
        // An older answer mustn't come after a newer one.
        looking?.cancel()
        looking = scope.launch { changed(withContext(Dispatchers.IO) { connected() }) }
    }

    /** Null: there's no Android Auto here to ask. */
    private fun connected(): Boolean? = try {
        context.contentResolver.query(STATE, arrayOf(COLUMN), null, null, null)?.use { c ->
            val column = c.getColumnIndex(COLUMN)
            if (column < 0 || !c.moveToNext()) null else c.getInt(column) != 0
        }
    } catch (e: RuntimeException) {
        Log.w("Car", "couldn't ask Android Auto: $e")
        null
    }

    private companion object {
        const val UPDATED = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"
        const val COLUMN = "CarConnectionState"
        val STATE: Uri = Uri.Builder().scheme("content").authority("androidx.car.app.connection").build()
    }
}

/** Whether a car's connected, and when one has just been: none was there, and now one is, however soon after the last. Pure (`CarArrivalsTest`). */
class CarArrivals {
    var there = false
        private set

    /** [signal]: what [CarSignal] says, which counts over [controller], whether the car has one on the session. True: it's just arrived. */
    fun arrived(signal: Boolean?, controller: Boolean): Boolean {
        val now = signal ?: controller
        return (now && !there).also { there = now }
    }
}
