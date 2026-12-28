package eu.bradshaw.seidr.ui.screens

import eu.bradshaw.seidr.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import eu.bradshaw.seidr.ui.selectToEdit
import eu.bradshaw.seidr.ui.focusRing
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.ui.pair.deviceName
import eu.bradshaw.seidr.data.ServerConfig
import eu.bradshaw.seidr.data.Account
import eu.bradshaw.seidr.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import eu.bradshaw.seidr.data.Permissions
import eu.bradshaw.seidr.data.PlainHttp
import eu.bradshaw.seidr.ui.components.NearbyDialog
import eu.bradshaw.seidr.ui.components.nearbyDue
import eu.bradshaw.seidr.ui.components.rememberPermission

/**
 * Server URL, username, password, then a ping to prove it works. Or, from a
 * device that's already signed in, Settings → Sign in a device (over Connect).
 * [onBack] returns to the signed-out Now Playing screen.
 */
@Composable
fun LoginScreen(graph: Graph, onBack: () -> Unit) {
    val context = LocalContext.current
    // After a restore from backup only the password is missing: start from the rest.
    // Adding someone beside others: most likely on the same server, but not the same person.
    val others = remember { graph.settings.profiles.value.isNotEmpty() }
    val last = remember { graph.settings.lastLogin }
    var url by rememberSaveable { mutableStateOf(last?.first.orEmpty()) }
    var user by rememberSaveable { mutableStateOf(last?.second.takeUnless { others }.orEmpty()) }
    // Not saved with the screen: it would be a plain copy of the password outside the app.
    var pass by remember { mutableStateOf("") }
    var busy by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // An http:// server on the open internet: confirm before signing in.
    var exposed by remember { mutableStateOf<ServerConfig?>(null) }

    // Nobody on this account has used Seiðr yet: say what it keeps on the server, before it does.
    var telling by remember { mutableStateOf<ServerConfig?>(null) }

    // Not this screen's scope: signing in takes the screen away.
    suspend fun signIn(config: ServerConfig) = graph.scope.launch { graph.accounts.signIn(config) }.join()

    fun connect(config: ServerConfig = ServerConfig(Settings.normaliseUrl(url), user.trim(), pass), anyway: Boolean = false) {
        busy = true; error = null
        scope.launch {
            // Before anything's sent: the first ping has the login in it.
            if (!anyway && withContext(Dispatchers.IO) { PlainHttp.exposed(config.url) }) exposed = config
            else {
                error = Account.probe(graph, context, config)
                if (error == null) {
                    if (Account.tellOfLists(graph, config)) telling = config else signIn(config)
                }
            }
            busy = false
        }
    }

    // Android 17 blocks LAN addresses without Nearby devices: explained before the first ping,
    // and after that there's a button if the server couldn't be reached.
    var explaining by remember { mutableStateOf(false) }
    val explain = nearbyDue(graph)
    val lan = rememberPermission({ Permissions.lan(context) }, onAnswer = { connect() })
    if (explaining) NearbyDialog(graph) { explaining = false; connect() }

    val ready = !busy && url.isNotBlank() && user.isNotBlank() && pass.isNotBlank()
    val logIn = { if (explain) explaining = true else connect() }
    var shown by remember { mutableStateOf(false) } // the password, as typed

    exposed?.let { config ->
        AlertDialog(
            onDismissRequest = { exposed = null },
            title = { Text(stringResource(R.string.login_unencrypted_title)) },
            text = {
                Text(stringResource(R.string.login_unencrypted_message))
            },
            confirmButton = { TextButton(onClick = { exposed = null; connect(config, anyway = true) }) { Text(stringResource(R.string.login_connect_anyway)) } },
            dismissButton = { TextButton(onClick = { exposed = null }) { Text(stringResource(R.string.login_go_back)) } },
        )
    }

    telling?.let { config ->
        AlertDialog(
            onDismissRequest = { telling = null },
            properties = DialogProperties(dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.login_lists_title)) },
            text = { Text(stringResource(R.string.login_lists_message), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = {
                    telling = null
                    busy = true
                    scope.launch { signIn(config); busy = false }
                }) { Text(stringResource(R.string.vis_continue)) }
            },
            dismissButton = { TextButton(onClick = { telling = null }) { Text(stringResource(R.string.login_cancel)) } },
        )
    }

    // Tall windows stack the heading, form and hint; wide ones (TVs, Quest panels,
    // landscape phones) put the form on the right.
    // Measured before the keyboard takes its share: on a nearly square screen (an unfolded phone)
    // what's left is wide, and changing layout then would drop the field being typed in, and the
    // keyboard with it.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight && maxWidth >= 600.dp
        val field = Modifier.fillMaxWidth().widthIn(max = 480.dp)
        val name = remember { deviceName(context) }
        val heading: @Composable ColumnScope.() -> Unit = {
            eu.bradshaw.seidr.ui.components.SeidrBanner()
            Text(stringResource(R.string.login_heading), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val form: @Composable ColumnScope.() -> Unit = {
            OutlinedTextField(url, { url = it }, label = { Text(stringResource(R.string.login_server_url)) }, placeholder = { Text(stringResource(R.string.login_server_url_placeholder)) },
                singleLine = true, keyboardOptions = noAutoCaps.copy(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next), modifier = field.selectToEdit())
            OutlinedTextField(user, { user = it }, label = { Text(stringResource(R.string.login_username)) }, singleLine = true,
                keyboardOptions = noAutoCaps.copy(imeAction = ImeAction.Next),
                modifier = field.selectToEdit().semantics { contentType = ContentType.Username })
            OutlinedTextField(pass, { pass = it }, label = { Text(stringResource(R.string.login_password)) }, singleLine = true,
                visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { shown = !shown }) {
                        Icon(if (shown) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            stringResource(if (shown) R.string.login_hide_password else R.string.login_show_password))
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (ready) logIn() else defaultKeyboardAction(ImeAction.Done) }),
                modifier = field.selectToEdit().semantics { contentType = ContentType.Password })
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
                if (lan.missing && ready && it.endsWith(stringResource(R.string.account_lan_permission))) TextButton(onClick = lan.ask) { Text(stringResource(R.string.devices_allow)) }
            }
            Button(
                enabled = ready,
                onClick = logIn,
                modifier = field.focusRing(CircleShape),
            ) {
                if (busy) CircularProgressIndicator(Modifier.padding(2.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.login_log_in))
            }
        }
        val other: @Composable ColumnScope.() -> Unit = {
            Text(stringResource(R.string.login_other_device_title), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp))
            Text(stringResource(R.string.login_other_device_steps, name),
                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 420.dp))
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.login_back)) }
        }
        val column = Modifier.verticalScroll(rememberScrollState()).padding(24.dp)
        val arrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
        if (wide) {
            Row(Modifier.fillMaxSize().imePadding(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).fillMaxHeight().then(column), arrangement, Alignment.CenterHorizontally) {
                    heading()
                    other()
                }
                Column(Modifier.weight(1f).fillMaxHeight().then(column), arrangement, Alignment.CenterHorizontally) { form() }
            }
        } else {
            Column(Modifier.fillMaxSize().imePadding().then(column), arrangement, Alignment.CenterHorizontally) {
                heading()
                form()
                other()
            }
        }
    }
}

/** Samsung's keyboard capitalises the first letter unless told not to, even for Uri fields. */
private val noAutoCaps = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)
