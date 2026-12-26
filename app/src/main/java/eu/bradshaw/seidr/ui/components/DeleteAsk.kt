package eu.bradshaw.seidr.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.sync.DeletionRules
import eu.bradshaw.seidr.sync.Notifications
import eu.bradshaw.seidr.ui.LocalActions

/** A sync would delete most of the downloads: do they want that? Closing it leaves them here, and asks again next time. */
@Composable
fun DeleteAsk() {
    val graph = LocalActions.current.graph
    val all by graph.losses.held.collectAsStateWithLifecycle()
    val me by graph.settings.active.collectAsStateWithLifecycle()
    var later by rememberSaveable { mutableStateOf<Int?>(null) }
    val held = me?.takeIf { !it.config.isKid }?.let { all[it.id] }?.takeIf { it.answer == null } ?: return
    LaunchedEffect(held) { Notifications.clearDeleteAsk(graph.app) }
    val question = held.songs.hashCode()
    if (later == question) return
    AlertDialog(
        onDismissRequest = { later = question },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(pluralStringResource(R.plurals.downloads_ask_title, held.songs.size, held.songs.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.downloads_ask_text))
                if (held.from.isNotEmpty()) Text(stringResource(R.string.downloads_ask_from, held.from.joinToString()))
            }
        },
        dismissButton = {
            TextButton(onClick = { graph.sync.answer(held, DeletionRules.Answer.DELETE) }) { Text(stringResource(R.string.playlist_delete_confirm)) }
        },
        confirmButton = {
            TextButton(onClick = { graph.sync.answer(held, DeletionRules.Answer.KEEP) }) { Text(stringResource(R.string.downloads_ask_keep)) }
        },
    )
}
