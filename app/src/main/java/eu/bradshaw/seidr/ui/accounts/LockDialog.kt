package eu.bradshaw.seidr.ui.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.LocalInputModeManager
import eu.bradshaw.seidr.ui.keys
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.LockKind
import eu.bradshaw.seidr.data.LockRules
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.ui.LocalIsTv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Choosing a lock for [p] on this device: a PIN, or on a TV a run of the
 * remote's buttons (a PIN picked out on the screen would be there for the whole
 * room to see). Entered twice. Buttons have no set length, so Back ends
 * the first go (and cancels, with nothing pressed yet).
 */
@Composable
fun SetLockDialog(graph: Graph, p: Profile, onDone: (set: Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val k = if (LocalIsTv.current) LockKind.BUTTONS else LockKind.PIN
    val keys = LocalInputModeManager.current.keys
    var first by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }
    // Null while it can be any length.
    val length = first?.length ?: LockRules.PIN_LENGTH.takeIf { k == LockKind.PIN }
    val remote = keys && k == LockKind.BUTTONS

    fun entered(c: String) {
        val f = first
        when {
            f == null -> { first = c; code = "" }
            f == c -> scope.launch { withContext(Dispatchers.Default) { graph.accounts.locks.set(p.id, k, c) }; onDone(true) }
            else -> { first = null; code = ""; mismatch = true }
        }
    }

    AlertDialog(
        onDismissRequest = { if (remote && code.isNotEmpty()) entered(code) else onDone(false) },
        title = { Text(stringResource(R.string.accounts_lock_title, p.name)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    when {
                        mismatch -> stringResource(R.string.accounts_lock_mismatch)
                        first != null -> stringResource(R.string.accounts_lock_again)
                        k == LockKind.PIN -> stringResource(R.string.accounts_lock_choose_pin)
                        keys -> stringResource(R.string.accounts_lock_choose_buttons)
                        else -> stringResource(R.string.accounts_lock_choose_arrows)
                    },
                    textAlign = TextAlign.Center, color = if (mismatch) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CodeDots(code.length, length ?: code.length, wrong = false)
                CodePad(k, enabled = true, onKey = {
                    mismatch = false
                    code += it
                    if (code.length == length) entered(code)
                }, onErase = { code = code.dropLast(1) }, keySize = 56.dp)
            }
        },
        confirmButton = {
            // Only a button code's first go needs ending by hand.
            if (k == LockKind.BUTTONS && first == null && !keys) TextButton(enabled = code.isNotEmpty(), onClick = { entered(code) }) { Text(stringResource(R.string.accounts_next)) }
        },
        dismissButton = {
            // A remote can't reach these: its arrows are the code.
            if (!remote) {
                if (code.isNotEmpty()) TextButton(onClick = { code = "" }) { Text(stringResource(R.string.accounts_start_over)) }
                TextButton(onClick = { onDone(false) }) { Text(stringResource(R.string.common_cancel)) }
            }
        },
    )
}
