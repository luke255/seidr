package eu.bradshaw.seidr.ui.accounts

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animateFloatAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.Account
import eu.bradshaw.seidr.data.Accounts
import eu.bradshaw.seidr.data.LockReset
import eu.bradshaw.seidr.data.Locks
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.data.ProfileRules
import eu.bradshaw.seidr.share.ShareRules
import eu.bradshaw.seidr.ui.LocalIsTv
import eu.bradshaw.seidr.ui.focusWhenReady
import eu.bradshaw.seidr.ui.screens.ReadyPill
import eu.bradshaw.seidr.ui.keys
import eu.bradshaw.seidr.ui.selectToEdit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Who's listening: everyone signed in on this device, and + for someone new.
 * A locked account asks for its code before it opens. Shown instead of the
 * app, not over it, so nothing of the last person's is behind it.
 */
@Composable
fun WhoScreen(graph: Graph, asking: Accounts.Asking) {
    val profiles by graph.settings.profiles.collectAsStateWithLifecycle()
    val active by graph.settings.active.collectAsStateWithLifecycle()
    val locks by graph.accounts.locks.all.collectAsStateWithLifecycle()
    val shown = remember(profiles) { ProfileRules.shown(profiles) }
    // Names and pictures may have changed on the server. On the app's scope, so a quick choice doesn't stop it.
    LaunchedEffect(Unit) { graph.scope.launch { graph.accounts.refreshAll() } }
    var unlocking by remember(asking) { mutableStateOf(asking.unlock) }
    val cs = MaterialTheme.colorScheme

    val p = unlocking?.let { id -> profiles.find { it.id == id } }
    // Only the account in use stays put on Back; from a lock, Back is the picker.
    BackHandler(enabled = p != null || asking.canCancel) { if (p != null) unlocking = null else graph.accounts.cancelAsking() }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(cs.primaryContainer.copy(alpha = 0.55f), cs.background))).safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        val wide = maxWidth >= 600.dp
        if (p != null) Unlock(graph, p, wide = maxWidth > maxHeight, onOpen = { graph.accounts.pick(p) }, onOther = { unlocking = null })
        else Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(32.dp),
        ) {
            Text(stringResource(R.string.accounts_who), style = if (wide) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            val size = if (wide) 128.dp else 104.dp
            // The person in use, or else the last one to be.
            val start = active?.id ?: shown.maxByOrNull { it.lastUsed }?.id
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(if (wide) 20.dp else 12.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                shown.forEach { who ->
                    Face(who.name, size, first = who.id == start, locked = who.id in locks, onClick = {
                        if (who.id in locks && !(asking.canCancel && who.id == active?.id)) unlocking = who.id else graph.accounts.pick(who)
                    }) { m -> Avatar(graph, who, m) }
                }
                Face(stringResource(R.string.accounts_add), size, first = start == null, locked = false, onClick = { graph.accounts.add() }) { m ->
                    Box(m.clip(CircleShape).background(cs.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Add, null, Modifier.size(size * 0.4f), tint = cs.onSurfaceVariant)
                    }
                }
            }
            // Anyone can play here meanwhile, as when nobody's signed in (Connect.welcome).
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ReadyPill(breathes = !LocalIsTv.current)
                Text(graph.connect.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Text(stringResource(R.string.login_idle_hint), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
    }
}

/** One person on the picker. Focus grows it and rings it. */
@Composable
private fun Face(name: String, size: Dp, first: Boolean, locked: Boolean, onClick: () -> Unit, picture: @Composable (Modifier) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val grow by animateFloatAsState(if (focused) 1.08f else 1f, label = "face")
    val focus = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    LaunchedEffect(first) { if (first && input.keys) focus.focusWhenReady() }
    Column(
        Modifier.width(size + 16.dp).focusRequester(focus).onFocusChanged { focused = it.isFocused }
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.graphicsLayer { scaleX = grow; scaleY = grow }
            .border(4.dp, if (focused) cs.onSurface else androidx.compose.ui.graphics.Color.Transparent, CircleShape).padding(8.dp)) {
            picture(Modifier.size(size - 8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (locked) Icon(Icons.Filled.Lock, stringResource(R.string.accounts_locked), Modifier.size(16.dp), tint = cs.onSurfaceVariant)
            Text(name, style = MaterialTheme.typography.titleMedium, color = if (focused) cs.onSurface else cs.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** [p]'s code. Wrong ones add up to a wait; the account's password opens it too, and takes the lock off. */
@Composable
private fun Unlock(graph: Graph, p: Profile, wide: Boolean, onOpen: () -> Unit, onOther: () -> Unit) {
    val locks = graph.accounts.locks
    val lock = locks.of(p.id)
    if (lock == null) { LaunchedEffect(Unit) { onOpen() }; return }
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var forgot by remember { mutableStateOf(false) }
    val left = waitLeft(locks, p.id, checking, forgot)

    fun check(c: String) {
        checking = true
        scope.launch {
            val ok = withContext(Dispatchers.Default) { locks.open(p.id, c) }
            if (ok) onOpen() else { wrong = true; delay(350); code = "" }
            checking = false
        }
    }

    val remoteCode = LocalInputModeManager.current.keys && lock.kind == eu.bradshaw.seidr.data.LockKind.BUTTONS
    val who: @Composable () -> Unit = {
        Column(Modifier.widthIn(max = 360.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Avatar(graph, p, Modifier.size(96.dp))
            Text(p.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            CodeDots(code.length, lock.kind, wrong)
            Text(
                when {
                    left > 0 -> waitText(left)
                    wrong -> stringResource(R.string.accounts_wrong_code)
                    lock.kind == eu.bradshaw.seidr.data.LockKind.PIN -> stringResource(R.string.accounts_enter_pin)
                    else -> stringResource(R.string.accounts_enter_arrows)
                },
                color = if (wrong || left > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
        }
    }
    val pad: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CodePad(lock.kind, enabled = !checking && left <= 0 && !forgot, onKey = {
                wrong = false
                if (code.length < lock.length) { code += it; if (code.length == lock.length) check(code) }
            }, onErase = { code = code.dropLast(1) }, onSelect = { forgot = true })
            // With a remote its buttons are the code, so Back and OK stand in for these.
            if (remoteCode) Text(stringResource(R.string.accounts_remote_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onOther) { Text(stringResource(R.string.accounts_someone_else)) }
                TextButton(onClick = { forgot = true }) { Text(stringResource(R.string.accounts_forgot)) }
            }
        }
    }
    if (wide) Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(56.dp)) { who(); pad() }
    else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        who(); Spacer(Modifier.height(24.dp)); pad()
    }
    if (forgot) ForgotDialog(graph, p, onDone = { opened -> forgot = false; if (opened) onOpen() else checking = false })
}

/** How much longer [id] has to wait to be tried again, in ms; looked at again when [keys] change. */
@Composable
private fun waitLeft(locks: Locks, id: String, vararg keys: Any?): Long {
    var left by remember { mutableLongStateOf(0L) }
    LaunchedEffect(*keys) { while (true) { left = locks.waitUntil(id)?.let { it - System.currentTimeMillis() } ?: 0; if (left <= 0) break; delay(500) } }
    return left
}

@Composable
private fun waitText(left: Long) = stringResource(R.string.accounts_wait, android.text.format.DateUtils.formatElapsedTime((left + 999) / 1000))

/**
 * The ways past a forgotten code: the account's own password, checked here or, if it's since changed, by the server; and,
 * while this is open, another device of theirs or of the grown-up who added them (`LockCall`), wrong tries or not. A kid's
 * password is often a made-up one nobody knows, so for them the other device comes first.
 */
@Composable
private fun ForgotDialog(graph: Graph, p: Profile, onDone: (opened: Boolean) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    var unasked by remember { mutableStateOf(false) }
    val left = waitLeft(graph.accounts.locks, p.id, busy)
    val done by rememberUpdatedState(onDone)
    val forgotten = remember(p.id) { graph.connect.forgot(p) }
    DisposableEffect(forgotten) { onDispose { graph.connect.forgetNoMore(forgotten) } }
    LaunchedEffect(forgotten) { forgotten.awaitTakenOff(); done(true) }
    val here = remember { graph.settings.profiles.value }
    val who = remember(p.id) {
        if (!graph.connect.findable) emptyList()
        else LockReset.who(p, here).map { u -> here.find { it.pool == p.pool && ShareRules.same(it.username, u) }?.name ?: u }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone(false) },
        title = { Text(stringResource(R.string.accounts_forgot)) },
        text = {
            // The room under it is for the password's focus ring, which scrolling would cut off.
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val deviceFirst = p.kidOf != null && who.isNotEmpty()
                if (deviceFirst) Text(
                    if (who.size > 1) stringResource(R.string.accounts_forgot_device_two, who[0], who[1], graph.connect.name)
                    else stringResource(R.string.accounts_forgot_device, who[0], graph.connect.name),
                )
                Text(stringResource(if (deviceFirst) R.string.accounts_forgot_or_password else R.string.accounts_forgot_message, p.name))
                OutlinedTextField(pass, { pass = it; wrong = false; unasked = false }, label = { Text(stringResource(R.string.login_password)) }, singleLine = true, enabled = left <= 0,
                    visualTransformation = PasswordVisualTransformation(), isError = wrong,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth().selectToEdit())
                if (left > 0) Text(waitText(left), color = MaterialTheme.colorScheme.error)
                else if (wrong) Text(stringResource(R.string.accounts_wrong_password), color = MaterialTheme.colorScheme.error)
                else if (unasked) Text(stringResource(R.string.sync_cant_reach), color = MaterialTheme.colorScheme.error)
                if (!deviceFirst && who.isNotEmpty()) Text(stringResource(R.string.accounts_forgot_or_device, who[0], graph.connect.name))
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && pass.isNotEmpty() && left <= 0, onClick = {
                busy = true
                scope.launch {
                    val ok = if (graph.accounts.locks.waitUntil(p.id) != null) false
                        else pass == p.password || (Account.accepted(graph, context, p.config.copy(password = pass)) ?: run {
                            // Nobody to ask: not a wrong one.
                            busy = false; unasked = true
                            return@launch
                        })
                    busy = false
                    if (ok) {
                        if (pass != p.password) graph.settings.saveProfile(p.copy(password = pass))
                        graph.accounts.locks.remove(p.id)
                        onDone(true)
                    } else {
                        graph.accounts.locks.wrong(p.id)
                        wrong = true
                    }
                }
            }) { if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.accounts_remove_lock)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { onDone(false) }) { Text(stringResource(R.string.common_cancel)) } },
    )
}
