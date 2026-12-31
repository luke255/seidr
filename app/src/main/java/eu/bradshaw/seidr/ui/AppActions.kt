package eu.bradshaw.seidr.ui

import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.BadKind
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.sync.EditResult
import eu.bradshaw.seidr.ui.screens.LibTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Things any screen can ask for: navigation, playback, snackbars and the
 * shared dialogs. Provided once from [MainScreen] via [LocalActions].
 */
class AppActions(
    val graph: Graph,
    val nav: Navigator,
    internal val snackbar: SnackbarHostState,
    private val scope: CoroutineScope,
) {
    val player get() = graph.player

    /** Songs waiting for the "Add to playlist" picker, or null when it's closed. */
    var addToPlaylist by mutableStateOf<List<Song>?>(null)
    /** The song a journey starts from, while its end is being picked (`JourneyDialog`), or null. */
    var journeyFrom by mutableStateOf<Song?>(null)
    /** The card up to share (Share as picture, in song, album and playlist menus), or null. */
    var shareCard by mutableStateOf<eu.bradshaw.seidr.ui.components.ShareCard?>(null)
    /** A cover on its way to being this account's picture (Use as profile picture), or null. */
    var profileArt by mutableStateOf<String?>(null)
    /** An add waiting on "Already added": the song is in that playlist already. */
    var alreadyAdded by mutableStateOf<PendingAdd?>(null)
    /** A download was just switched on: the moment to ask about notifications (`NotificationsDialog`), if nobody has. */
    var downloadAsked by mutableStateOf(false)
    var nowPlayingOpen by mutableStateOf(false)
    var queueOpen by mutableStateOf(false)
    /** Now Playing or the queue is over the screens. */
    val sheetOpen get() = nowPlayingOpen || queueOpen
    /** An album's or playlist's art, full screen over everything; null when it's closed. */
    var fullArt by mutableStateOf<eu.bradshaw.seidr.ui.components.FullArt?>(null)
    /** The Wrapped! story playing over everything (Now Playing and the queue can cover it); null when there's none. */
    var wrapped by mutableStateOf<eu.bradshaw.seidr.ui.wrapped.WrappedShow?>(null)

    /** A playlist as it's listed, where the folder of Wrapped!s is one. */
    fun openPlaylist(id: String) = open(if (id == eu.bradshaw.seidr.data.WrappedRules.FOLDER) Route.WrappedFolder else Route.Playlist(id))

    fun open(route: Route) {
        nowPlayingOpen = false
        queueOpen = false
        fullArt = null
        wrapped = null
        nav.push(route)
    }

    /** Library at its root, on [tab] with nothing filtered out (Home's "see all" arrows). */
    fun openLibrary(tab: LibTab) {
        nowPlayingOpen = false
        queueOpen = false
        nav.library.show(tab)
        nav.showRoot(Tab.LIBRARY)
    }

    fun toast(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }

    fun queue(songs: List<Song>) {
        if (player.addToQueue(songs)) toast(graph.app.resources.getQuantityString(R.plurals.menu_added_to_queue, songs.size, songs.size))
    }

    private var finding: kotlinx.coroutines.Job? = null

    /** Plays [song], then the songs the server says sound like it. */
    fun songRadio(song: Song) = playFound(graph.app.getString(R.string.menu_radio_of, song.title), R.string.menu_radio_none) { graph.library.songRadio(song) }

    /** Plays the songs that lead from [from] to [to]. */
    fun journey(from: Song, to: Song) = playFound("${from.title} → ${to.title}", R.string.menu_journey_none) { graph.library.journey(from.id, to.id) }

    /** In the server's own order, so with shuffle off. A second one asked for takes the first's place. */
    private fun playFound(name: String, none: Int, find: suspend () -> List<Song>) {
        finding?.cancel()
        finding = scope.launch {
            try {
                val songs = find()
                if (songs.isEmpty()) toast(graph.app.getString(none)) else player.playContext(songs, 0, name, shuffle = false)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                toast(graph.app.getString(R.string.common_cant_reach_server))
            }
        }
    }

    fun toggleLike(songId: String) {
        if (graph.readOnly) return toast(graph.app.getString(R.string.common_read_only_guest))
        scope.launch {
            val now = songId !in graph.library.starredSongs.value
            if (!graph.library.setSongStarred(songId, now)) toast(graph.app.getString(R.string.common_cant_reach_server))
            else {
                toast(graph.app.getString(if (now) R.string.common_loved else R.string.common_unloved))
                graph.lovedChanged()
            }
        }
    }

    /** Reports [songId] to a "Bad: " playlist, or takes the report back. */
    fun reportBad(kind: BadKind, songId: String) {
        if (graph.readOnly) return toast(graph.app.getString(R.string.common_read_only_guest))
        scope.launch { toast(graph.bad.toggle(kind, songId)) }
    }

    fun report(result: EditResult, applied: String) {
        toast(when (result) {
            EditResult.Applied -> applied
            EditResult.Queued -> graph.app.getString(R.string.common_edit_queued)
            EditResult.Conflict -> graph.app.getString(R.string.common_edit_conflict)
            is EditResult.Failed -> graph.app.getString(R.string.common_edit_failed, result.message)
        })
    }

    /**
     * As [report], and when the edit went through, the snackbar offers Undo, which
     * runs [undo] (reporting its own result) if tapped.
     */
    fun report(result: EditResult, applied: String, undo: suspend () -> Unit) {
        if (result != EditResult.Applied) return report(result, applied)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            // Compose's own durations are 4 or 10 s. Longer if accessibility settings ask for it.
            val shown = if (android.os.Build.VERSION.SDK_INT < 29) UNDO_MS else graph.app.getSystemService(AccessibilityManager::class.java)
                .getRecommendedTimeoutMillis(UNDO_MS, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
            val r = withTimeoutOrNull(shown.toLong()) {
                snackbar.showSnackbar(applied, graph.app.getString(R.string.common_undo), duration = SnackbarDuration.Indefinite)
            }
            if (r == SnackbarResult.ActionPerformed) undo()
        }
    }

    /**
     * Adds [songIds] to the playlist, with Undo. A single song that's already in it
     * asks first ([alreadyAdded]) unless [anyway]. The check asks the server, briefly,
     * else goes by the display cache; no answer at all just adds.
     */
    fun addTo(playlistId: String, name: String, songIds: List<String>, anyway: Boolean = false) {
        scope.launch {
            var seen: List<String>? = null
            if (!anyway && songIds.size == 1) {
                seen = withTimeoutOrNull(3_000) { graph.editor.songsOf(playlistId) }
                val now = seen ?: graph.library.playlistSongs.value[playlistId]
                if (now != null && songIds[0] in now) {
                    alreadyAdded = PendingAdd(playlistId, name, songIds)
                    return@launch
                }
            }
            val r = graph.editor.add(playlistId, songIds, seen)
            report(r, graph.app.getString(R.string.menu_added_to, name)) {
                report(graph.editor.undoAdd(playlistId, songIds), graph.app.getString(R.string.playlist_removed_from, name))
            }
        }
    }

    fun launch(block: suspend CoroutineScope.() -> Unit) = scope.launch(block = block)

    private companion object {
        /** How long Undo is offered. */
        const val UNDO_MS = 5_000
    }
}

/** An add to a playlist, held while "Already added" asks. */
data class PendingAdd(val playlistId: String, val name: String, val songIds: List<String>)

val LocalActions = compositionLocalOf<AppActions> { error("AppActions not provided") }
