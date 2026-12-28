package eu.bradshaw.seidr.ui.player

import androidx.compose.ui.res.stringResource
import eu.bradshaw.seidr.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import eu.bradshaw.seidr.ui.LocalPrimaryFocus
import eu.bradshaw.seidr.ui.keys
import eu.bradshaw.seidr.ui.primaryFocus
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.playback.QueueEntry
import eu.bradshaw.seidr.share.ShareRules
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.accounts.UserAvatar
import eu.bradshaw.seidr.ui.components.MetaLine
import eu.bradshaw.seidr.ui.components.formatDuration
import eu.bradshaw.seidr.ui.components.Cover
import eu.bradshaw.seidr.ui.components.LiftHandle
import eu.bradshaw.seidr.ui.components.MenuAction
import eu.bradshaw.seidr.ui.components.TrackMenu
import eu.bradshaw.seidr.ui.components.dragHandle
import eu.bradshaw.seidr.ui.components.rememberReorderState
import eu.bradshaw.seidr.ui.components.reorderable

/**
 * Shuffle and repeat sit in the header. Below: "Earlier" (what came before the current track, dimmed), "Now playing", then "Next in queue" (tracks the user added, which play
 * first), then "Next from: <context>". Drag the handle to reorder within a
 * section; swipe a row away to remove it. The screen opens with the last
 * earlier track peeking above "Now playing"; scroll up for the rest. Long-press a row for its menu,
 * which can also remove it (the way to do that with a remote).
 */
@Composable
fun QueueScreen(onClose: () -> Unit, modifier: Modifier = Modifier) {
    val actions = LocalActions.current
    val player = actions.player
    val ui by player.ui.collectAsStateWithLifecycle()
    // Clean mode: a grown-up's, for what this device plays or sends to another.
    val kids = actions.graph.kids
    val cleanHere by kids.clean.collectAsStateWithLifecycle()
    val cleanRules by kids.cleanRules.collectAsStateWithLifecycle()
    val joined by actions.graph.share.joined.collectAsStateWithLifecycle()
    val me by actions.graph.settings.server.collectAsStateWithLifecycle()
    val limited = joined?.limited == true
    val cleanAvailable = me != null && joined == null && !kids.isKid
    val clean = cleanHere
    val cleanApproved = cleanRules?.lists?.approved?.size
    val cleanFailed = stringResource(R.string.clean_lists_failed)
    var cleanBusy by remember { mutableStateOf(false) }
    val setClean: (Boolean) -> Unit = { on ->
        when {
            cleanBusy -> {}
            !on -> kids.cleanOff()
            else -> actions.launch {
                cleanBusy = true
                try { if (!kids.setClean(true)) actions.toast(cleanFailed) } finally { cleanBusy = false }
            }
        }
    }
    // Items before "Now playing" are the "Earlier" header and one row per earlier
    // track; open on the last of those rows so what just played shows above it.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = ui.index.coerceAtLeast(0))

    // Local mirror so drags feel immediate; the player gets one move on release.
    val local = remember(ui.queue, ui.index) { mutableStateListOf<QueueEntry>().apply { addAll(ui.queue) } }
    var dragKey by remember { mutableStateOf<String?>(null) }
    val userKeys = remember(ui.queue, ui.index) { ui.userRange.map { ui.queue[it].key }.toSet() }
    // Earlier tracks can't be dragged, nor dragged into.
    val upcomingKeys = remember(ui.queue, ui.index) { ui.queue.drop(ui.index + 1).map { it.key }.toSet() }

    val reorder = rememberReorderState(
        listState,
        onMove = { from, to ->
            val f = local.indexOfFirst { it.key == from }
            val t = local.indexOfFirst { it.key == to }
            if (f >= 0 && t >= 0) {
                dragKey = from as String
                local.add(t, local.removeAt(f))
            }
        },
        canMoveTo = { from, to -> to is String && to in upcomingKeys && ((from in userKeys) == (to in userKeys)) },
        onDragEnd = {
            val key = dragKey
            if (key != null) {
                val dragFrom = ui.queue.indexOfFirst { it.key == key }
                val to = local.indexOfFirst { it.key == key }
                if (dragFrom >= 0 && to >= 0 && to != dragFrom) player.moveQueueItem(dragFrom, to)
            }
            dragKey = null
        },
    )

    // Picking a track makes it the "Now playing" row, a different list item, so the
    // focused row vanishes. Follow it there rather than leaving focus nowhere.
    var hasFocus by remember { mutableStateOf(false) }
    val nowRow = LocalPrimaryFocus.current
    val input = androidx.compose.ui.platform.LocalInputModeManager.current
    LaunchedEffect(ui.current?.key) {
        kotlinx.coroutines.delay(100)
        if (!hasFocus && input.keys) nowRow?.let { runCatching { it.requestFocus() } }
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().onFocusChanged { hasFocus = it.hasFocus }) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.common_close)) }
            Text(stringResource(R.string.queue_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (!limited) {
                if (cleanAvailable) CleanButton(clean, cleanBusy) { setClean(!clean) }
                ShuffleButton(ui.shuffle, onToggle = player::toggleShuffle, onReshuffle = player::reshuffle)
                RepeatButton(ui.repeat, onClick = player::cycleRepeat)
            }
        }
        if (cleanAvailable && clean) CleanBanner(cleanApproved, onTurnOff = { setClean(false) })
        val sharing by actions.graph.settings.shareListening.collectAsStateWithLifecycle()
        if (me?.let { !it.isKid && !it.guest } == true && !sharing) PrivateBanner(onTurnOff = { actions.graph.settings.setShareListening(true) })
        val hasEarlier by actions.graph.own.earlier.collectAsStateWithLifecycle()
        // Of this device's own, from before it took up another one's.
        val lastQueue: (@Composable () -> Unit)? = if (!hasEarlier || me == null || joined != null) null else {
            { TextButton(onClick = actions.graph.own::playEarlier, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) { Text(stringResource(R.string.own_earlier)) } }
        }
        val cur = ui.current
        if (cur == null) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.queue_empty))
                lastQueue?.invoke()
            }
            return@Column
        }
        if (limited) {
            // A kid in someone's queue: theirs to look at, not to change, but for the songs they added.
            val undo = { e: QueueEntry -> if (ShareRules.same(e.by, me?.username)) ({ player.removeQueueItem(ui.queue.indexOfFirst { it.key == e.key }) }) else null }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                val seen = HashSet<String>()
                val earlier = ui.queue.take(ui.index).filter { seen.add(it.key) }
                if (earlier.isNotEmpty()) {
                    item(key = "h:earlier") { Header(stringResource(R.string.queue_earlier)) }
                    items(earlier, key = { it.key }) { e -> QueueRow(e, playing = false, past = true, onClick = null, onRemove = null, handle = null) }
                }
                item(key = "h:now") { Header(stringResource(R.string.queue_now_playing)) }
                item(key = "now") { QueueRow(cur, playing = true, onClick = null, onRemove = null, handle = null, modifier = Modifier.primaryFocus()) }
                val next = ui.queue.drop(ui.index + 1).filter { seen.add(it.key) }
                if (next.isNotEmpty()) {
                    item(key = "h:next") { Header(stringResource(R.string.queue_next)) }
                    items(next, key = { it.key }) { e -> QueueRow(e, playing = false, onClick = null, onRemove = undo(e), handle = null) }
                }
            }
            return@Column
        }
        // The list crashes if a key's there twice, and another device's queue may have one.
        val seen = HashSet<String>()
        val earlier = local.take(ui.index).filter { seen.add(it.key) }
        val user = local.filter { it.key in userKeys && seen.add(it.key) }
        val after = local.drop(ui.index + 1).filter { it.key !in userKeys && seen.add(it.key) }

        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (earlier.isNotEmpty()) {
                item(key = "h:earlier") { Header(stringResource(R.string.queue_earlier)) }
                items(earlier, key = { it.key }) { e ->
                    val remove: () -> Unit = { player.removeQueueItem(ui.queue.indexOfFirst { it.key == e.key }) }
                    SwipeRemove(onRemove = remove) {
                        QueueRow(e, playing = false, past = true,
                            onClick = { player.skipTo(ui.queue.indexOfFirst { it.key == e.key }) },
                            onRemove = remove, handle = null)
                    }
                }
            }
            item(key = "h:now") { Header(stringResource(R.string.queue_now_playing)) }
            item(key = "now") { QueueRow(cur, playing = true, onClick = {}, onRemove = null, handle = null, modifier = Modifier.primaryFocus()) }
            if (user.isNotEmpty()) {
                item(key = "h:user") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Header(stringResource(R.string.queue_next_in_queue)) }
                        TextButton(onClick = player::clearUserQueue, modifier = Modifier.padding(end = 8.dp)) { Text(stringResource(R.string.queue_clear)) }
                    }
                }
                items(user, key = { it.key }) { e ->
                    val remove: () -> Unit = { player.removeQueueItem(ui.queue.indexOfFirst { it.key == e.key }) }
                    // The whole of it moves, or what's behind the row would show, and the rows after it would cover it.
                    SwipeRemove(onRemove = remove, Modifier.reorderable(reorder, e.key)) {
                        QueueRow(e, playing = false,
                            onClick = { player.skipTo(ui.queue.indexOfFirst { it.key == e.key }) },
                            onRemove = remove, lifted = reorder.draggingKey == e.key,
                            handle = Modifier.dragHandle(reorder, e.key))
                    }
                }
            }
            if (after.isNotEmpty()) {
                item(key = "h:ctx") { Header(stringResource(R.string.queue_next_from, ui.contextName ?: stringResource(R.string.queue_fallback_context))) }
                items(after, key = { it.key }) { e ->
                    val remove: () -> Unit = { player.removeQueueItem(ui.queue.indexOfFirst { it.key == e.key }) }
                    // The whole of it moves, or what's behind the row would show, and the rows after it would cover it.
                    SwipeRemove(onRemove = remove, Modifier.reorderable(reorder, e.key)) {
                        QueueRow(e, playing = false,
                            onClick = { player.skipTo(ui.queue.indexOfFirst { it.key == e.key }) },
                            onRemove = remove, lifted = reorder.draggingKey == e.key,
                            handle = Modifier.dragHandle(reorder, e.key))
                    }
                }
            }
            lastQueue?.let { item(key = "last") { it() } }
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp))
}

@Composable
private fun SwipeRemove(onRemove: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = rememberSwipeToDismissBoxState()
    LaunchedEffect(state.currentValue) {
        if (state.currentValue != SwipeToDismissBoxValue.Settled) onRemove()
    }
    SwipeToDismissBox(state, backgroundContent = {
        Box(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = Alignment.CenterEnd) {
            Icon(Icons.Filled.Delete, stringResource(R.string.common_remove), tint = MaterialTheme.colorScheme.error)
        }
    }, modifier = modifier) { content() }
}

@Composable
private fun QueueRow(
    e: QueueEntry, playing: Boolean, onClick: (() -> Unit)?, onRemove: (() -> Unit)?,
    modifier: Modifier = Modifier, handle: Modifier? = null, lifted: Boolean = false, past: Boolean = false,
) {
    var menu by remember { mutableStateOf(false) }
    // Playing what someone's phone sent: the queue's here to change, but not the rest of their music.
    val me by LocalActions.current.graph.settings.server.collectAsStateWithLifecycle()
    val bare = me == null
    // The handle sits beside the clickable part rather than inside it, so a remote can reach it.
    Row(
        modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(
        Modifier.weight(1f)
            .then(if (onClick == null) Modifier.focusable() else if (bare) Modifier.clickable(onClick = onClick) else Modifier.combinedClickable(onLongClickLabel = stringResource(R.string.common_more), onLongClick = { menu = true }, onClick = onClick))
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
            .alpha(if (past) 0.5f else 1f),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Cover(e.coverArt, Modifier.size(44.dp), size = 120)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (playing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            MetaLine(e.artist, e.duration.takeIf { it > 0 }?.let(::formatDuration), null, MaterialTheme.typography.bodySmall)
        }
      }
        // Shared queues: who added it.
        if (e.by != null) UserAvatar(LocalActions.current.graph, e.by, Modifier.padding(horizontal = 6.dp).size(24.dp))
        if ((onClick == null || bare) && onRemove != null) IconButton(onClick = onRemove) { Icon(Icons.Filled.RemoveCircleOutline, stringResource(R.string.queue_remove)) }
        if (handle != null) LiftHandle(lifted, handle)
        if (onClick != null && !bare) Box {
            TrackMenu(
                e.asSong(), expanded = menu, onDismiss = { menu = false },
                extra = listOfNotNull(onRemove?.let { MenuAction(stringResource(R.string.queue_remove), Icons.Filled.RemoveCircleOutline, onClick = it) }),
            )
        }
    }
}
