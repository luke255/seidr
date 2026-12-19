package eu.bradshaw.seidr.ui.player

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Group
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.share.Nearby
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.accounts.UserAvatar
import eu.bradshaw.seidr.ui.components.rememberRefusal

/**
 * Listening together (`share`): who's in this device's queue, or else whose could
 * be joined. In someone's queue there's only who's there, and the way out.
 * Which device plays is another matter: that's [DevicesDialog].
 */
@Composable
fun TogetherDialog(onDismiss: () -> Unit) {
    val share = LocalActions.current.graph.share
    val joined by share.joined.collectAsStateWithLifecycle()
    val members by share.members.collectAsStateWithLifecycle()
    val j = joined
    // Let in while this was up: done here, and it shouldn't turn into a way out under their finger.
    val asked = remember { j == null }
    LaunchedEffect(j != null) { if (asked && j != null) onDismiss() }
    if (asked && j != null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Group, null) },
        title = { Text(if (j != null) stringResource(R.string.share_with, j.user) else stringResource(R.string.share_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when {
                    j != null -> for (u in j.others) PersonRow(u, null)
                    members.isNotEmpty() -> {
                        Text(stringResource(R.string.share_yours), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
                        for (m in members) PersonRow(m.user, null) {
                            IconButton(onClick = { share.remove(m.session) }) { Icon(Icons.Filled.Close, stringResource(R.string.kids_remove_description, m.user)) }
                        }
                    }
                    else -> Joinable()
                }
            }
        },
        confirmButton = {
            if (j != null) TextButton(onClick = { share.leave(); onDismiss() }) { Text(stringResource(R.string.share_leave)) }
            else if (members.isNotEmpty()) TextButton(onClick = { share.leave(); onDismiss() }) { Text(stringResource(R.string.share_stop)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
    )
}

/** People near enough to join: playing on this Wi-Fi, or in Bluetooth range. */
@Composable
private fun Joinable() {
    val graph = LocalActions.current.graph
    val share = graph.share
    LaunchedEffect(Unit) { runCatching { graph.library.refreshPlaylists() } }
    val lists by graph.library.allPlaylists.collectAsStateWithLifecycle()
    val asking by share.asking.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        share.look(true, hard = true)
        onPauseOrDispose { share.look(false, hard = true) }
    }
    val near by share.near.collectAsStateWithLifecycle()
    val around by graph.connect.around.collectAsStateWithLifecycle()
    val listed = remember(lists, around, near) { share.everyone(lists.orEmpty()).filter { s -> s.deviceId in around || near.any { it.deviceId == s.deviceId } } }
    val people = listed + near.filter { n -> listed.none { it.deviceId == n.deviceId } }
    val shown = people + listOfNotNull(asking).filter { a -> people.none { it.deviceId == a.deviceId } }
    if (shown.isEmpty()) Text(stringResource(R.string.share_nobody), color = MaterialTheme.colorScheme.onSurfaceVariant)
    for (s in shown) {
        val waiting = asking?.deviceId == s.deviceId
        val refusal = rememberRefusal(s.deviceId)
        PersonRow(s.user, if (waiting) stringResource(R.string.share_asking, s.user) else refusal ?: s.device, isError = !waiting && refusal != null,
            onClick = { if (waiting) share.stopAsking() else if (asking == null) share.ask(s) }) {
            if (waiting) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            else Text(stringResource(R.string.share_ask), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
    NearHelp()
}

/** What's in the way of finding people over Bluetooth, if anything is. */
@Composable
private fun NearHelp() {
    val context = LocalContext.current
    if (!remember { Nearby.supported(context) }) return
    var missing by remember { mutableStateOf(Nearby.missing(context)) }
    var on by remember { mutableStateOf(true) }
    // Either may be changed outside the app while this is up.
    LifecycleResumeEffect(Unit) {
        missing = Nearby.missing(context)
        on = Nearby.on(context)
        onPauseOrDispose {}
    }
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { missing = Nearby.missing(context); on = Nearby.on(context) }
    if (missing.isEmpty() && on) return
    Text(stringResource(if (missing.isNotEmpty()) R.string.share_near_permission else R.string.share_near_off),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp))
    if (missing.isNotEmpty()) TextButton(onClick = { allow.launch(missing.toTypedArray()) }) { Text(stringResource(R.string.devices_allow)) }
}

@Composable
private fun PersonRow(user: String, sub: String?, onClick: (() -> Unit)? = null, isError: Boolean = false, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        UserAvatar(LocalActions.current.graph, user, Modifier.size(32.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(user, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}
