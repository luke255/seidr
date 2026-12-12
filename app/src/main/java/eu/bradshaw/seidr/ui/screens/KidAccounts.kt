package eu.bradshaw.seidr.ui.screens

import eu.bradshaw.seidr.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChildCare
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.FilterChip
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.data.Account
import eu.bradshaw.seidr.data.KidLogin
import eu.bradshaw.seidr.data.KidRules
import eu.bradshaw.seidr.data.ServerConfig
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.components.CardDivider
import eu.bradshaw.seidr.ui.components.ToggleItem
import eu.bradshaw.seidr.ui.components.CardGroup
import eu.bradshaw.seidr.ui.components.CardItem
import eu.bradshaw.seidr.ui.components.CardLabel
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.selectToEdit
import kotlinx.coroutines.launch

/**
 * Settings → Kids (grown-ups only): kids' logins this device keeps, purely
 * so Sign in a device can sign their devices in. Kids never see them.
 */
@Composable
fun KidAccountsSection() {
    val actions = LocalActions.current
    val graph = actions.graph
    val kids by graph.settings.kidLogins.collectAsStateWithLifecycle()
    val own by graph.settings.server.collectAsStateWithLifecycle()
    // Adding a kid (false) or the guest (true); null: not adding.
    var adding by remember { mutableStateOf<Boolean?>(null) }
    var removing by remember { mutableStateOf<KidLogin?>(null) }
    var viewing by remember { mutableStateOf<KidLogin?>(null) }
    var help by remember { mutableStateOf(false) }
    // View as: admins only, asked of the server each time (offline, it doesn't show).
    val admin by produceState(false, own) { value = own?.let { Account.isAdmin(graph, it) } == true }

    CardLabel(stringResource(R.string.accounts_kids_and_guests))
    CardGroup {
        kids.forEach { kid ->
            CardItem(if (kid.guest) Icons.Outlined.PersonOutline else Icons.Outlined.ChildCare, kid.name, if (kid.guest) stringResource(R.string.accounts_guest_summary) else null, trailing = {
                if (admin) IconButton(onClick = { viewing = kid }) { Icon(Icons.Outlined.Visibility, stringResource(R.string.kids_view_as_description, kid.name)) }
                IconButton(onClick = { removing = kid }) { Icon(Icons.Outlined.Close, stringResource(R.string.kids_remove_description, kid.name)) }
            })
            CardDivider()
        }
        CardItem(Icons.Outlined.Add, stringResource(R.string.kids_add), null) { adding = false }
        // One is enough: it's for whoever's visiting.
        if (kids.none { it.guest }) {
            CardDivider()
            CardItem(Icons.Outlined.PersonAddAlt, stringResource(R.string.accounts_add_guest), stringResource(R.string.accounts_add_guest_hint)) { adding = true }
        }
        CardDivider()
        CardItem(Icons.AutoMirrored.Outlined.HelpOutline, stringResource(R.string.kids_how), null) { help = true }
        // Only once the server has them (or it's been switched off, so it can go back on).
        val hideLists by graph.settings.hideKidsPlaylists.collectAsStateWithLifecycle()
        val anyLists = graph.library.allPlaylists.collectAsStateWithLifecycle().value.orEmpty().any { KidRules.isKidsList(it.name) }
        if (!hideLists || anyLists) {
            CardDivider()
            ToggleItem(Icons.Outlined.VisibilityOff, stringResource(R.string.kids_hide_lists),
                stringResource(R.string.settings_hide_lists_hint, KidRules.APPROVED, KidRules.SAFE_TITLES, KidRules.SAFE_ART), hideLists) {
                graph.settings.setHideKidsPlaylists(it)
            }
        }
    }

    if (help) KidsHelpDialog(admin, onDone = { help = false })
    adding?.let { guest -> AddKidDialog(guest, admin, onDone = { adding = null }) }
    viewing?.let { kid -> ViewAsDialog(kid, onDone = { viewing = null }) }
    removing?.let { kid ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.kids_remove_title, kid.name)) },
            text = { Text(stringResource(R.string.kids_remove_message, kid.name)) },
            confirmButton = { TextButton(onClick = { graph.accounts.removeKid(kid.username); removing = null }) { Text(stringResource(R.string.kids_remove)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.kids_cancel)) } },
        )
    }
}

@Composable
private fun KidsHelpDialog(admin: Boolean, onDone: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.kids_help_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.kids_help_step1))
                Text(stringResource(R.string.kids_help_step2))
                Text(stringResource(R.string.kids_help_step3))
                Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    @Composable fun list(name: String, what: String) = Text(buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(name) }
                        append(stringResource(R.string.kids_help_list_what, what))
                    })
                    list(KidRules.APPROVED, stringResource(R.string.kids_help_approved))
                    list(KidRules.SAFE_TITLES, stringResource(R.string.kids_help_safe_titles))
                    list(KidRules.SAFE_ART, stringResource(R.string.kids_help_safe_art))
                }
                Text(stringResource(R.string.kids_help_hidden), color = muted)
                Text(stringResource(R.string.kids_filter_warning, stringResource(R.string.settings_sign_in_device)), color = MaterialTheme.colorScheme.tertiary)
                if (admin) Text(stringResource(R.string.kids_help_eye), color = muted)
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.kids_got_it)) } },
    )
}

@Composable
private fun ViewAsDialog(kid: KidLogin, onDone: () -> Unit) {
    val actions = LocalActions.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(stringResource(R.string.kids_view_as_title, kid.name)) },
        text = {
            Column {
                Text(stringResource(R.string.kids_view_as_message, kid.name))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true; error = null
                scope.launch {
                    error = Account.viewAs(actions.graph, kid)
                    busy = false
                    if (error == null) onDone()
                }
            }) {
                if (busy) CircularProgressIndicator(Modifier.padding(2.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.kids_view_as_button, kid.name))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text(stringResource(R.string.kids_cancel)) } },
    )
}

/** While an admin browses as a kid (see `KidView`): who, and the way back. */
@Composable
fun ViewingAsBanner(modifier: Modifier = Modifier) {
    val graph = LocalActions.current.graph
    val kid = graph.kidView.collectAsStateWithLifecycle().value?.config ?: return
    val own = graph.settings.server.collectAsStateWithLifecycle().value ?: return
    val name = graph.settings.kidLogins.collectAsStateWithLifecycle().value.find { it.username == kid.username }?.name ?: kid.username
    val cs = MaterialTheme.colorScheme
    Row(
        modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth()
            .clip(RoundedCornerShape(16.dp)).background(cs.tertiaryContainer)
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Visibility, null, tint = cs.onTertiaryContainer)
        Text(stringResource(R.string.kids_viewing_as, name), color = cs.onTertiaryContainer, style = MaterialTheme.typography.bodyLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
        FilledTonalButton(onClick = { graph.stopKidView() }, modifier = Modifier.focusRing(CircleShape)) {
            Text(stringResource(R.string.kids_back_to, graph.settings.active.collectAsStateWithLifecycle().value?.name ?: own.username), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AddKidDialog(guest: Boolean, admin: Boolean, onDone: () -> Unit) {
    val actions = LocalActions.current
    val graph = actions.graph
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val own = graph.settings.server.collectAsStateWithLifecycle().value
    val guestName = stringResource(R.string.accounts_guest)
    var user by remember { mutableStateOf(if (guest) guestName else "") }
    // An admin can have the account made; anyone else enters one the server has.
    var create by remember { mutableStateOf(admin) }
    // It's there already, and the question is whether to take it over.
    var exists by remember { mutableStateOf(false) }
    val protect = stringResource(R.string.accounts_protect_yours)
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val noCaps = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)
    val ownAccountError = stringResource(R.string.kids_own_account)

    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(stringResource(if (guest) R.string.accounts_add_guest else R.string.kids_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (guest) Text(stringResource(R.string.accounts_guest_message), modifier = Modifier.padding(bottom = 8.dp))
                if (admin) Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(create, { create = true; error = null }, { Text(stringResource(R.string.accounts_create_new)) })
                    FilterChip(!create, { create = false; exists = false; error = null }, { Text(stringResource(R.string.accounts_existing)) })
                }
                if (create) Text(stringResource(R.string.accounts_create_message, own?.url?.substringAfter("://").orEmpty()),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                else Text(stringResource(R.string.kids_add_message, own?.url?.substringAfter("://").orEmpty()),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                // Kid mode is Seiðr's own: the login itself sees everything anywhere else. A made-up one nobody knows.
                if (!create) Text(stringResource(R.string.kids_filter_warning, stringResource(R.string.settings_sign_in_device)),
                    color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                OutlinedTextField(user, { user = it; exists = false }, label = { Text(stringResource(R.string.kids_username)) }, singleLine = true,
                    keyboardOptions = noCaps, modifier = Modifier.fillMaxWidth().selectToEdit())
                if (!create) OutlinedTextField(pass, { pass = it }, label = { Text(stringResource(R.string.kids_password)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).selectToEdit())
                if (exists) Text(stringResource(R.string.accounts_exists, user.trim()), color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.padding(top = 8.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && user.isNotBlank() && (create || pass.isNotBlank()) && own != null, onClick = {
                val server = own ?: return@TextButton
                val name = user.trim()
                if (name.equals(server.username, ignoreCase = true)) { error = ownAccountError; return@TextButton }
                busy = true; error = null
                scope.launch {
                    var login = ServerConfig(server.url, name, pass)
                    if (create) when (val made = Account.createLogin(graph, name, takeOver = exists)) {
                        is Account.Created.Done -> login = made.config
                        Account.Created.Exists -> { exists = true; busy = false; return@launch }
                        is Account.Created.Failed -> { error = made.message; busy = false; return@launch }
                    }
                    error = Account.probeKid(graph, context, login)
                    busy = false
                    if (error == null && graph.settings.server.value == server) {
                        graph.settings.saveKid(KidLogin(login.username, login.password, guest))
                        // They can open this device now, and this account with it.
                        val me = graph.settings.active.value
                        if (me != null && graph.accounts.locks.of(me.id) == null) actions.toast(protect)
                        // The lists their device reads: created (public) under this login if missing.
                        graph.kids.ensureLists()?.let(actions::toast)
                        onDone()
                    }
                }
            }) {
                if (busy) CircularProgressIndicator(Modifier.padding(2.dp), strokeWidth = 2.dp) else Text(stringResource(if (exists) R.string.accounts_take_over else R.string.kids_add_button))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text(stringResource(R.string.kids_cancel)) } },
    )
}
