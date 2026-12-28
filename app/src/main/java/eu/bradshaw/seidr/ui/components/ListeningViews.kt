package eu.bradshaw.seidr.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SubdirectoryArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.connect.Peer
import eu.bradshaw.seidr.data.Listener
import eu.bradshaw.seidr.data.ListeningRules
import eu.bradshaw.seidr.data.Output
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.share.Sharing
import eu.bradshaw.seidr.ui.CardArtShape
import eu.bradshaw.seidr.ui.CardPadding
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.LocalIsTv
import eu.bradshaw.seidr.ui.accounts.UserAvatar
import eu.bradshaw.seidr.ui.ignoreHeldSelect
import eu.bradshaw.seidr.ui.rememberedFocus
import eu.bradshaw.seidr.ui.wrapped.PlaylistCover
import eu.bradshaw.seidr.ui.wrapped.rememberWrappedClock
import eu.bradshaw.seidr.ui.Route
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.highlightClickable
import eu.bradshaw.seidr.ui.player.kindIcon
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos

/** Everyone else listening now (see `Listening`), polled while this is on screen. */
@Composable
fun rememberListeners(): List<Listener> {
    val all by LocalActions.current.graph.listening.others.collectAsStateWithLifecycle()
    return all
}

/** Three bars that bounce while anyone in the group plays, and rest when all are paused. */
@Composable
fun ListeningBars(playing: Boolean, modifier: Modifier = Modifier, height: Dp = 12.dp) {
    val color = MaterialTheme.colorScheme.primary
    // Still on a TV: they'd have its slow GPU redrawing the screen for as long as anyone's listening.
    val clock = if (playing && !LocalIsTv.current) rememberWrappedClock() else null
    Canvas(modifier.size(13.dp, height)) {
        val wide = 3.dp.toPx()
        STILL_BARS.forEachIndexed { i, still ->
            // Up and down, each at its own pace. Read here, so a frame only redraws the bars.
            val level = if (clock == null) still else 0.65f - 0.35f * cos((clock() / (0.42f + i * 0.07f) + i * 0.4f) * PI.toFloat())
            val tall = size.height * level
            drawRoundRect(color, Offset(i * 5.dp.toPx(), size.height - tall), Size(wide, tall), CornerRadius(1.dp.toPx()))
        }
    }
}

private val STILL_BARS = listOf(0.5f, 0.8f, 0.35f)

/** Someone's listening to a song this kid may not play: greyed out, as it is in a list ([TrackRow]). Who it is isn't. */
private fun Modifier.dimIfLocked(s: Song?): Modifier = if (s?.locked == true) alpha(0.38f) else this

@Composable
private fun LockedMark(s: Song?) {
    if (s?.locked != true) return
    Spacer(Modifier.width(4.dp))
    Icon(Icons.Filled.Lock, stringResource(R.string.common_not_approved_yet), Modifier.size(14.dp))
}

/** "Sam", "Sam and Alex", "Sam +2": each person once, however many devices they're on. */
@Composable
fun listenerNames(listeners: List<Listener>): String = peopleNames(listeners.flatMap { listOf(it.user) + it.with }.distinctBy { it.lowercase() })

@Composable
fun peopleNames(names: List<String>): String {
    return when (names.size) {
        0 -> ""
        1 -> names[0]
        2 -> stringResource(R.string.listening_two, names[0], names[1])
        else -> stringResource(R.string.listening_more, names[0], names.size - 1)
    }
}

/** A Home card's second line: who, and "paused" when that's all they are. */
@Composable
fun listeningLine(listeners: List<Listener>): String {
    val names = listenerNames(listeners)
    return if (listeners.all { it.paused }) stringResource(R.string.listening_paused_who, names) else names
}

/**
 * Home's card for someone listening: the song and its cover, whose ears it's
 * in, and where from, with that playlist's own cover in the corner ([from]: null
 * when they aren't playing one, or it isn't one this login can see).
 */
@Composable
fun ListeningCard(card: ListeningRules.Card, from: Playlist?, onHold: () -> Unit, onClick: () -> Unit) {
    val l = card.first
    val graph = LocalActions.current.graph
    val line = listeningLine(listOf(l))
    Column(
        Modifier.width(140.dp).rememberedFocus()
            .highlightClickable(onLongClickLabel = stringResource(R.string.listening_details), onLongClick = onHold, onClick = onClick)
            .padding(CardPadding),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            Cover(l.song?.coverArt, Modifier.matchParentSize().clip(CardArtShape).dimIfLocked(l.song))
            if (from != null) {
                val corner = RoundedCornerShape(6.dp)
                PlaylistCover(from.id, from.coverArt, Modifier.align(Alignment.BottomEnd).padding(6.dp).size(44.dp)
                    .shadow(4.dp, corner).clip(corner).border(1.5.dp, Color.White.copy(alpha = 0.9f), corner), size = 120)
            }
            Row(Modifier.align(Alignment.TopStart).padding(6.dp), horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                for (u in card.people.take(3)) UserAvatar(graph, u, Modifier.size(28.dp).shadow(3.dp, CircleShape))
            }
        }
        // Always four lines, so the shelf's height doesn't change with what's playing.
        Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            val small = MaterialTheme.typography.bodySmall
            val quiet = MaterialTheme.colorScheme.onSurfaceVariant
            Row(Modifier.dimIfLocked(l.song), verticalAlignment = Alignment.CenterVertically) {
                Text(l.song?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
                LockedMark(l.song)
            }
            Text(l.song?.artistLine.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = small, color = quiet, modifier = Modifier.dimIfLocked(l.song))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ListeningBars(!l.paused)
                Spacer(Modifier.width(6.dp))
                Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis, style = small, color = quiet)
            }
            Text(from?.let { stringResource(R.string.listening_from, it.name) }.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = small, color = quiet)
        }
    }
}

/**
 * Under a playlist's or album's title, while anyone else is playing from it:
 * who, and what. A tap shows everything (`ListeningDialog`).
 */
@Composable
fun ListeningStrip(listeners: List<Listener>) {
    if (listeners.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val first = listeners.first()
    val label = stringResource(R.string.home_listening)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = shape,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).focusRing(shape),
    ) {
        Row(
            Modifier.highlightClickable { open = true }.padding(horizontal = 14.dp, vertical = 10.dp)
                .semantics(mergeDescendants = true) { contentDescription = label },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ListeningBars(listeners.any { !it.paused }, height = 16.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(listeningLine(listeners), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                first.song?.let { s ->
                    Text(listOf(s.title, s.artistLine).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.dimIfLocked(s))
                }
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (open) ListeningDialog(listeners) { open = false }
}

/** Who's on this song row: their pictures, beside the menu. */
@Composable
fun ListenerBadges(listeners: List<Listener>) {
    val graph = LocalActions.current.graph
    val users = listeners.flatMap { listOf(it.user) + it.with }.distinctBy { it.lowercase() }
    if (users.isEmpty()) return
    val who = listenerNames(listeners)
    Row(Modifier.padding(start = 6.dp).clearAndSetSemantics { contentDescription = who }, horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
        for (u in users.take(2)) {
            UserAvatar(graph, u, Modifier.size(22.dp))
        }
    }
}

/** Everything about what each of [listeners] is playing: the song (artist and album open), their device and where it plays. */
@Composable
fun ListeningDialog(listeners: List<Listener>, onDismiss: () -> Unit) {
    val actions = LocalActions.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    val playlists by actions.graph.library.playlists.collectAsStateWithLifecycle()
    val wrapped by actions.graph.library.wrapped.collectAsStateWithLifecycle()
    fun go(route: Route) { onDismiss(); actions.open(route) }
    // Only someone near can be joined.
    val around by actions.graph.connect.around.collectAsStateWithLifecycle()
    val near by actions.graph.share.near.collectAsStateWithLifecycle()
    // Let in from here: Now Playing opens, and this would be over it.
    val joinedNow = actions.graph.share.joined.collectAsStateWithLifecycle().value != null
    val wasIn = remember { joinedNow }
    LaunchedEffect(joinedNow) { if (joinedNow && !wasIn) onDismiss() }
    LifecycleResumeEffect(Unit) {
        actions.graph.share.look(true, hard = true)
        onPauseOrDispose { actions.graph.share.look(false, hard = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        // Opened by holding select on a card.
        modifier = Modifier.ignoreHeldSelect(),
        icon = { ListeningBars(listeners.any { !it.paused }, height = 20.dp) },
        title = { Text(stringResource(R.string.home_listening)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                listeners.forEachIndexed { i, l ->
                    if (i > 0) HorizontalDivider()
                    ListenerDetails(l, now, (playlists.orEmpty() + wrapped.map { it.playlist }).find { it.id == l.playlistId }?.name, ::go)
                    val share = actions.graph.share
                    val joined by share.joined.collectAsStateWithLifecycle()
                    if (joined == null) share.someone(l)?.takeIf { s -> s.deviceId in around || near.any { it.deviceId == s.deviceId } }?.let { s -> AskToJoin(s) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
    )
}

/** What to say by [deviceId] about the last try at joining it, while this is on screen. */
@Composable
fun rememberRefusal(deviceId: String): String? {
    val share = LocalActions.current.graph.share
    DisposableEffect(share) { share.shown++; onDispose { share.shown-- } }
    val refused by share.refused.collectAsStateWithLifecycle()
    return refused?.takeIf { it.first == deviceId }?.second
}

/** Asks to join [s]'s queue, and shows that it's waiting for them. */
@Composable
fun AskToJoin(s: Sharing.Someone) {
    val share = LocalActions.current.graph.share
    val asking by share.asking.collectAsStateWithLifecycle()
    val refusal = rememberRefusal(s.deviceId)
    when {
        asking?.deviceId == s.deviceId -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.share_asking, s.user), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = share::stopAsking) { Text(stringResource(R.string.common_cancel)) }
        }
        else -> Column {
            TextButton(onClick = { share.ask(s) }, enabled = asking == null) {
                Icon(Icons.Filled.GroupAdd, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.share_ask))
            }
            if (refusal != null) Text(refusal, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 12.dp))
        }
    }
}

@Composable
private fun ListenerDetails(l: Listener, now: Long, playlistName: String?, go: (Route) -> Unit) {
    val s = l.song
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                for (u in (listOf(l.user) + l.with).take(4)) UserAvatar(LocalActions.current.graph, u, Modifier.size(28.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(listenerNames(listOf(l)), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(stateText(l, now), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (s != null) {
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(s.coverArt, Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)).dimIfLocked(s), size = 120)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(Modifier.dimIfLocked(s), verticalAlignment = Alignment.CenterVertically) {
                        Text(s.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        LockedMark(s)
                    }
                    val artistId = s.artistId ?: s.artists.singleOrNull()?.id
                    LinkLine(s.artistLine, Icons.Filled.Person, artistId?.let { { go(Route.Artist(it)) } })
                    LinkLine(s.album.orEmpty(), Icons.Filled.Album, s.albumId?.let { { go(Route.Album(it)) } })
                }
            }
        }
        if (playlistName != null && l.playlistId != null) {
            LinkLine(stringResource(R.string.listening_from, playlistName), Icons.AutoMirrored.Filled.QueueMusic, { go(Route.Playlist(l.playlistId)) })
        }
        DeviceLine(l)
    }
}

/** "Playing · 3:12 of 7:19", "Playing" (another app says no more), or "Paused". */
@Composable
private fun stateText(l: Listener, now: Long): String {
    if (l.paused) return stringResource(R.string.listening_paused)
    val at = l.positionAt(now)
    val length = l.song?.duration ?: 0
    if (at == null || length <= 0) return stringResource(R.string.listening_playing)
    val secs = (at / 1000).toInt().coerceIn(0, length)
    return stringResource(R.string.listening_playing_at, formatDuration(secs), formatDuration(length))
}

/** A line that opens something when [onClick] is given. */
@Composable
private fun LinkLine(text: String, icon: ImageVector, onClick: (() -> Unit)?) {
    if (text.isBlank()) return
    val m = if (onClick != null) Modifier.highlightClickable(onClick = onClick) else Modifier
    Row(m.padding(vertical = 4.dp, horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (onClick != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "📱 Galaxy Fold", then "↳ 🔊 Kitchen speaker" when it plays elsewhere; another app is just its name. */
@Composable
private fun DeviceLine(l: Listener) {
    val device = if (l.isApp && l.device.equals(ListeningRules.CLIENT, ignoreCase = true)) stringResource(R.string.app_name) else l.device
    val out = l.output?.let { outputLabel(it) }
    val said = if (out == null) device else stringResource(R.string.listening_through, device, out)
    // The output on a line of its own, under the device: a speaker's name can be long.
    Column(Modifier.padding(top = 4.dp).clearAndSetSemantics { contentDescription = said }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (l.isApp) Icons.Filled.Apps else kindIcon(l.deviceKind!!), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(8.dp))
            Text(device, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (out != null && l.output != null) Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.SubdirectoryArrowRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
            Icon(outputIcon(l.output), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(8.dp))
            Text(out, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun outputLabel(o: Output): String? = when (o.kind) {
    ListeningRules.OUT_HEADPHONES -> stringResource(R.string.listening_output_headphones)
    ListeningRules.OUT_BLUETOOTH -> stringResource(R.string.listening_output_bluetooth)
    ListeningRules.OUT_CAR -> stringResource(R.string.listening_output_car)
    else -> o.name?.takeIf { it.isNotBlank() }
}

private fun outputIcon(o: Output): ImageVector = when (o.kind) {
    ListeningRules.OUT_HEADPHONES -> Icons.Filled.Headphones
    ListeningRules.OUT_BLUETOOTH -> Icons.Filled.Bluetooth
    ListeningRules.OUT_CAR -> Icons.Filled.DirectionsCar
    else -> kindIcon(o.kind.takeIf { it in DEVICE_KINDS } ?: Peer.KIND_SPEAKER)
}

private val DEVICE_KINDS = setOf(Peer.KIND_SPEAKER, Peer.KIND_SPEAKER_GROUP, Peer.KIND_TV, Peer.KIND_PHONE, Peer.KIND_HEADSET, Peer.KIND_COMPUTER)
