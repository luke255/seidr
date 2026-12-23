package eu.bradshaw.seidr.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * What Seiðr has reasons to ask Android's permission for. Each is explained once,
 * when it's needed, before Android asks; after that only a button someone presses asks again.
 */
enum class PermissionAsk(val key: String) {
    /** Nearby devices (Android 17), for a server on the home network, and Connect. */
    NEARBY("nearby"),
    /** For letting people close by into a queue: Bluetooth (Android 12), and notifications to say they're asking. */
    TOGETHER("together"),
    /** Notifications (Android 13), for how downloads are going. */
    NOTIFICATIONS("notifications"),
}

/** What to do about permissions that something could use (pure, tested). */
object PermissionRules {
    enum class Next { NOTHING, EXPLAIN, JUST_ASK }

    /**
     * [missing]: not granted. [answered]: explained before, whatever they said. [refused]: turned down when
     * Seiðr used to ask without explaining. [silent]: Android won't show anything, as it goes with one it has granted.
     */
    fun next(missing: Boolean, answered: Boolean, refused: Boolean, silent: Boolean = false): Next = when {
        !missing || answered || refused -> Next.NOTHING
        silent -> Next.JUST_ASK
        else -> Next.EXPLAIN
    }

    /** An answer this quick wasn't a person's: Android didn't ask, because it's been turned down for good. */
    const val UNASKED_MS = 400L
}

object Permissions {
    /** Notifications, if Android has a permission for them and it isn't granted. */
    fun notifications(context: Context): List<String> =
        if (Build.VERSION.SDK_INT < 33) emptyList() else missing(context, Manifest.permission.POST_NOTIFICATIONS)

    /** The local network, likewise. */
    fun lan(context: Context): List<String> =
        if (Build.VERSION.SDK_INT < 37) emptyList() else missing(context, Manifest.permission.ACCESS_LOCAL_NETWORK)

    private fun missing(context: Context, permission: String) =
        if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) emptyList() else listOf(permission)
}
