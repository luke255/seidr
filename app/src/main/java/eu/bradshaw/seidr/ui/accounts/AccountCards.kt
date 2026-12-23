package eu.bradshaw.seidr.ui.accounts

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QuestionMark
import androidx.compose.material.icons.outlined.SwitchAccount
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.LockKind
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.data.ProfileRules
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.LocalIsTv
import eu.bradshaw.seidr.ui.components.CardDivider
import eu.bradshaw.seidr.ui.components.CardGroup
import eu.bradshaw.seidr.ui.components.CardItem
import eu.bradshaw.seidr.ui.components.CardLabel
import eu.bradshaw.seidr.ui.components.Chevron
import eu.bradshaw.seidr.ui.components.PickedPicture
import eu.bradshaw.seidr.ui.components.ToggleItem
import eu.bradshaw.seidr.ui.components.loadPicture

/** Switch account: the picture of whoever's in use, leading to the picker. [label]: a rail item, as Settings is. */
@Composable
fun SwitchAccountButton(modifier: Modifier = Modifier, label: Boolean = false) {
    val graph = LocalActions.current.graph
    val active by graph.settings.active.collectAsStateWithLifecycle()
    val cs = MaterialTheme.colorScheme
    val description = stringResource(R.string.accounts_switch)
    if (label) Column(
        modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = description, role = Role.Button) { graph.accounts.ask() }.padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Avatar(graph, active, Modifier.size(26.dp))
        Text(active?.name.orEmpty(), color = cs.onSurfaceVariant, fontSize = 11.sp, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp))
    } else IconButton(onClick = { graph.accounts.ask() }, modifier.semantics { contentDescription = description }) {
        Avatar(graph, active, Modifier.size(28.dp))
    }
}

/** Settings → Accounts: switching, this account's picture and lock, and whether opening the app asks. */
@Composable
fun AccountsSection() {
    val actions = LocalActions.current
    val graph = actions.graph
    val p = graph.settings.active.collectAsStateWithLifecycle().value ?: return
    val advanced by graph.settings.advanced.collectAsStateWithLifecycle()
    val profiles by graph.settings.profiles.collectAsStateWithLifecycle()
    val locks by graph.accounts.locks.all.collectAsStateWithLifecycle()
    val files by graph.avatars.files.collectAsStateWithLifecycle()
    val tv = LocalIsTv.current
    var locking by remember { mutableStateOf(false) }
    var unlocking by remember { mutableStateOf(false) }
    var picturing by remember { mutableStateOf(false) }
    var framing by remember { mutableStateOf<PickedPicture?>(null) }
    val notPicture = stringResource(R.string.playlist_picture_unreadable)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) actions.launch { framing = runCatching { loadPicture(graph.app, uri) }.getOrElse { actions.toast(notPicture); null } }
    }
    fun choosePhoto() = pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    CardLabel(stringResource(R.string.accounts_title))
    CardGroup {
        CardItem(Icons.Outlined.SwitchAccount, stringResource(R.string.accounts_switch),
            stringResource(R.string.accounts_switch_hint), trailing = { Chevron() }) { graph.accounts.ask() }
        if (!p.guest) {
            val pictures = canSetProfilePicture(graph)
            val has = p.key in files
            if (pictures && (!tv || has)) {
                CardDivider()
                CardItem(Icons.Outlined.AccountCircle, stringResource(R.string.accounts_picture), stringResource(if (tv) R.string.accounts_picture_hint_tv else R.string.accounts_picture_hint),
                    trailing = { Chevron() }) { if (has) picturing = true else choosePhoto() }
            } else if (pictures) {
                // No photo picker on a TV.
                CardDivider()
                CardItem(Icons.Outlined.AccountCircle, stringResource(R.string.accounts_picture), stringResource(R.string.accounts_picture_hint_tv))
            }
            if (advanced) CardDivider()
            val lock = locks[p.id]
            if (advanced) CardItem(
                Icons.Outlined.Lock, stringResource(R.string.accounts_lock),
                when {
                    lock?.kind == LockKind.PIN -> stringResource(R.string.accounts_lock_on_pin)
                    lock != null -> stringResource(R.string.accounts_lock_on_arrows)
                    // Others use this device too: say why it matters.
                    profiles.size > 1 -> stringResource(R.string.accounts_lock_off_shared)
                    else -> stringResource(R.string.accounts_lock_off)
                },
                trailing = { Chevron() },
            ) { if (lock == null) locking = true else unlocking = true }
        }
        // With one account there's nobody to choose between.
        if (p.kidOf == null && profiles.size > 1) {
            CardDivider()
            val ask by graph.settings.askWho.collectAsStateWithLifecycle()
            ToggleItem(Icons.Outlined.QuestionMark, stringResource(R.string.accounts_ask), stringResource(R.string.accounts_ask_hint), graph.accounts.asks(ask)) {
                graph.settings.setAskWho(it)
            }
        }
    }

    framing?.let { FrameProfilePicture(it) { framing = null } }
    if (locking) SetLockDialog(graph, p) { locking = false }
    if (unlocking) AlertDialog(
        onDismissRequest = { unlocking = false },
        title = { Text(stringResource(R.string.accounts_lock)) },
        text = { Text(stringResource(R.string.accounts_lock_change)) },
        confirmButton = { TextButton(onClick = { unlocking = false; locking = true }) { Text(stringResource(R.string.accounts_change)) } },
        dismissButton = { TextButton(onClick = { unlocking = false; graph.accounts.locks.remove(p.id) }) { Text(stringResource(R.string.accounts_remove_lock)) } },
    )
    val removed = stringResource(R.string.accounts_picture_removed)
    if (picturing) AlertDialog(
        onDismissRequest = { picturing = false },
        title = { Text(stringResource(R.string.accounts_picture)) },
        text = { Avatar(graph, p, Modifier.size(160.dp)) },
        confirmButton = { if (!tv) TextButton(onClick = { picturing = false; choosePhoto() }) { Text(stringResource(R.string.accounts_change)) } },
        dismissButton = {
            TextButton(onClick = { picturing = false; actions.editProfilePicture(removed) { graph.avatars.remove(it) } }) { Text(stringResource(R.string.accounts_picture_remove)) }
        },
    )
}

/** Signing out [p], saying who else goes with them, and whether their downloads do. */
@Composable
fun SignOutDialog(p: Profile, onDone: () -> Unit) {
    val graph = LocalActions.current.graph
    val with = remember(p) { ProfileRules.under(graph.settings.profiles.value, p) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.accounts_sign_out_title, p.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (with.isNotEmpty()) Text(stringResource(R.string.accounts_sign_out_with, with.joinToString { it.name }))
                Text(stringResource(if (LocalIsTv.current) R.string.accounts_sign_out_message_tv else R.string.accounts_sign_out_message))
            }
        },
        confirmButton = { TextButton(onClick = { onDone(); graph.accounts.signOut(p) }) { Text(stringResource(R.string.settings_sign_out)) } },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.common_cancel)) } },
    )
}
