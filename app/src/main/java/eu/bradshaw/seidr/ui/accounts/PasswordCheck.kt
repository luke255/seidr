package eu.bradshaw.seidr.ui.accounts

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.Accounts
import eu.bradshaw.seidr.data.Locks
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.ui.selectToEdit
import kotlinx.coroutines.delay

/** [p]'s password being typed, and what came of the last try. [tries]: what wrong ones count under ([Locks.wrong]). */
internal class TypedPassword(private val accounts: Accounts, private val p: Profile, val tries: String) {
    var text by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var wrong by mutableStateOf(false)
        private set
    /** Nobody to ask: not a wrong one. */
    var unasked by mutableStateOf(false)
        private set

    fun type(s: String) { text = s; wrong = false; unasked = false }

    suspend fun check(): Boolean {
        busy = true
        val ok = try { accounts.isPassword(p, text, tries) } finally { busy = false }
        wrong = ok == false
        unasked = ok == null
        return ok == true
    }
}

/** Where it's typed, off while there's a wait of [left] ms. */
@Composable
internal fun PasswordField(typed: TypedPassword, left: Long, modifier: Modifier = Modifier) {
    OutlinedTextField(typed.text, typed::type, label = { Text(stringResource(R.string.login_password)) }, singleLine = true, enabled = left <= 0,
        visualTransformation = PasswordVisualTransformation(), isError = typed.wrong,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = modifier.fillMaxWidth().selectToEdit())
    if (left > 0) Text(waitText(left), color = MaterialTheme.colorScheme.error)
    else if (typed.wrong) Text(stringResource(R.string.accounts_wrong_password), color = MaterialTheme.colorScheme.error)
    else if (typed.unasked) Text(stringResource(R.string.sync_cant_reach), color = MaterialTheme.colorScheme.error)
}

/** How much longer [id] has to wait to be tried again, in ms; looked at again when [keys] change. */
@Composable
internal fun waitLeft(locks: Locks, id: String, vararg keys: Any?): Long {
    var left by remember { mutableLongStateOf(0L) }
    LaunchedEffect(*keys) { while (true) { left = locks.waitUntil(id)?.let { it - System.currentTimeMillis() } ?: 0; if (left <= 0) break; delay(500) } }
    return left
}

@Composable
internal fun waitText(left: Long) = stringResource(R.string.accounts_wait, android.text.format.DateUtils.formatElapsedTime((left + 999) / 1000))
