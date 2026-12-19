package eu.bradshaw.seidr.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.focusRing

/** Something's been picked while the music's on another of this person's devices (`share/Own`): for here, or there? */
@Composable
fun PlayWhere() {
    val own = LocalActions.current.graph.own
    val question by own.question.collectAsStateWithLifecycle()
    val q = question ?: return
    AlertDialog(
        onDismissRequest = { own.answer(null) },
        icon = { Icon(Icons.Filled.Devices, null) },
        title = { Text(stringResource(R.string.own_ask_title)) },
        text = { Text(stringResource(R.string.own_ask_text, q.device)) },
        confirmButton = { Button(onClick = { own.answer(true) }, Modifier.focusRing(ButtonDefaults.shape)) { Text(stringResource(R.string.own_ask_here)) } },
        dismissButton = { TextButton(onClick = { own.answer(false) }) { Text(stringResource(R.string.own_ask_there, q.device)) } },
    )
}
