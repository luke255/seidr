package eu.bradshaw.seidr.ui.components

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.Demo
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.PermissionAsk
import eu.bradshaw.seidr.data.PermissionRules
import eu.bradshaw.seidr.data.Permissions
import eu.bradshaw.seidr.share.Nearby
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.LocalIsTv
import eu.bradshaw.seidr.ui.firstFocus

/** Permissions something on screen needs: which are [missing], and a way to [ask] for them. */
class Permission(val missing: Boolean, val ask: () -> Unit)

/**
 * Whether [wanted] (what isn't granted yet) is empty, kept up to date, with an Allow button's work:
 * Android asks, or if it's been told not to any more, its own settings for Seiðr open.
 * [onAnswer] hears whatever they said. What a granted one starts is up to `MainActivity.onResume`.
 */
@Composable
fun rememberPermission(wanted: () -> List<String>, onAnswer: () -> Unit = {}): Permission {
    val activity = LocalActivity.current
    val context = LocalContext.current
    var missing by remember { mutableStateOf(wanted()) }
    val askedAt = remember { longArrayOf(0) }
    // Or it was changed in Android's settings.
    LifecycleResumeEffect(Unit) { missing = wanted(); onPauseOrDispose {} }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        missing = wanted()
        val unasked = SystemClock.elapsedRealtime() - askedAt[0] < PermissionRules.UNASKED_MS
        if (unasked && missing.isNotEmpty() && activity != null && missing.none(activity::shouldShowRequestPermissionRationale)) {
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
        }
        onAnswer()
    }
    return Permission(missing.isNotEmpty()) {
        askedAt[0] = SystemClock.elapsedRealtime()
        launcher.launch(missing.toTypedArray())
    }
}

/** Says why, before Android asks. */
@Composable
private fun WhyDialog(title: String, text: String, onAllow: () -> Unit, onNotNow: () -> Unit) {
    AlertDialog(
        onDismissRequest = onNotNow,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onAllow, modifier = Modifier.firstFocus()) { Text(stringResource(R.string.devices_allow)) } },
        dismissButton = { TextButton(onClick = onNotNow) { Text(stringResource(R.string.vis_not_now)) } },
    )
}

/** What to do about [wanted] for [ask], as things are now. */
@Composable
private fun nextFor(graph: Graph, ask: PermissionAsk, wanted: List<String>, silent: Boolean = false): PermissionRules.Next {
    val activity = LocalActivity.current
    return PermissionRules.next(wanted.isNotEmpty() && Demo.devices == null, graph.settings.answered(ask),
        refused = activity != null && wanted.any(activity::shouldShowRequestPermissionRationale), silent)
}

/**
 * Nearby devices, for a server at home and the devices around: before the first login, or for someone
 * signed in already (their phone has just got Android 17). [onDone] once it's settled, whatever the answer.
 */
@Composable
fun NearbyDialog(graph: Graph, onDone: () -> Unit) {
    val context = LocalContext.current
    fun done() { graph.settings.setAnswered(PermissionAsk.NEARBY); onDone() }
    val lan = rememberPermission({ Permissions.lan(context) }, onAnswer = ::done)
    WhyDialog(stringResource(R.string.permission_nearby_title), stringResource(R.string.permission_nearby_text), onAllow = lan.ask, onNotNow = ::done)
}

/** Whether [NearbyDialog] has anything to say. */
@Composable
fun nearbyDue(graph: Graph): Boolean {
    val context = LocalContext.current
    return nextFor(graph, PermissionAsk.NEARBY, Permissions.lan(context)) != PermissionRules.Next.NOTHING
}

/**
 * Signed in: what's worth bringing up without being asked. [before] shows whatever else there is, and says if it did.
 * Listening together can wait for another day than those.
 */
@Composable
fun PermissionPrompts(graph: Graph, before: @Composable () -> Boolean) {
    var settled by remember { mutableStateOf(false) }
    var enough by rememberSaveable { mutableStateOf(false) }
    val nearby = !settled && nearbyDue(graph)
    if (nearby) NearbyDialog(graph) { settled = true }
    val asking = nearby || before()
    LaunchedEffect(asking) { if (asking) enough = true }
    if (!asking && !enough) TogetherPermissions(graph)
}

/** For queues shared with people close by, once there's someone on the server to share with. Not on a TV, which has no Bluetooth part in it. */
@Composable
private fun TogetherPermissions(graph: Graph) {
    val context = LocalContext.current
    val others by graph.share.othersHere.collectAsStateWithLifecycle(false)
    var settled by remember { mutableStateOf(false) }
    if (!others || settled || LocalIsTv.current || !graph.share.allowed) return
    val bluetooth = Nearby.missing(context)
    val notifications = if (graph.settings.answered(PermissionAsk.NOTIFICATIONS)) emptyList() else Permissions.notifications(context)
    val wanted = bluetooth + notifications
    fun done() {
        graph.settings.setAnswered(PermissionAsk.TOGETHER)
        if (notifications.isNotEmpty()) graph.settings.setAnswered(PermissionAsk.NOTIFICATIONS)
        settled = true
    }
    // On Android 17 "Nearby devices" is one answer for this and the local network.
    val oneAnswer = Build.VERSION.SDK_INT >= 37 && bluetooth.isNotEmpty()
    val allowed = Permissions.lan(context).isEmpty()
    if (oneAnswer && !allowed) return // they've said no to it
    val silent = notifications.isEmpty() && oneAnswer
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { done() }
    when (nextFor(graph, PermissionAsk.TOGETHER, wanted, silent)) {
        PermissionRules.Next.NOTHING -> {}
        PermissionRules.Next.JUST_ASK -> LaunchedEffect(Unit) { launcher.launch(wanted.toTypedArray()) }
        PermissionRules.Next.EXPLAIN -> WhyDialog(stringResource(R.string.permission_together_title), stringResource(R.string.permission_together_text),
            onAllow = { launcher.launch(wanted.toTypedArray()) }, onNotNow = ::done)
    }
}

/** Notifications, the first time something's set to download. */
@Composable
fun NotificationsDialog() {
    val actions = LocalActions.current
    if (!actions.downloadAsked) return
    val graph = actions.graph
    val context = LocalContext.current
    if (nextFor(graph, PermissionAsk.NOTIFICATIONS, Permissions.notifications(context)) == PermissionRules.Next.NOTHING) {
        LaunchedEffect(Unit) { actions.downloadAsked = false }
        return
    }
    fun done() { graph.settings.setAnswered(PermissionAsk.NOTIFICATIONS); actions.downloadAsked = false }
    val ask = rememberPermission({ Permissions.notifications(context) }, onAnswer = ::done)
    WhyDialog(stringResource(R.string.permission_notifications_title), stringResource(R.string.permission_notifications_text), onAllow = ask.ask, onNotNow = ::done)
}
