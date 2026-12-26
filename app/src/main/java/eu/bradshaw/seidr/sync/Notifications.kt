package eu.bradshaw.seidr.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import eu.bradshaw.seidr.MainActivity
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.share.ShareReceiver
import eu.bradshaw.seidr.share.Sharing

object Notifications {
    const val DOWNLOADS = "downloads"
    const val STORAGE = "storage"
    const val DOWNLOAD_ID = 2001
    const val STORAGE_ID = 2002
    const val DELETE_ASK_ID = 2006
    const val UPDATES = "app-updates"
    const val UPDATE_ID = 2003
    /** Android TV: Connect kept ready ([eu.bradshaw.seidr.connect.TvKeeper]). */
    const val READY = "ready"
    const val READY_ID = 2004

    /** Someone asking to join this device's queue ([joinRequest]); one for each. */
    private const val JOIN = "join"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(DOWNLOADS, context.getString(R.string.notif_channel_downloads), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(STORAGE, context.getString(R.string.notif_channel_storage), NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(UPDATES, context.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(READY, context.getString(R.string.login_idle_ready), NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel(JOIN, context.getString(R.string.share_channel), NotificationManager.IMPORTANCE_HIGH))
    }

    fun joinRequest(context: Context, r: Sharing.Request) {
        fun answer(letIn: Boolean) = PendingIntent.getBroadcast(
            context, if (letIn) 1 else 0,
            // The address is only there to tell one request's buttons from another's.
            Intent(context, ShareReceiver::class.java).setData("seidr-join:${r.session}".toUri()).putExtra(ShareReceiver.LET_IN, letIn),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, JOIN)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.share_request, r.user))
            .setContentText(context.getString(if (r.kid) R.string.share_request_kid else R.string.share_request_all))
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.share_let_in), answer(true))
            .addAction(0, context.getString(R.string.share_not_now), answer(false))
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(r.session, JOIN_ID, n) }
    }

    fun clearJoinRequest(context: Context, session: String) =
        context.getSystemService(NotificationManager::class.java).cancel(session, JOIN_ID)
    private const val JOIN_ID = 2005

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).putExtra("open", "downloads"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun downloading(context: Context, title: String, remaining: Int, progress: Int) =
        NotificationCompat.Builder(context, DOWNLOADS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.resources.getQuantityString(R.plurals.notif_downloading, remaining, remaining))
            .setContentText(title)
            .setProgress(100, progress, progress < 0)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp(context))
            .build()

    fun storageFull(context: Context, needMb: Long) {
        val n = NotificationCompat.Builder(context, STORAGE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.notif_storage_title))
            .setContentText(context.getString(R.string.notif_storage_text, needMb))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(STORAGE_ID, n) }
    }

    fun clearStorageFull(context: Context) =
        context.getSystemService(NotificationManager::class.java).cancel(STORAGE_ID)

    /** A sync would delete most of the downloads ([DeletionRules]): opening the app asks. */
    fun deleteAsk(context: Context, songs: Int) {
        val text = context.getString(R.string.downloads_ask_text)
        val n = NotificationCompat.Builder(context, STORAGE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.resources.getQuantityString(R.plurals.downloads_ask_title, songs, songs))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(DELETE_ASK_ID, n) }
    }

    fun clearDeleteAsk(context: Context) =
        context.getSystemService(NotificationManager::class.java).cancel(DELETE_ASK_ID)

    /** A self-update's install confirmation, for when it arrives with the app in the background. */
    fun updateReady(context: Context, confirm: Intent, versionName: String?) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        val tap = PendingIntent.getActivity(context, UPDATE_ID, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, UPDATES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.update_ready_title))
            .setContentText(versionName?.let { context.getString(R.string.update_ready_text, it) })
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        nm.notify(UPDATE_ID, n)
    }

    /** A leftover "update ready" is stale once the update has landed. */
    fun clearUpdate(context: Context) =
        context.getSystemService(NotificationManager::class.java).cancel(UPDATE_ID)
}
