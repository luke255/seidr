package eu.bradshaw.seidr.ui.accounts

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.LockKind
import eu.bradshaw.seidr.data.LockRules
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.focusWhenReady
import eu.bradshaw.seidr.ui.isSelect
import eu.bradshaw.seidr.ui.keys

/** How much of a code is in: never what, only how many. A PIN shows what's still to come; a button code doesn't, or its length would be there to see. */
@Composable
fun CodeDots(entered: Int, kind: LockKind, wrong: Boolean, modifier: Modifier = Modifier) {
    val of = if (kind == LockKind.PIN) LockRules.PIN_LENGTH else entered
    val cs = MaterialTheme.colorScheme
    val colour = if (wrong) cs.error else cs.primary
    val label = stringResource(R.string.accounts_code_progress, entered, of)
    // Wraps: a button code can be any length. As tall as a dot before the first.
    FlowRow(
        modifier.heightIn(min = 14.dp).semantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        repeat(of) { i ->
            Box(Modifier.size(14.dp).clip(CircleShape).then(if (i < entered) Modifier.background(colour) else Modifier.border(2.dp, if (wrong) colour else cs.outline, CircleShape)))
        }
    }
}

/**
 * Entering a lock's code. For digits, a number pad (and a keyboard's or
 * remote's number keys); for buttons, the remote's own, with on-screen arrows
 * for touch. [onKey] gets '0'..'9' or one of [LockRules.BUTTONS].
 * While the arrow keys are part of the code, nothing else can be reached with them:
 * [onSelect] is what OK does then.
 */
@Composable
fun CodePad(kind: LockKind, enabled: Boolean, onKey: (Char) -> Unit, onErase: () -> Unit, modifier: Modifier = Modifier, keySize: Dp = 68.dp, onSelect: () -> Unit = {}) {
    val first = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    LaunchedEffect(kind) { if (input.keys) first.focusWhenReady() }
    when (kind) {
        LockKind.PIN -> Column(
            modifier.onPreviewKeyEvent { e ->
                val digit = DIGITS[e.key]
                when {
                    digit == null && e.key != Key.Backspace -> false
                    else -> { if (e.type == KeyEventType.KeyDown && enabled) { if (digit != null) onKey(digit) else onErase() }; true }
                }
            },
            verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            listOf("123", "456", "789").forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    row.forEach { d -> PadKey(keySize, enabled, { onKey(d) }, if (d == '1') Modifier.focusRequester(first) else Modifier) { Text(d.toString(), fontSize = 26.sp) } }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Spacer(Modifier.size(keySize))
                PadKey(keySize, enabled, { onKey('0') }) { Text("0", fontSize = 26.sp) }
                PadKey(keySize, enabled, onErase, filled = false) { Icon(Icons.AutoMirrored.Outlined.Backspace, stringResource(R.string.accounts_erase)) }
            }
        }
        LockKind.BUTTONS -> {
            // With keys, the pad holds focus and takes the buttons itself, so none of them moves it.
            var focused by remember { mutableStateOf(false) }
            val keys = input.keys
            // OK counts only if it went down here, not on the button that opened this.
            val pressed = remember { booleanArrayOf(false) }
            Column(
                modifier
                    .onPreviewKeyEvent { e ->
                        val button = BUTTONS[e.key]
                        if (keys && e.isSelect) { if (e.type == KeyEventType.KeyUp && pressed[0]) onSelect(); pressed[0] = e.type == KeyEventType.KeyDown; true }
                        else if (button == null) false
                        else {
                            if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0 && enabled) onKey(button)
                            true
                        }
                    }
                    .then(if (keys) Modifier.focusRequester(first).onFocusChanged { focused = it.isFocused }.focusable() else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                @Composable fun arrow(c: Char, icon: ImageVector, @StringRes label: Int) =
                    if (keys) Box(Modifier.size(keySize), contentAlignment = Alignment.Center) {
                        Icon(icon, null, Modifier.size(40.dp), tint = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                    } else PadKey(keySize, enabled, { onKey(c) }) { Icon(icon, stringResource(label), Modifier.size(34.dp)) }
                arrow('U', Icons.Filled.KeyboardArrowUp, R.string.accounts_arrow_up)
                Row {
                    arrow('L', Icons.AutoMirrored.Filled.KeyboardArrowLeft, R.string.accounts_arrow_left)
                    Spacer(Modifier.size(keySize))
                    arrow('R', Icons.AutoMirrored.Filled.KeyboardArrowRight, R.string.accounts_arrow_right)
                }
                arrow('D', Icons.Filled.KeyboardArrowDown, R.string.accounts_arrow_down)
            }
        }
    }
}

@Composable
private fun PadKey(size: Dp, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, filled: Boolean = true, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier.focusRing(CircleShape).size(size).clip(CircleShape)
            .background(if (filled) cs.surfaceContainerHighest.copy(alpha = if (enabled) 1f else 0.4f) else androidx.compose.ui.graphics.Color.Transparent)
            // Still clickable while it's ignored: a disabled key would drop a remote's focus.
            .clickable(role = Role.Button) { if (enabled) onClick() },
        contentAlignment = Alignment.Center,
    ) { content() }
}

private val DIGITS = mapOf(
    Key.Zero to '0', Key.One to '1', Key.Two to '2', Key.Three to '3', Key.Four to '4',
    Key.Five to '5', Key.Six to '6', Key.Seven to '7', Key.Eight to '8', Key.Nine to '9',
    Key.NumPad0 to '0', Key.NumPad1 to '1', Key.NumPad2 to '2', Key.NumPad3 to '3', Key.NumPad4 to '4',
    Key.NumPad5 to '5', Key.NumPad6 to '6', Key.NumPad7 to '7', Key.NumPad8 to '8', Key.NumPad9 to '9',
)

/** A remote's buttons, as [LockRules.BUTTONS] writes them. */
private val BUTTONS = DIGITS + mapOf(
    Key.DirectionUp to 'U', Key.DirectionDown to 'D', Key.DirectionLeft to 'L', Key.DirectionRight to 'R',
    Key.ProgramRed to 'r', Key.ProgramGreen to 'g', Key.ProgramYellow to 'y', Key.ProgramBlue to 'b',
    Key.ChannelUp to '+', Key.ChannelDown to '-',
    // Remotes differ in which of these their one button sends.
    Key.MediaPlayPause to 'p', Key.MediaPlay to 'p', Key.MediaPause to 'p',
    Key.MediaStop to 's', Key.MediaRewind to 'w', Key.MediaFastForward to 'f', Key.MediaPrevious to 'v', Key.MediaNext to 'n',
)
