package eu.bradshaw.seidr.update

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.FileProvider
import eu.bradshaw.seidr.BuildConfig
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.MainActivity
import eu.bradshaw.seidr.ui.isTv
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Self-update from GitHub Releases. UPDATE_URL (app/build.gradle.kts) names
 * the latest release's version.json, which `scripts/release.sh` uploads with
 * the APK. When its versionCode is newer than ours, the APK is downloaded,
 * checked against its sha256, and offered in a dialog (`UpdateDialog`). Only "Install" hands it
 * to PackageInstaller, so Play Protect's scan never appears unannounced. The
 * system may ask once more (see UpdateReceiver) and checks the signature
 * matches the installed app.
 *
 * On a TV the system's own installer does it instead ([hand]): an update there
 * takes a while, with Seiðr gone and not opening, and that installer fills the
 * screen with how it's going, then Done and Open. It can't take the profile, so
 * Android compiles the new version the next time the TV's in standby.
 *
 * Automatic checks can be turned off in Settings (`Settings.autoUpdate`);
 * Settings → Check for updates always works.
 *
 * Betas (`Settings.betas`, per device) are GitHub prereleases, which "latest"
 * never names, so with them on the check reads the list of releases instead
 * (RELEASES_URL) and takes the newest of either kind (`Versions.newest`). It
 * only ever goes up: turning betas off leaves a beta in place until a newer
 * release comes out.
 */
object Updater {
    const val ACTION_INSTALL_STATUS = "eu.bradshaw.seidr.INSTALL_STATUS"
    const val EXTRA_VERSION_NAME = "versionName"

    private const val TAG = "Updater"
    private const val THROTTLE_MS = 30 * 60_000L

    /**
     * The newest version the last check found, or null. Shown as a star on the
     * Settings icon. Never cleared: installing it restarts the process.
     */
    val available = MutableStateFlow<String?>(null)

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var busy = false
    private var lastCheck = 0L
    private val main = Handler(Looper.getMainLooper())

    /** A downloaded, verified update waiting for the user's answer. On disk, not in memory: the APK is large. */
    class Ready internal constructor(internal val code: Long, val versionName: String, internal val apk: File, internal val profile: File?, val notes: String?)

    private val _ready = MutableStateFlow<Ready?>(null)
    /** What `UpdateDialog` offers, for as long as it's unanswered. */
    val ready: StateFlow<Ready?> = _ready.asStateFlow()

    /** There's one, held back for being on mobile data: looked at again as soon as it isn't, whatever the throttle. */
    @Volatile private var held = false

    // Main thread only.
    private var declined = 0L // "Later" holds until a newer version or a new process
    private var refreshing = false

    /**
     * Cheap to call on every resume: at most one check per 30 minutes per
     * process, and none while an update waits for an answer.
     */
    fun check(activity: Activity) {
        if (BuildConfig.UPDATE_URL.isEmpty()) return
        if (!Graph.get(activity).settings.autoUpdate.value) return
        if (_ready.value != null) return
        val now = SystemClock.elapsedRealtime()
        val freed = held && !activity.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
        if (busy || (lastCheck != 0L && now - lastCheck < THROTTLE_MS && !freed)) return
        held = false
        lastCheck = now
        busy = true
        val app = activity.applicationContext
        executor.execute {
            try {
                run(app)
            } catch (e: Exception) {
                Log.w(TAG, "update check failed: $e") // offline is normal; the next resume tries again
                lastCheck = 0L
            } finally {
                busy = false
            }
        }
    }

    /**
     * Betas were switched on or off: forget what the last check found (it may
     * be a beta that's no longer wanted) and check again on the next resume.
     */
    fun channelChanged() {
        _ready.value = null
        available.value = null
        declined = 0L
        lastCheck = 0L
    }

    private fun run(context: Context) {
        val update = fetch(context, skip = declined, asked = false) ?: return
        main.post {
            if (!refreshing) _ready.value = update // else Settings' check is installing it already
        }
    }

    /**
     * Settings → "Check for updates": checks now, whatever the
     * throttle or an earlier "Later", and installs a newer version straight
     * away, since the user just asked for it. [done] gets the version being
     * installed, or null when there's nothing newer or the check failed.
     */
    fun refresh(activity: Activity, done: (String?) -> Unit) {
        if (BuildConfig.UPDATE_URL.isEmpty()) return done(null)
        refreshing = true
        val waiting = _ready.value
        _ready.value = null
        lastCheck = SystemClock.elapsedRealtime()
        val app = activity.applicationContext
        // The single-thread executor runs this after any check in flight.
        executor.execute {
            val update = try {
                waiting ?: fetch(app, skip = 0L, asked = true)?.also { Log.i(TAG, "refresh: installing ${it.versionName}") }
            } catch (e: Exception) {
                Log.w(TAG, "refresh: update check failed: $e")
                null
            }
            val installing = update != null && (isTv(app) || try {
                install(app, update)
                true
            } catch (e: Exception) {
                Log.w(TAG, "refresh: install failed: $e")
                false
            })
            main.post {
                refreshing = false
                // Only from the front may it open another screen: otherwise it's offered next time.
                if (update != null && isTv(app)) { if (MainActivity.inForeground) hand(app, update) else _ready.value = update }
                // It's still there to be had.
                else if (!installing && waiting != null) _ready.value = waiting
                done(if (installing) update?.versionName else null)
            }
        }
    }

    /**
     * Downloads and verifies a version newer than ours (and than [skip]), or null. Unless the user
     * [asked], not on mobile data: the star on Settings says there's one, and it's offered on Wi-Fi.
     */
    private fun fetch(context: Context, skip: Long, asked: Boolean): Ready? {
        val versionUrl = (if (Graph.get(context).settings.betas.value) newestListed() else null) ?: URI(BuildConfig.UPDATE_URL)
        val info = JSONObject(String(get(versionUrl) { it.readBytes() }, Charsets.UTF_8))
        val code = info.getLong("versionCode")
        if (code <= BuildConfig.VERSION_CODE) return null
        if (info.optInt("minSdk", 0) > Build.VERSION.SDK_INT) return null
        val versionName = info.optString("versionName")
        // The star on the Settings icon, which stays through "Later".
        available.value = versionName
        if (code == skip) return null
        if (!asked && context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) { held = true; return null }
        Log.i(TAG, "update available: $versionName ($code)")

        // Required: a version.json without a checksum is refused, not trusted.
        val apk = File(folder(context).apply { mkdirs() }, "update.apk")
        download(versionUrl.resolve(info.getString("apk")), apk, info.optString("sha256"))
        // Nice to have: it only makes the new version quick from the start.
        // It's in the format Android 12 reads; one before compiles from the APK's own copy, in its own time.
        val profile = info.optString("profile").takeIf { it.isNotEmpty() && Build.VERSION.SDK_INT >= 31 && !isTv(context) }?.let { url ->
            val file = File(folder(context), "update.dm")
            try {
                file.also { download(versionUrl.resolve(url), it, info.optString("profileSha256")) }
            } catch (e: IOException) {
                Log.w(TAG, "no profile: $e")
                null
            }
        }
        return Ready(code, versionName, apk, profile, info.optString("notes").takeIf { it.isNotBlank() })
    }

    /**
     * The newest release's version.json, betas included, if it's newer than
     * us; else null, and the stable check (which can't name a beta) goes ahead.
     * GitHub allows 60 unauthenticated API calls an hour per address, plenty at
     * one check per 30 minutes per device.
     */
    private fun newestListed(): URI? = try {
        val list = String(get(URI(BuildConfig.RELEASES_URL), accept = "application/vnd.github+json") { it.readBytes() }, Charsets.UTF_8)
        Versions.newest(list, BuildConfig.VERSION_CODE.toLong())?.let(::URI)
    } catch (e: Exception) {
        Log.w(TAG, "couldn't list releases, so no betas this time: $e")
        null
    }

    /** Where a download waits to be installed: the only part of the cache the system's installer can be shown. */
    private fun folder(context: Context) = File(context.cacheDir, "update")

    /** An update has landed: what it was installed from can go. */
    fun tidy(context: Context) {
        folder(context).deleteRecursively()
        // Where it was kept up to 1.18.
        for (name in listOf("update.apk", "update.dm")) File(context.cacheDir, name).delete()
    }

    /** Saves [from] as [to], or throws and leaves nothing if it isn't exactly what [sha256] says. */
    private fun download(from: URI, to: File, sha256: String) {
        val md = MessageDigest.getInstance("SHA-256")
        get(from) { input ->
            to.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
        }
        if (sha256.isEmpty() || !md.digest().joinToString("") { "%02x".format(it) }.equals(sha256, ignoreCase = true)) {
            to.delete()
            throw IOException(if (sha256.isEmpty()) "version.json has no checksum for $from" else "$from doesn't match its checksum")
        }
    }

    /** The dialog's Install. Main thread. */
    fun accept(context: Context, update: Ready) {
        _ready.value = null
        val app = context.applicationContext
        if (isTv(app)) return hand(app, update)
        executor.execute {
            try {
                install(app, update)
            } catch (e: Exception) {
                Log.w(TAG, "install failed: $e")
            }
        }
    }

    /** The dialog's Later. Main thread. */
    fun decline(update: Ready) {
        _ready.value = null
        declined = update.code
    }

    /** Opens the system's installer on [update] (a TV). It asks once more, then shows the rest. Main thread. */
    private fun hand(context: Context, update: Ready) {
        val apk = FileProvider.getUriForFile(context, "${context.packageName}.files", update.apk)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(apk, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, context.packageName)
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no installer here, so it goes without: $e")
            executor.execute { runCatching { install(context, update) }.onFailure { Log.w(TAG, "install failed: $it") } }
        }
    }

    private fun install(context: Context, update: Ready) {
        val installer = context.packageManager.packageInstaller
        // A session left over from an update that was declined or interrupted.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            // Once this app is the installer of record (after its first
            // self-update), the system may skip the confirmation entirely.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            // The profile must have the APK's name.
            for ((name, file) in listOf("base.apk" to update.apk, "base.dm" to update.profile)) {
                if (file == null) continue
                session.openWrite(name, 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out, 1 shl 16) }
                    session.fsync(out)
                }
            }
            val status = Intent(context, UpdateReceiver::class.java)
                .setAction(ACTION_INSTALL_STATUS)
                .putExtra(EXTRA_VERSION_NAME, update.versionName)
            // Mutable: the installer adds the status and confirmation intent as extras.
            val pending = PendingIntent.getBroadcast(context, id, status, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pending.intentSender)
        }
    }

    private fun <T> get(uri: URI, accept: String? = null, read: (InputStream) -> T): T {
        val c = uri.toURL().openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            c.useCaches = false
            c.setRequestProperty("Cache-Control", "no-cache")
            accept?.let { c.setRequestProperty("Accept", it) }
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} for $uri")
            return c.inputStream.use(read)
        } finally {
            c.disconnect()
        }
    }
}
