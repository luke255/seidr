package eu.bradshaw.seidr.ui.accounts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.ui.AppActions
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.components.PickedPicture
import eu.bradshaw.seidr.ui.components.PictureCropDialog
import eu.bradshaw.seidr.ui.components.loadBitmap
import eu.bradshaw.seidr.ui.components.pickedPicture
import eu.bradshaw.seidr.ui.components.renderPicture
import kotlinx.coroutines.CancellationException

/** Whether the account in use can have a picture: Navidrome keeps it (0.61+), and the guest's is nobody's. */
@Composable
fun canSetProfilePicture(graph: Graph): Boolean = graph.playlistPictures.supported.collectAsStateWithLifecycle().value && !graph.readOnly

/** Frames [picked], then makes it the picture of the account in use. */
@Composable
fun FrameProfilePicture(picked: PickedPicture, onDone: () -> Unit) {
    val actions = LocalActions.current
    val changed = stringResource(R.string.accounts_picture_changed)
    PictureCropDialog(picked, title = stringResource(R.string.accounts_picture), round = true, onDismiss = onDone, onSave = { frame ->
        onDone()
        actions.editProfilePicture(changed) { p -> actions.graph.avatars.set(p, renderPicture(picked, frame)) }
    })
}

/** Changes the picture of the account in use, saying [done] or why not. */
fun AppActions.editProfilePicture(done: String, edit: suspend (eu.bradshaw.seidr.data.Profile) -> Unit) {
    val p = graph.settings.active.value ?: return
    launch {
        try {
            edit(p)
            toast(done)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            toast(graph.app.getString(R.string.common_edit_failed, e.message ?: e.javaClass.simpleName))
        }
    }
}

/** Use as profile picture (a song's, album's or playlist's ⋮): its cover, to frame and keep. */
@Composable
fun ArtAsProfilePicture() {
    val actions = LocalActions.current
    val id = actions.profileArt ?: return
    var picked by remember(id) { mutableStateOf<PickedPicture?>(null) }
    val failed = stringResource(R.string.accounts_picture_unloadable)
    LaunchedEffect(id) {
        val bitmap = try { loadBitmap(actions.graph.app, id, 900) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        if (bitmap == null) { actions.profileArt = null; actions.toast(failed) } else picked = pickedPicture(bitmap)
    }
    picked?.let { FrameProfilePicture(it) { actions.profileArt = null } }
}
