package eu.bradshaw.seidr.ui.screens

import eu.bradshaw.seidr.data.Star
import eu.bradshaw.seidr.ui.components.StarButton
import eu.bradshaw.seidr.ui.components.ListenerBadges
import eu.bradshaw.seidr.ui.components.ListeningStrip
import eu.bradshaw.seidr.ui.components.rememberListeners
import eu.bradshaw.seidr.ui.components.rememberTopSongs

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.Image
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.LaunchedEffect
import eu.bradshaw.seidr.data.WrappedRules
import eu.bradshaw.seidr.ui.ArtPage
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.rememberedFocus
import eu.bradshaw.seidr.ui.wrapped.WrappedShow
import java.time.LocalDate
import java.time.MonthDay
import eu.bradshaw.seidr.ui.LocalIsTv
import eu.bradshaw.seidr.ui.components.Cover
import eu.bradshaw.seidr.ui.components.PickedPicture
import eu.bradshaw.seidr.ui.components.PictureCropDialog
import eu.bradshaw.seidr.ui.components.loadPicture
import eu.bradshaw.seidr.ui.components.renderPicture
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Switch
import androidx.compose.ui.draw.scale
import eu.bradshaw.seidr.ui.Route
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.KeyboardOptions
import eu.bradshaw.seidr.ui.selectToEdit
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.data.db.OfflineSource
import eu.bradshaw.seidr.data.db.SourceType
import eu.bradshaw.seidr.ui.LocalActions
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Folder
import eu.bradshaw.seidr.ui.wrapped.PlaylistCover
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import eu.bradshaw.seidr.ui.components.CollectionLayout
import eu.bradshaw.seidr.ui.components.FilterPill
import eu.bradshaw.seidr.ui.components.DownloadedBadge
import eu.bradshaw.seidr.ui.components.GridTile
import eu.bradshaw.seidr.ui.components.playlistFacts
import eu.bradshaw.seidr.ui.primaryFocus
import eu.bradshaw.seidr.ui.components.MoveToFolderDialog
import eu.bradshaw.seidr.ui.components.PickPlaylistsDialog
import eu.bradshaw.seidr.ui.components.canUseFolders
import eu.bradshaw.seidr.ui.components.playlistsText
import eu.bradshaw.seidr.ui.components.rememberOfflinePlaylists
import eu.bradshaw.seidr.ui.components.ShareCard
import eu.bradshaw.seidr.ui.components.cardCovers
import eu.bradshaw.seidr.ui.components.LocalWideShell
import eu.bradshaw.seidr.ui.wrapped.WrappedCover
import eu.bradshaw.seidr.ui.wrapped.WrappedPageBackdrop
import eu.bradshaw.seidr.ui.wrapped.wrappedLook
import eu.bradshaw.seidr.ui.components.TrackSortButton
import eu.bradshaw.seidr.data.Featured
import eu.bradshaw.seidr.data.FeaturedRules
import eu.bradshaw.seidr.data.TrackOrder
import eu.bradshaw.seidr.sync.EditResult
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Campaign
import eu.bradshaw.seidr.data.TrackSort
import eu.bradshaw.seidr.ui.components.HeaderFacts
import eu.bradshaw.seidr.ui.components.approvedCount
import eu.bradshaw.seidr.ui.components.rememberAllDownloaded
import eu.bradshaw.seidr.ui.components.Load
import eu.bradshaw.seidr.ui.components.LoadContent
import eu.bradshaw.seidr.ui.components.MenuAction
import eu.bradshaw.seidr.ui.components.Mosaic
import eu.bradshaw.seidr.ui.components.FullArt
import eu.bradshaw.seidr.ui.components.TrackRow
import eu.bradshaw.seidr.ui.components.dragHandle
import eu.bradshaw.seidr.ui.components.LiftHandle
import eu.bradshaw.seidr.ui.components.formatLongDuration
import androidx.compose.ui.res.stringResource
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.ui.components.rememberReorderState
import eu.bradshaw.seidr.ui.components.reorderable
import kotlinx.coroutines.launch
import eu.bradshaw.seidr.ui.components.reloadOnChanges
import eu.bradshaw.seidr.ui.components.reloaded
import kotlinx.coroutines.Job

class PlaylistVm(private val graph: Graph, val id: String) : ViewModel() {
    var state by mutableStateOf<Load<Playlist>>(Load.Loading)
        private set

    init {
        load()
        // Changes made anywhere (here, another app, another device) must show here.
        viewModelScope.launch {
            graph.library.playlistEdited.collect { if (it == id) load(quiet = true) }
        }
        // A scan can change its songs' details (and a smart playlist's songs).
        reloadOnChanges(graph) { load(quiet = true) }
        // Opening a playlist is a sync trigger (cheap when nothing changed).
        if (SourceType.sourceId(SourceType.PLAYLIST, id) in graph.downloads.sources.value) {
            graph.sync.request(setOf(SourceType.sourceId(SourceType.PLAYLIST, id)))
        }
    }

    private var loading: Job? = null

    /** [quiet]: a live update, so a failure keeps what's showing. Changes come in bursts; the latest load wins. */
    fun load(quiet: Boolean = false) {
        loading?.cancel()
        loading = viewModelScope.launch {
            if (state !is Load.Ready) state = Load.Loading
            state = state.reloaded(runCatching { graph.library.playlist(id) }, quiet)
        }
    }
}

@Composable
fun PlaylistScreen(id: String) {
    val actions = LocalActions.current
    val graph = actions.graph
    val vm = viewModel(key = "playlist:$id") { PlaylistVm(graph, id) }
    LoadContent(vm.state, vm::load) { playlist -> PlaylistContent(playlist, vm) }
}

@Composable
private fun PlaylistContent(playlist: Playlist, vm: PlaylistVm) {
    val actions = LocalActions.current
    val graph = actions.graph
    val ui by graph.player.ui.collectAsStateWithLifecycle()
    val server by graph.settings.server.collectAsStateWithLifecycle()
    val canStarPlaylists by graph.library.canStarPlaylists.collectAsStateWithLifecycle()
    val me = server?.username
    val mine = playlist.ownedBy(me)
    // A Wrapped! is its maker's: nothing about it changes here, but a copy can be kept.
    val wrappeds by graph.library.wrapped.collectAsStateWithLifecycle()
    val wrapped = wrappeds.find { it.id == playlist.id }
    val editable = !graph.readOnly && !playlist.readonly && mine && wrapped == null
    // Navidrome marks smart playlists read-only: their songs are the rules', which the owner edits.
    val ownSmart = !graph.readOnly && playlist.readonly && mine && wrapped == null && !graph.kids.isKid
    val smartIds by graph.smart.ids.collectAsStateWithLifecycle()
    val smart = playlist.readonly && wrapped == null && (mine || playlist.id in smartIds)
    // Sharing is the owner's call; anyone else can keep a copy of their own.
    val canShare = !graph.readOnly && mine && wrapped == null
    val canCopy = !graph.readOnly && (!mine || wrapped != null)
    val songs = playlist.entry
    // A view-only order (the server's stays as it is), remembered per playlist.
    val sorts by graph.settings.playlistSorts.collectAsStateWithLifecycle()
    val sortDefault by graph.settings.playlistSortDefault.collectAsStateWithLifecycle()
    // A Wrapped!'s own order is the point of it, whatever the default.
    val sort = graph.settings.playlistSort(playlist.id, sorts, if (wrapped != null) TrackOrder(TrackSort.CUSTOM) else sortDefault)
    val shown = remember(songs, sort) { sort.sort(songs) }
    val shownSongs = remember(shown) { shown.map { it.value } }
    // Anyone else playing from this playlist now (Listening now).
    val everyone = rememberListeners()
    val listening = remember(everyone, playlist.id) { everyone.filter { it.playlistId == playlist.id } }

    // A folder is a smart playlist of the playlists in it, which show above their songs.
    val folders by graph.library.folders.collectAsStateWithLifecycle()
    val playlists by graph.library.playlists.collectAsStateWithLifecycle()
    val isFolder = folders.isFolder(playlist.id)
    // One that only keeps its playlists together: nothing to play, and no songs.
    val plain = folders.isPlain(playlist.id)
    val foldersOn = canUseFolders()
    val canMove = foldersOn && mine && wrapped == null
    val offlinePlaylists = if (isFolder) rememberOfflinePlaylists() else emptySet()
    val downloadedOnly = actions.nav.library.downloadedOnly && !LocalIsTv.current
    val lastPlayed by graph.playlistPlays.lastPlayed.collectAsStateWithLifecycle()
    val playlistOrder by graph.settings.playlistsSort.collectAsStateWithLifecycle()
    val inside = if (!isFolder) emptyList() else remember(folders, playlists, lastPlayed, playlistOrder, downloadedOnly, offlinePlaylists) {
        val ids = folders.children(playlist.id).toSet()
        playlistOrder.sort(playlists.orEmpty().filter { it.id in ids && (!downloadedOnly || it.id in offlinePlaylists || folders.isFolder(it.id)) }, folders.lastPlayed(lastPlayed))
    }
    // With a remote, the way down from the playlists would skip the narrow sort button.
    val sortFocus = remember { FocusRequester() }
    var moving by remember { mutableStateOf(false) }
    // The part of the year it's for, and whether it's featured for everyone, as its owner says.
    val said = rememberSaid()
    val season = FeaturedRules.season(playlist, said)
    val isFeatured = FeaturedRules.until(playlist, said, System.currentTimeMillis()) != null
    val featuredHere = rememberFeatured().find { it is Featured.OfPlaylist && it.playlist.id == playlist.id || it is Featured.Year && it.wrapped.id == playlist.id }
    val canFeature = rememberAdmin(ask = canShare)
    var seasoning by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }

    var editing by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    // Local copy for drag-reordering; keyed by position so duplicates are fine.
    val order = remember(playlist) { mutableStateListOf<Pair<Int, Song>>().apply { addAll(songs.withIndex().map { it.index to it.value }) } }
    val listState = rememberLazyListState()
    val reorder = rememberReorderState(
        listState,
        onMove = { from, to ->
            val f = order.indexOfFirst { it.first == from }
            val t = order.indexOfFirst { it.first == to }
            if (f >= 0 && t >= 0) order.add(t, order.removeAt(f))
        },
        canMoveTo = { _, to -> to is Int },
        onDragEnd = {},
    )

    val orderSaved = stringResource(R.string.playlist_order_saved)
    val removedFrom = stringResource(R.string.playlist_removed_from, playlist.name)
    val removeLabel = stringResource(R.string.playlist_remove_from_this)
    val renamed = stringResource(R.string.playlist_renamed)
    val deleted = stringResource(R.string.playlist_deleted, playlist.name)
    val featuredNow = stringResource(R.string.featured_now, dayText(MonthDay.from(LocalDate.now().plusDays(7))))
    val sharedNow = stringResource(R.string.playlist_shared_now)
    val unsharedNow = stringResource(R.string.playlist_unshared_now)
    val copied = stringResource(R.string.playlist_copied, playlist.name)
    val putBack = stringResource(R.string.playlist_put_back, playlist.name)
    val restored = stringResource(R.string.playlist_restored, playlist.name)
    val restoreFailed = stringResource(R.string.playlist_restore_failed)
    // The songs as the server has them (a kid's login sees fewer), for undoing a remove or delete.
    val serverSongs = { graph.library.playlistSongs.value[playlist.id] ?: songs.map { it.id } }
    val copyFailed = stringResource(R.string.playlist_copy_failed)
    val pictureChanged = stringResource(R.string.playlist_picture_changed)
    val pictureRemoved = stringResource(R.string.playlist_picture_removed)

    // A picture of its own, or its folder's, shows as it is; otherwise the classic mosaic of its albums.
    val pictured by graph.playlistPictures.ids.collectAsStateWithLifecycle()
    val picture = playlist.coverArt?.takeIf { playlist.id in pictured } ?: folders.picture(playlist.id)
    // Pictures are Navidrome's (0.61+), and need a photo picker (not on TV). The owner's
    // call, smart playlists included: their songs are the rules', but the picture isn't.
    val picturesOn by graph.playlistPictures.supported.collectAsStateWithLifecycle()
    val canPicture = !graph.readOnly && mine && wrapped == null && picturesOn && !LocalIsTv.current
    suspend fun editPicture(applied: String, edit: suspend () -> Unit) {
        try {
            edit()
            actions.toast(applied)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            actions.toast(graph.app.getString(R.string.common_edit_failed, e.message ?: e.javaClass.simpleName))
        }
        vm.load()
    }
    // The story plays by itself the first time, once the numbers are final; from then on there's the button.
    val playStory = wrapped?.let { w -> { first: Boolean -> actions.wrapped = WrappedShow(w, playlist, picture, first) } }
    LaunchedEffect(wrapped?.year, wrapped?.stats?.final) {
        if (wrapped == null || !wrapped.stats.final || graph.readOnly || wrapped.year in graph.wrappedSeen.years.value ||
            !WrappedRules.isCurrent(wrapped.year, LocalDate.now())) return@LaunchedEffect
        graph.wrappedSeen.mark(wrapped.year)
        playStory?.invoke(true)
    }
    // Picked, then framed (PictureCropDialog), then uploaded.
    var framing by remember { mutableStateOf<PickedPicture?>(null) }
    val notPicture = stringResource(R.string.playlist_picture_unreadable)
    val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) actions.launch {
            framing = runCatching { loadPicture(graph.app, uri) }.getOrElse { actions.toast(notPicture); null }
        }
    }
    framing?.let { picked ->
        PictureCropDialog(
            picked,
            onSave = { frame ->
                framing = null
                actions.launch { editPicture(pictureChanged) { graph.playlistPictures.set(playlist.id, renderPicture(picked, frame)) } }
            },
            onDismiss = { framing = null },
        )
    }

    val source = OfflineSource(
        SourceType.sourceId(SourceType.PLAYLIST, playlist.id), SourceType.PLAYLIST, playlist.id, playlist.name,
        coverArt = playlist.coverArt,
    )

    // A picture of its own colours the page, as a cover does an album's; the mosaic keeps the theme.
    // A Wrapped! has its year's look, with its cover drawn straight onto it.
    val year = wrapped?.year
    val look = remember(year) { year?.let(::wrappedLook) }
    val backdrop: (@Composable (Modifier) -> Unit)? = remember(year) { year?.let { y -> { m -> WrappedPageBackdrop(y, m) } } }
    val spill = if (LocalWideShell.current) 40f else 190f
    ArtPage(picture, look, backdrop) { CollectionLayout(
        title = playlist.name,
        art = { m ->
            if (wrapped != null) WrappedCover(wrapped.year, m.aspectRatio(1f), ground = false, spill = spill)
            else if (picture != null) Cover(picture, m.aspectRatio(1f), size = 600)
            else Mosaic(songs.distinctBy { it.albumId }.mapNotNull { it.coverArt }, m, fallback = playlist.coverArt)
        },
        titleInArt = wrapped != null,
        fullArt = if (wrapped != null) FullArt(null, wrapped = wrapped.year)
            else if (picture != null) FullArt(picture)
            else FullArt(playlist.coverArt, songs.distinctBy { it.albumId }.mapNotNull { it.coverArt }),
        subtitle = {
            HeaderFacts(
                listOfNotNull(
                    playlist.owner?.takeUnless { mine }?.let { stringResource(R.string.playlist_by_owner, it) },
                    folders.path(playlist.id),
                    if (isFolder) playlistsText(folders.children(playlist.id).size) else if (smart) stringResource(R.string.smart_badge) else null,
                    if (mine && playlist.public) stringResource(R.string.playlist_shared) else null,
                    season?.let(::seasonText),
                    songsText(playlist.songCount).takeUnless { plain },
                    approvedCount(songs).takeUnless { plain },
                    formatLongDuration(playlist.duration).takeUnless { plain },
                ).joinToString(" · "),
                downloaded = rememberAllDownloaded(remember(songs) { songs.map { it.id } }),
            )
        },
        onShuffle = { graph.playlistPlays.record(playlist.id); actions.player.shufflePlay(shownSongs, playlist.name, playlist.id, picture) },
        shuffleEnabled = songs.any { !it.locked } && !editing,
        onPlay = { graph.playlistPlays.record(playlist.id); actions.player.playContext(shownSongs, 0, playlist.name, shuffle = false, playlistId = playlist.id, playlistArt = picture) },
        shufflePrimary = true,
        playable = !plain,
        offline = source,
        trackCount = songs.size,
        headerExtra = {
            ListeningStrip(listening)
            if (playStory != null) FilledTonalButton({ playStory(false) }, Modifier.rememberedFocus().focusRing(CircleShape), contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                Icon(Icons.Filled.AutoAwesome, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.wrapped_play_story))
            }
        },
        listState = listState,
        topActions = {
            if (!editing && canStarPlaylists && wrapped == null) StarButton(Star.OfPlaylist(playlist.id, null))
            if (editing) {
                IconButton(onClick = {
                    editing = false
                    val desired = order.map { it.second.id }
                    val seen = songs.map { it.id }
                    if (desired != seen) actions.launch {
                        actions.report(graph.editor.reorder(playlist.id, seen, desired), orderSaved)
                        vm.load()
                    }
                }) { Icon(Icons.Filled.Check, stringResource(R.string.playlist_done)) }
            }
        },
        // A Wrapped! has its own picture to share, in the story.
        share = if (wrapped != null || plain) null else ShareCard(
            playlist.name, (playlist.owner ?: me)?.let { stringResource(R.string.playlist_by_owner, it) },
            listOfNotNull(songsText(playlist.songCount), formatLongDuration(playlist.duration)).joinToString(" · "),
            if (picture != null) listOf(picture) else cardCovers(songs.distinctBy { it.albumId }.mapNotNull { it.coverArt }, playlist.coverArt),
            playlist.name,
            top = rememberTopSongs(songs),
        ),
        showMenu = !editing,
        // After Download (the layout's): the switches, then the edits, then Delete.
        menu = if (!(editable || ownSmart || canShare || canCopy || (featuredHere != null && !graph.readOnly))) null else { close ->
            if (canShare) {
                DropdownMenuItem({ Text(stringResource(if (isFolder) R.string.folder_share else R.string.playlist_share)) }, leadingIcon = { Icon(Icons.Filled.Share, null) },
                    trailingIcon = { Switch(playlist.public, null, Modifier.scale(0.8f)) },
                    onClick = {
                        close()
                        val share = !playlist.public
                        actions.launch {
                            actions.report(graph.folders.setShared(playlist.id, share), if (share) sharedNow else unsharedNow)
                            if (!share && isFeatured) graph.featured.feature(playlist.id, false)
                            vm.load()
                            runCatching { graph.library.refreshPlaylists() }
                        }
                    })
                // For everyone's Home, so it's shared too.
                if (canFeature) DropdownMenuItem({ Text(stringResource(R.string.featured_switch)) }, leadingIcon = { Icon(Icons.Filled.Campaign, null) },
                    trailingIcon = { Switch(isFeatured, null, Modifier.scale(0.8f)) },
                    onClick = {
                        close()
                        actions.launch {
                            val r = if (isFeatured || playlist.public) EditResult.Applied else graph.folders.setShared(playlist.id, true)
                            if (r == EditResult.Applied) graph.featured.feature(playlist.id, !isFeatured)
                            // Taken off, the switch says so.
                            if (!isFeatured) actions.report(r, featuredNow)
                            if (!playlist.public) { vm.load(); runCatching { graph.library.refreshPlaylists() } }
                        }
                    })
                DropdownMenuItem({ Text(stringResource(R.string.season_menu)) }, leadingIcon = { Icon(Icons.Filled.CalendarMonth, null) },
                    onClick = { close(); seasoning = true })
            }
            if (isFolder && canMove) {
                DropdownMenuItem({ Text(stringResource(R.string.folder_combine)) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) },
                    trailingIcon = { Switch(!plain, null, Modifier.scale(0.8f)) },
                    onClick = {
                        close()
                        actions.launch {
                            val r = graph.folders.setCombined(playlist.id, plain)
                            // The page itself shows it went through.
                            if (r != eu.bradshaw.seidr.sync.EditResult.Applied) actions.report(r, "")
                        }
                    })
                DropdownMenuItem({ Text(stringResource(R.string.folder_add)) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                    onClick = { close(); adding = true })
            }
            if (canMove) {
                DropdownMenuItem({ Text(stringResource(R.string.folder_move)) }, leadingIcon = { Icon(Icons.Filled.Folder, null) },
                    onClick = { close(); moving = true })
            }
            if (ownSmart && !isFolder) {
                DropdownMenuItem({ Text(stringResource(R.string.smart_edit_rules)) }, leadingIcon = { Icon(Icons.Filled.Tune, null) },
                    onClick = { close(); actions.open(Route.SmartRules(playlist.id)) })
            }
            if (editable || ownSmart) {
                DropdownMenuItem({ Text(stringResource(R.string.playlist_rename)) }, leadingIcon = { Icon(Icons.Filled.Edit, null) },
                    onClick = { close(); renaming = true })
            }
            if (editable) {
                DropdownMenuItem({ Text(stringResource(R.string.playlist_reorder)) }, leadingIcon = { Icon(Icons.Filled.DragHandle, null) },
                    // Reordering is of the playlist's own order, so the view goes back to it.
                    onClick = { close(); graph.settings.setPlaylistSort(playlist.id, TrackOrder(TrackSort.CUSTOM)); editing = true })
            }
            if (canPicture) {
                DropdownMenuItem({ Text(stringResource(R.string.playlist_picture_change)) }, leadingIcon = { Icon(Icons.Filled.Image, null) },
                    onClick = { close(); pickPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
                if (playlist.id in pictured) {
                    DropdownMenuItem({ Text(stringResource(R.string.playlist_picture_remove)) }, leadingIcon = { Icon(Icons.Filled.HideImage, null) },
                        onClick = { close(); actions.launch { editPicture(pictureRemoved) { graph.playlistPictures.remove(playlist.id) } } })
                }
            }
            if (featuredHere != null && !graph.readOnly) HideFromFeatured(featuredHere.hides, close = close)
            if (canCopy) {
                DropdownMenuItem({ Text(stringResource(R.string.playlist_save_copy)) }, leadingIcon = { Icon(Icons.Filled.LibraryAdd, null) },
                    onClick = {
                        close()
                        actions.launch {
                            val id = graph.editor.copy(playlist.id, playlist.name)
                            if (id == null) actions.toast(copyFailed)
                            else {
                                runCatching { graph.library.refreshPlaylists() }
                                actions.toast(copied)
                                actions.open(Route.Playlist(id))
                            }
                        }
                    })
            }
            if (editable || ownSmart) {
                if (!isFolder) DropdownMenuItem({ Text(stringResource(R.string.playlist_history)) }, leadingIcon = { Icon(Icons.Filled.History, null) },
                    onClick = { close(); actions.open(Route.PlaylistHistory(playlist.id)) })
                DropdownMenuItem({ Text(stringResource(if (isFolder) R.string.folder_delete else R.string.playlist_delete)) }, leadingIcon = { Icon(Icons.Filled.Delete, null) },
                    onClick = { close(); confirmDelete = true })
            }
        },
    ) { width ->
        if (editing) {
            itemsIndexed(order, key = { _, it -> it.first }) { _, (key, song) ->
                // No placement animation on the dragged row: it already follows the finger.
                val anim = if (reorder.draggingKey == key) Modifier else Modifier.animateItem()
                Row(Modifier.fillMaxWidth().reorderable(reorder, key).then(anim), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        TrackRow(song, onClick = {}, swipeToQueue = false)
                    }
                    LiftHandle(reorder.draggingKey == key, Modifier.padding(end = 8.dp).dragHandle(reorder, key))
                }
            }
        } else {
            // Library's Downloaded filter holds in here too, and can be turned off from here.
            if (isFolder && downloadedOnly) item(key = "downloaded") {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    FilterPill(stringResource(R.string.library_downloaded), true, { actions.nav.library.downloadedOnly = false })
                }
            }
            // Two across on a phone; more where there's room.
            val across = ((width - 20.dp) / 160.dp).toInt().coerceAtLeast(2)
            val rows = inside.chunked(across)
            itemsIndexed(rows, key = { _, row -> "p:${row.first().id}" }) { n, row ->
                Row(Modifier.fillMaxWidth().padding(top = if (n == 0) 14.dp else 2.dp, start = 10.dp, end = 10.dp, bottom = 2.dp)) {
                    row.forEachIndexed { i, p ->
                        // With no play buttons, the first is where a remote starts.
                        val start = if (plain && n == 0 && i == 0) Modifier.primaryFocus() else Modifier
                        val down = if (n == rows.lastIndex && songs.size > 1 && !plain) Modifier.focusProperties {
                            // Only while it's there to go to: further down than the screen, it isn't yet.
                            if (listState.layoutInfo.visibleItemsInfo.any { it.key == "sort" }) down = sortFocus
                        } else Modifier
                        GridTile(
                            p.name, playlistFacts(p, folders), onClick = { actions.open(Route.Playlist(p.id)) },
                            art = { m -> PlaylistCover(p.id, p.coverArt, m) }, modifier = Modifier.weight(1f).then(start).then(down),
                            badge = if (p.id in offlinePlaylists) { { DownloadedBadge() } } else null,
                        )
                    }
                    repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (plain) return@CollectionLayout
            if (songs.size > 1) item(key = "sort") {
                TrackSortButton(sort, { graph.settings.setPlaylistSort(playlist.id, it) },
                    Modifier.focusRequester(sortFocus).padding(horizontal = 4.dp))
            }
            // Keyed by the playlist position, which a remove goes by too (whatever the view's order).
            itemsIndexed(shown, key = { _, (at, s) -> "$at:${s.id}" }) { i, (at, song) ->
                TrackRow(
                    song,
                    onClick = { graph.playlistPlays.record(playlist.id); actions.player.playContext(shownSongs, i, playlist.name, playlistId = playlist.id, playlistArt = picture) },
                    playing = ui.current?.songId == song.id,
                    trailing = if (listening.any { it.songId == song.id }) { { ListenerBadges(listening.filter { it.songId == song.id }) } } else null,
                    extraMenu = if (editable) listOf(MenuAction(removeLabel, Icons.Filled.RemoveCircleOutline) {
                        actions.launch {
                            val before = serverSongs()
                            actions.report(graph.editor.remove(playlist.id, song.id, at), removedFrom) {
                                actions.report(graph.editor.undoRemove(playlist.id, song.id, before), putBack)
                                vm.load()
                            }
                            vm.load()
                        }
                    }) else emptyList(),
                )
            }
        }
    } }

    if (renaming) {
        var name by remember { mutableStateOf(playlist.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.playlist_rename_title)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.selectToEdit()) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    renaming = false
                    actions.launch {
                        actions.report(graph.folders.rename(playlist.id, name.trim()), renamed)
                        vm.load()
                        runCatching { graph.library.refreshPlaylists() }
                    }
                }) { Text(stringResource(R.string.playlist_save)) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.playlist_cancel)) } },
        )
    }
    if (seasoning) SeasonDialog(season, { seasoning = false }) { graph.featured.setSeason(playlist.id, it) }
    if (moving) MoveToFolderDialog(playlist) { moving = false }
    if (adding) PickPlaylistsDialog(playlist.id, onDismiss = { adding = false }) { ids ->
        actions.launch { actions.report(graph.folders.move(ids, playlist.id), graph.app.getString(R.string.menu_added_to, playlist.name)) }
    }
    if (confirmDelete && isFolder) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.playlist_delete_title, playlist.name)) },
            text = { Text(stringResource(R.string.folder_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    actions.launch {
                        val ids = folders.children(playlist.id)
                        val above = folders.parent(playlist.id)
                        val r = graph.folders.delete(playlist.id)
                        if (ids.isEmpty()) actions.report(r, deleted)
                        else actions.report(r, deleted) {
                            actions.report(graph.folders.create(playlist.name, ids, !plain, above, playlist.public), restored)
                        }
                        if (r == eu.bradshaw.seidr.sync.EditResult.Applied) actions.nav.drop(listOf(playlist.id))
                    }
                }) { Text(stringResource(R.string.playlist_delete_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.playlist_cancel)) } },
        )
    } else if (confirmDelete) {
        val emptied = folders.emptied(playlist.id).lastOrNull()
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.playlist_delete_title, playlist.name)) },
            text = { Text(listOfNotNull(stringResource(R.string.playlist_delete_body), emptied?.let { stringResource(R.string.folder_empties, folders.short(it)) }).joinToString("\n\n")) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    actions.launch {
                        val name = playlist.name
                        val ids = serverSongs()
                        val shared = playlist.public
                        // A smart playlist comes back from its rules (and they go into its history).
                        val rules = if (playlist.readonly) try {
                            graph.smart.rulesToKeep(playlist.id)
                        } catch (_: java.io.IOException) {
                            actions.report(eu.bradshaw.seidr.sync.EditResult.Failed(graph.app.getString(R.string.sync_cant_reach)), deleted)
                            return@launch
                        } else null
                        // Its folder forgets it too, and going back into it is part of Undo.
                        val before = folders.takeIf { it.parent(playlist.id) != null }
                        val place = graph.folders.placeOf(playlist.id)
                        val r = graph.editor.delete(playlist.id)
                        actions.report(r, deleted) {
                            val id = if (rules != null) {
                                graph.smart.create(name, rules)?.also { id ->
                                    if (shared) graph.editor.setShared(id, true)
                                }
                            } else graph.editor.undoDelete(name, ids, shared)
                            if (id == null) actions.toast(restoreFailed)
                            else {
                                graph.history.restored(playlist.id, id)
                                graph.featured.restored(playlist.id, id)
                                if (before != null) graph.folders.putBack(id, place)
                                runCatching { graph.library.refreshPlaylists() }
                                actions.toast(restored)
                                actions.open(Route.Playlist(id))
                            }
                        }
                        if (r == eu.bradshaw.seidr.sync.EditResult.Applied) {
                            actions.nav.drop(folders.emptied(playlist.id) + playlist.id)
                            graph.history.deleted(playlist.id)
                            if (before != null) graph.folders.forget(playlist.id, before)
                            runCatching { graph.library.refreshPlaylists() }
                        }
                    }
                }) { Text(stringResource(R.string.playlist_delete_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.playlist_cancel)) } },
        )
    }
}

