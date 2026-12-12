package eu.bradshaw.seidr.share

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import eu.bradshaw.seidr.Graph

/** Let in or Not now, on a request's notification. */
class ShareReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Graph.get(context).share.answer(intent.data?.schemeSpecificPart ?: return, intent.getBooleanExtra(LET_IN, false))
    }

    companion object { const val LET_IN = "let_in" }
}
