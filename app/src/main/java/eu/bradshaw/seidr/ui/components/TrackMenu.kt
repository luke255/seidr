package eu.bradshaw.seidr.ui.components

import androidx.compose.ui.res.stringResource
import eu.bradshaw.seidr.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.KeyboardOptions
import eu.bradshaw.seidr.ui.selectToEdit
import eu.bradshaw.seidr.ui.ignoreHeldSelect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.LocalIsTv
import eu.bradshaw.seidr.ui.Route

/** [keepOpen]: the action changes what the menu shows rather than finishing with it. */
data class MenuAction(val label: String, val icon: ImageVector, val keepOpen: Boolean = false, val onClick: () -> Unit)

/** The track overflow menu: add to playlist, queue, go to album/artist, share, like. */
@Composable
fun TrackMenu(song: Song, expanded: Boolean, onDismiss: () -> Unit, extra: List<MenuAction> = emptyList()) {
    // Every row has one, so there's nothing to it until it's first opened (and then it stays, to fade out).
    val opened = remember { booleanArrayOf(false) }
    if (expanded) opened[0] = true
    if (!opened[0]) return
    val actions = LocalActions.current
    val starred by actions.graph.library.starredSongs.collectAsStateWithLifecycle()
    val liked = song.id in starred
    val isTv = LocalIsTv.current
    val sonic by actions.graph.sonic.on.collectAsStateWithLifecycle()
    val online by actions.graph.status.online.collectAsStateWithLifecycle()
    val joined by actions.graph.share.joined.collectAsStateWithLifecycle()
    LaunchedEffect(expanded) { if (expanded) actions.graph.sonic.look() }
    val badOn by actions.graph.bad.enabled.collectAsStateWithLifecycle()
    var reporting by remember(expanded) { mutableStateOf(false) }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, modifier = Modifier.ignoreHeldSelect()) {
        if (reporting) {
            ReportItems(song.id, onDismiss)
            return@DropdownMenu
        }
        Text(song.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).width(220.dp))
        fun item(label: String, icon: ImageVector, block: () -> Unit) = MenuAction(label, icon, onClick = block)
        val readOnly = actions.graph.readOnly // browsing as a kid, or the guest account
        val pictures = eu.bradshaw.seidr.ui.accounts.canSetProfilePicture(actions.graph)
        val items = buildList {
            if (!readOnly) add(item(stringResource(if (liked) R.string.menu_unlove else R.string.menu_love), if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder) {
                actions.toggleLike(song.id)
            })
            if (!readOnly) add(item(stringResource(R.string.menu_add_to_playlist), Icons.AutoMirrored.Filled.PlaylistAdd) { actions.addToPlaylist = listOf(song) })
            add(item(stringResource(R.string.menu_add_to_queue), Icons.AutoMirrored.Filled.QueueMusic) { actions.queue(listOf(song)) })
            // A kid in someone's queue can only add songs to it.
            if (sonic && online && !song.locked && joined?.limited != true) {
                add(item(stringResource(R.string.menu_song_radio), Icons.Filled.Radio) { actions.songRadio(song) })
                add(item(stringResource(R.string.menu_journey), Icons.Filled.Route) { actions.journeyFrom = song })
            }
            song.albumId?.let { id -> add(item(stringResource(R.string.menu_go_to_album), Icons.Filled.Album) { actions.open(Route.Album(id)) }) }
            song.artistId?.let { id -> add(item(stringResource(R.string.menu_go_to_artist), Icons.Filled.Person) { actions.open(Route.Artist(id)) }) }
            // TV has no share sheet worth the name.
            if (!isTv) add(item(stringResource(R.string.menu_share_picture), Icons.Outlined.Image) { actions.shareCard = songCard(song) })
            if (pictures) song.coverArt?.let { art -> add(item(stringResource(R.string.accounts_use_as_picture), Icons.Outlined.AccountCircle) { actions.profileArt = art }) }
            addAll(extra)
            if (badOn && !readOnly) add(MenuAction(stringResource(R.string.menu_report_a_problem), Icons.Outlined.Flag, keepOpen = true) { reporting = true })
        }
        items.forEach { a ->
            DropdownMenuItem(
                text = { Text(a.label) },
                leadingIcon = { Icon(a.icon, null) },
                onClick = { if (!a.keepOpen) onDismiss(); a.onClick() },
            )
        }
    }
}

/** Picker for "Add to playlist": the user's editable playlists plus "New playlist". */
@Composable
fun AddToPlaylistDialog() {
    val actions = LocalActions.current
    AlreadyAddedDialog()
    val songs = actions.addToPlaylist ?: return
    val graph = actions.graph
    val playlists by graph.library.playlists.collectAsStateWithLifecycle()
    val folders by graph.library.folders.collectAsStateWithLifecycle()
    val server by graph.settings.server.collectAsStateWithLifecycle()
    val me = server?.username
    val createFailed = stringResource(R.string.menu_create_failed)
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val created = stringResource(R.string.menu_created, name.trim())
    // The folders that are open.
    var open by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(Unit) { runCatching { graph.library.refreshPlaylists() } }
    val dismiss = { actions.addToPlaylist = null }

    if (creating) {
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.menu_new_playlist)) },
            text = { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.menu_playlist_name)) }, singleLine = true, modifier = Modifier.selectToEdit()) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    dismiss()
                    actions.launch {
                        val id = graph.editor.create(name.trim(), songs.map { it.id })
                        if (id == null) actions.toast(createFailed)
                        else {
                            actions.toast(created)
                            runCatching { graph.library.refreshPlaylists() }
                        }
                    }
                }) { Text(stringResource(R.string.menu_create)) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) } },
        )
        return
    }

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.menu_add_to_playlist)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item {
                    PickerRow(stringResource(R.string.menu_new_playlist), Icons.Filled.Add) { creating = true }
                }
                // A Wrapped! is as its maker left it.
                val editable = playlists.orEmpty().filter { !it.readonly && (me == null || it.ownedBy(me)) }
                val byId = playlists.orEmpty().associateBy { it.id }
                items(folders.rows(byId.keys.toList(), editable.mapTo(HashSet()) { it.id }, open), key = { it.id }) { row ->
                    val p = byId[row.id] ?: return@items
                    val isOpen = row.id in open
                    val toggle = { open = if (isOpen) open - row.id else open + row.id }
                    Row(
                        Modifier.fillMaxWidth()
                            // Screen readers say which it is from the action that's offered.
                            .then(if (!row.folder) Modifier else Modifier.semantics { if (isOpen) collapse { toggle(); true } else expand { toggle(); true } })
                            .clickable {
                                if (row.folder) toggle()
                                else { dismiss(); actions.addTo(p.id, p.name, songs.map { it.id }) }
                            }.padding(start = 20.dp * minOf(row.depth, 4), top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(p.coverArt, Modifier.size(40.dp), size = 120)
                        Spacer(Modifier.width(12.dp))
                        Text(p.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (row.folder) Icon(if (isOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

/** Asks before adding a song to a playlist that already has it. */
@Composable
private fun AlreadyAddedDialog() {
    val actions = LocalActions.current
    val add = actions.alreadyAdded ?: return
    val dismiss = { actions.alreadyAdded = null }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.menu_already_added)) },
        text = { Text(stringResource(R.string.menu_already_in, add.name)) },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                actions.addTo(add.playlistId, add.name, add.songIds, anyway = true)
            }) { Text(stringResource(R.string.menu_add_anyway)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.menu_dont_add)) } },
    )
}

@Composable
private fun PickerRow(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(40.dp).padding(8.dp))
        Spacer(Modifier.width(12.dp))
        Text(label)
    }
}
