package eu.bradshaw.seidr.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.accounts.UserAvatar
import eu.bradshaw.seidr.ui.focusRing

/** Everyone asking to join this device's queue, each answered on their own. Closing it answers nobody: it's still in the notification. */
@Composable
fun JoinRequests() {
    val graph = LocalActions.current.graph
    val requests by graph.share.requests.collectAsStateWithLifecycle()
    if (requests.isEmpty()) return
    AlertDialog(
        // Only an answer closes it: a tap meant for what was under it shouldn't turn anyone away.
        onDismissRequest = {},
        properties = DialogProperties(dismissOnClickOutside = false),
        icon = { Icon(Icons.Filled.GroupAdd, null) },
        title = null,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                for (r in requests) Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        UserAvatar(graph, r.user, Modifier.size(40.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.share_request, r.user), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface)
                            Text(stringResource(if (r.kid) R.string.share_request_kid else R.string.share_request_all), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        TextButton(onClick = { graph.share.answer(r.session, false) }) { Text(stringResource(R.string.share_not_now)) }
                        Button(onClick = { graph.share.answer(r.session, true) }, Modifier.focusRing(ButtonDefaults.shape)) { Text(stringResource(R.string.share_let_in)) }
                    }
                }
            }
        },
        confirmButton = {},
    )
}
