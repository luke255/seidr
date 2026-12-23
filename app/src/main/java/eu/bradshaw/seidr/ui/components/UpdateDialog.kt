package eu.bradshaw.seidr.ui.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.BuildConfig
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.ui.firstFocus
import eu.bradshaw.seidr.update.Updater

/** A downloaded update, waiting for Install or Later (`Updater`), over whatever's on screen, signed in or not. */
@Composable
fun UpdateDialog() {
    val ready by Updater.ready.collectAsStateWithLifecycle()
    val update = ready ?: return
    // Opens over the offer and comes back to it: it's still waiting for its answer.
    var reading by rememberSaveable(update.versionName) { mutableStateOf(false) }
    if (reading && update.notes != null) UpdateNotes(update.versionName, update.notes) { reading = false }
    else Offer(update, onNotes = { reading = true })
}

@Composable
private fun Offer(update: Updater.Ready, onNotes: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = {}, // a tap outside, or Back, shouldn't count as an answer
        title = { Text(stringResource(R.string.update_offer_title, stringResource(R.string.app_name))) },
        text = { Text(stringResource(R.string.update_offer_text, update.versionName, BuildConfig.VERSION_NAME)) },
        confirmButton = {
            TextButton(onClick = { Updater.accept(context, update) }, modifier = Modifier.firstFocus()) { Text(stringResource(R.string.update_install)) }
        },
        dismissButton = {
            if (update.notes != null) TextButton(onClick = onNotes) { Text(stringResource(R.string.update_whats_new)) }
            TextButton(onClick = { Updater.decline(update) }) { Text(stringResource(R.string.update_later)) }
        },
    )
}

@Composable
private fun UpdateNotes(version: String, notes: String, onDone: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.update_whats_new_title, version)) },
        text = {
            LazyColumn {
                // A line per change, focusable, so a remote can step through them.
                items(notes.lines().filter { it.isNotBlank() }) { change ->
                    Row(Modifier.fillMaxWidth().focusable().padding(vertical = 4.dp)) {
                        if (change.startsWith("• ")) Text("•  ")
                        Text(change.removePrefix("• "))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone, modifier = Modifier.firstFocus()) { Text(stringResource(android.R.string.ok)) } },
    )
}
