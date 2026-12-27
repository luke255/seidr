package eu.bradshaw.seidr.ui.pair

import androidx.compose.ui.res.stringResource
import eu.bradshaw.seidr.R
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.ChildCare
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.RadioButton
import eu.bradshaw.seidr.data.KidLogin
import eu.bradshaw.seidr.data.LockReset
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.connect.Connect
import eu.bradshaw.seidr.connect.Peer
import eu.bradshaw.seidr.data.Permissions
import eu.bradshaw.seidr.ui.accounts.PasswordField
import eu.bradshaw.seidr.ui.accounts.TypedPassword
import eu.bradshaw.seidr.ui.accounts.waitLeft
import eu.bradshaw.seidr.ui.components.rememberPermission
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.focusWhenReady
import eu.bradshaw.seidr.ui.keys
import eu.bradshaw.seidr.ui.components.BackTopBar
import eu.bradshaw.seidr.ui.components.CardGroup
import eu.bradshaw.seidr.ui.components.CardItem
import eu.bradshaw.seidr.ui.components.LocalBottomChrome
import eu.bradshaw.seidr.ui.player.kindIcon
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

/** How it went with a device: what to say, and whether it's done. */
private class Outcome(val text: String, val done: Boolean)

/** A device where a code's been forgotten: whose, and whether whoever's here wants its lock off. */
private class LockAsk(val account: String, val device: String, val typed: TypedPassword?) { val answer = CompletableDeferred<Boolean>() }

/**
 * Settings → Sign in a device: the signed-out devices Connect can see on this
 * network. Picking one checks its code, then hands it this device's login.
 * One where somebody has forgotten their code is here too, to have its lock taken off (`LockCall`).
 */
@Composable
fun SignInDeviceScreen() {
    val actions = LocalActions.current
    val connect = actions.graph.connect
    val devices by connect.devices.collectAsStateWithLifecycle()
    val server by actions.graph.settings.server.collectAsStateWithLifecycle()
    val me by actions.graph.settings.active.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Outcome?>(null) }
    var lockAsk by remember { mutableStateOf<LockAsk?>(null) }
    // Who to sign the device in as: this device's login (null), or one of the kids'.
    val kids by actions.graph.settings.kidLogins.collectAsStateWithLifecycle()
    var asKid by remember { mutableStateOf<KidLogin?>(null) }
    val who = asKid?.name ?: me?.name.orEmpty()
    val lan = rememberPermission({ Permissions.lan(context) })
    val forgotten = devices.filter { it.forgot && !it.old }
    val signedOut = devices.filter { it.guest && !it.inUse && !it.forgot }

    fun run(saying: String, what: suspend () -> Outcome?) {
        if (working != null) return
        working = saying
        scope.launch { try { result = what() } finally { working = null } }
    }

    fun signIn(peer: Peer) = run(res.getString(R.string.pair_signing_in, peer.name)) {
        when (val r = connect.signIn(peer, asKid)) {
            Connect.SignInResult.Done -> Outcome(res.getString(R.string.pair_signed_in_as, peer.name, who), true)
            is Connect.SignInResult.Failed -> Outcome(r.message, false)
            Connect.SignInResult.Cancelled -> null
        }
    }

    fun takeLockOff(peer: Peer) {
        val p = me ?: return
        val accounts = actions.graph.accounts
        val may = accounts.mayAllow()
        if (may == LockReset.May.NO) return
        run(res.getString(R.string.share_asking, peer.name)) {
            val r = connect.takeLockOff(peer, p, { actions.graph.accounts.listing(p) }) { account, device ->
                // Tries of their own: a lock put on here, or taken off, forgives the lock's.
                val ask = LockAsk(account, device, if (may == LockReset.May.PASSWORD) TypedPassword(accounts, p, tries = "${p.id}/password") else null)
                try { lockAsk = ask; ask.answer.await() } finally { lockAsk = null }
            }
            when (r) {
                is Connect.LockResult.Off -> Outcome(res.getString(R.string.pair_lock_off, r.account, r.device), true)
                is Connect.LockResult.Failed -> Outcome(r.message, false)
                Connect.LockResult.Cancelled -> null
            }
        }
    }
    lockAsk?.let { LockAskDialog(it, me?.name.orEmpty()) }

    Column(Modifier.fillMaxSize()) {
        BackTopBar(stringResource(R.string.pair_title))
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(top = 8.dp, bottom = 24.dp + LocalBottomChrome.current),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val w = working
            val r = result
            when {
                w != null -> Column(Modifier.padding(24.dp)) { Working(w) }
                r != null -> {
                    // The row that had focus has gone.
                    val next = remember(r) { FocusRequester() }
                    val input = LocalInputModeManager.current
                    LaunchedEffect(r) { if (input.keys) next.focusWhenReady() }
                    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        if (r.done) {
                            Icon(Icons.Filled.CheckCircle, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(r.text, textAlign = TextAlign.Center)
                            Button(onClick = { actions.nav.pop() }, modifier = Modifier.focusRequester(next).focusRing(CircleShape)) { Text(stringResource(R.string.common_done)) }
                        } else {
                            Text(r.text, textAlign = TextAlign.Center)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedButton(onClick = { actions.nav.pop() }) { Text(stringResource(R.string.common_close)) }
                                Button(onClick = { result = null }, modifier = Modifier.focusRequester(next).focusRing(CircleShape)) { Text(stringResource(R.string.common_try_again)) }
                            }
                        }
                    }
                }
                else -> {
                    Hint(stringResource(if (server?.isKid == true) R.string.pair_intro_kid else R.string.pair_intro, who))
                    // Kids' devices don't keep other logins, so only a grown-up's has a choice.
                    if (kids.isNotEmpty() && server?.isKid != true) {
                        CardGroup {
                            CardItem(Icons.Filled.Person, me?.name.orEmpty(), stringResource(R.string.pair_you),
                                trailing = { RadioButton(asKid == null, null) }) { asKid = null }
                            kids.forEach { kid ->
                                CardItem(if (kid.guest) Icons.Outlined.PersonOutline else Icons.Outlined.ChildCare, kid.name, stringResource(if (kid.guest) R.string.accounts_guest_summary else R.string.pair_kid_approved_only),
                                    trailing = { RadioButton(asKid == kid, null) }) { asKid = kid }
                            }
                        }
                    }
                    if (forgotten.isNotEmpty() || signedOut.isNotEmpty()) {
                        CardGroup {
                            forgotten.forEach { peer -> CardItem(kindIcon(peer.kind), peer.name, stringResource(R.string.pair_forgot_code)) { takeLockOff(peer) } }
                            signedOut.forEach { peer -> CardItem(kindIcon(peer.kind), peer.name, stringResource(R.string.devices_not_signed_in)) { signIn(peer) } }
                        }
                    }
                    if (lan.missing) {
                        Hint(stringResource(R.string.pair_permission_rationale))
                        TextButton(onClick = lan.ask) { Text(stringResource(R.string.devices_allow)) }
                    } else if (signedOut.isEmpty() && forgotten.isEmpty()) {
                        LinearProgressIndicator(Modifier.widthIn(max = 320.dp).fillMaxWidth().padding(horizontal = 24.dp))
                        Hint(stringResource(R.string.pair_looking))
                    }
                }
            }
        }
    }
}

/** Asks [me], who's using this device, and for their password if it may be anyone ([LockReset.May.PASSWORD]). With a remote, that or Cancel has focus first. */
@Composable
private fun LockAskDialog(ask: LockAsk, me: String) {
    val first = remember(ask) { FocusRequester() }
    val input = LocalInputModeManager.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(ask) { if (input.keys) first.focusWhenReady() }
    fun answer(yes: Boolean) { ask.answer.complete(yes) }
    val typed = ask.typed
    val left = if (typed == null) 0 else waitLeft(LocalActions.current.graph.accounts.locks, typed.tries, typed.busy)
    AlertDialog(
        onDismissRequest = { answer(false) },
        text = {
            // The room under it is for the password's focus ring, which scrolling would cut off.
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.pair_lock_ask, ask.account, ask.device), style = MaterialTheme.typography.titleMedium)
                if (typed != null) {
                    Text(stringResource(R.string.accounts_forgot_message, me))
                    PasswordField(typed, left, Modifier.focusRequester(first))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = typed == null || (!typed.busy && typed.text.isNotEmpty() && left <= 0),
                onClick = { if (typed == null) answer(true) else scope.launch { if (typed.check()) answer(true) } }) {
                if (typed?.busy == true) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.accounts_remove_lock))
            }
        },
        dismissButton = { TextButton(onClick = { answer(false) }, modifier = if (typed == null) Modifier.focusRequester(first) else Modifier) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
fun Hint(text: String) {
    Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.widthIn(max = 420.dp).padding(horizontal = 24.dp))
}

@Composable
fun Working(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text)
    }
}

/** The name people gave the device (e.g. "Living Room TV"), else its model. */
fun deviceName(context: Context): String =
    Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.trim()?.takeIf { it.isNotBlank() }
        ?: Build.MODEL
