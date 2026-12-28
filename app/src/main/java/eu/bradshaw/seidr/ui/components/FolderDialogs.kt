package eu.bradshaw.seidr.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.FolderTree
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.db.DownloadState
import eu.bradshaw.seidr.data.db.SourceType
import eu.bradshaw.seidr.data.playlistOrder
import eu.bradshaw.seidr.sync.EditResult
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.screens.songsText
import eu.bradshaw.seidr.ui.selectToEdit

/** "1 playlist" / "N playlists", from resources. */
@Composable
fun playlistsText(n: Int): String = pluralStringResource(R.plurals.folder_playlists, n, n)

/** What a playlist has in it: songs, or for a folder how many playlists (and, if it plays as one, songs). */
@Composable
fun playlistFacts(p: Playlist, folders: FolderTree): String = when {
    folders.isPlain(p.id) -> playlistsText(folders.children(p.id).size)
    folders.isFolder(p.id) -> playlistsText(folders.children(p.id).size) + " · " + songsText(p.songCount)
    else -> songsText(p.songCount)
}

/** A tick box and what it's for, in a dialog that makes a playlist or folder. */
@Composable
fun CreateChoice(label: String, chosen: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    Row(
        modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).toggleable(chosen, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(chosen, null)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Folders are Navidrome's smart playlists underneath, and a kid's or the guest's login makes none. */
@Composable
fun canUseFolders(): Boolean {
    val graph = LocalActions.current.graph
    val smart by graph.smart.available.collectAsStateWithLifecycle()
    return smart && !graph.readOnly && !graph.kids.isKid
}

/** Playlists that count as downloaded: a download source, or every track is on the phone anyway. */
@Composable
fun rememberOfflinePlaylists(): Set<String> {
    val graph = LocalActions.current.graph
    val sources by graph.downloads.sources.collectAsStateWithLifecycle()
    val downloads by graph.downloads.all.collectAsStateWithLifecycle()
    val playlistSongs by graph.library.playlistSongs.collectAsStateWithLifecycle()
    return remember(sources, downloads, playlistSongs) {
        val done = downloads.filterValues { it.state == DownloadState.DONE }.keys
        val covered = playlistSongs.filter { (_, ids) -> ids.isNotEmpty() && done.containsAll(ids) }.keys
        val prefix = SourceType.sourceId(SourceType.PLAYLIST, "")
        covered + sources.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
    }
}

/** Where to put the playlist or folder [playlist]: a folder there is, a new one, or none. */
@Composable
fun MoveToFolderDialog(playlist: Playlist, onDismiss: () -> Unit) {
    val actions = LocalActions.current
    val graph = actions.graph
    val tree by graph.library.folders.collectAsStateWithLifecycle()
    val playlists by graph.library.playlists.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(false) }
    val current = tree.parent(playlist.id)
    val movedOut = current?.let { stringResource(R.string.folder_moved_out, tree.short(it)) }.orEmpty()

    if (naming) {
        var name by remember { mutableStateOf("") }
        var combined by remember { mutableStateOf(false) }
        val created = stringResource(R.string.menu_created, name.trim())
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.folder_new)) },
            text = {
                Column {
                    OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.library_name)) }, singleLine = true, modifier = Modifier.selectToEdit())
                    CreateChoice(stringResource(R.string.folder_combine_choice), combined) { combined = it }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    onDismiss()
                    // Where the playlist was, so it only gains a level.
                    actions.launch { actions.report(graph.folders.create(name.trim(), listOf(playlist.id), combined, current), created) }
                }) { Text(stringResource(R.string.library_create)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
        )
        return
    }

    val app = graph.app
    fun move(folder: String?, done: String) {
        onDismiss()
        val gone = tree.emptied(playlist.id, to = folder)
        actions.launch {
            val r = graph.folders.move(listOf(playlist.id), folder)
            if (r == EditResult.Applied) actions.nav.drop(gone)
            actions.report(r, done)
        }
    }
    val folders = remember(tree, playlists, playlist.id) {
        playlists.orEmpty().filter { !graph.library.isOthers(it) && it.id != current && tree.canMove(playlist.id, it.id) }
            .sortedWith(playlistOrder { tree[it.id]?.name ?: it.name })
    }
    // It would leave its folder with nothing.
    val emptied = remember(tree, playlist.id) { tree.emptied(playlist.id).lastOrNull() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_move)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                if (emptied != null) item { Text(stringResource(R.string.folder_empties, tree.short(emptied)), Modifier.padding(bottom = 8.dp)) }
                item { FolderRow(stringResource(R.string.folder_new), null, Icons.Filled.CreateNewFolder) { naming = true } }
                if (current != null) item { FolderRow(stringResource(R.string.folder_none), null, Icons.Filled.FolderOff) { move(null, movedOut) } }
                items(folders, key = { it.id }) { f ->
                    FolderRow(f.name, tree.path(f.id), Icons.Filled.Folder) { move(f.id, app.getString(R.string.folder_moved, f.name)) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun FolderRow(name: String, path: String?, icon: ImageVector, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(40.dp).padding(8.dp))
        Spacer(Modifier.width(12.dp))
        NameAndPath(name, path)
    }
}

/** A playlist's name, over the folders it's in. */
@Composable
fun NameAndPath(name: String, path: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (path != null) Text(path, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Picks which of the user's playlists go in [folder], or in a new one (null). */
@Composable
fun PickPlaylistsDialog(folder: String?, onDismiss: () -> Unit, onPick: (List<String>) -> Unit) {
    val graph = LocalActions.current.graph
    val tree by graph.library.folders.collectAsStateWithLifecycle()
    val playlists by graph.library.playlists.collectAsStateWithLifecycle()
    val wrapped by graph.library.wrapped.collectAsStateWithLifecycle()
    var picked by remember { mutableStateOf(emptyList<String>()) }
    val choices = remember(tree, playlists, wrapped, folder) {
        playlists.orEmpty().filter { p ->
            !graph.library.isOthers(p) && wrapped.none { it.id == p.id } && (folder == null || (tree.parent(p.id) != folder && tree.canMove(p.id, folder)))
        }.sortedWith(playlistOrder { tree[it.id]?.name ?: it.name })
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_pick)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(choices, key = { it.id }) { p ->
                    Row(
                        Modifier.fillMaxWidth().toggleable(p.id in picked, role = Role.Checkbox, onValueChange = { on -> picked = if (on) picked + p.id else picked - p.id })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(p.id in picked, null)
                        Spacer(Modifier.width(12.dp))
                        NameAndPath(p.name, tree.path(p.id))
                    }
                }
            }
        },
        confirmButton = {
            // A folder goes with everything in it, so nothing picked under a picked one moves by itself.
            TextButton(enabled = picked.isNotEmpty(), onClick = { onDismiss(); onPick(picked.filter { id -> tree.ancestors(id).none { it in picked } }) }) {
                Text(stringResource(if (folder == null) R.string.library_create else R.string.folder_add_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
