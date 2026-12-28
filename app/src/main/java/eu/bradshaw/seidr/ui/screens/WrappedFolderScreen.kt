package eu.bradshaw.seidr.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.data.WrappedRules
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.Route
import eu.bradshaw.seidr.ui.ArtPage
import eu.bradshaw.seidr.ui.components.CollectionLayout
import eu.bradshaw.seidr.ui.components.DownloadedBadge
import eu.bradshaw.seidr.ui.components.FullArt
import eu.bradshaw.seidr.ui.components.GridTile
import eu.bradshaw.seidr.ui.components.HeaderFacts
import eu.bradshaw.seidr.ui.components.LocalWideShell
import eu.bradshaw.seidr.ui.components.playlistsText
import eu.bradshaw.seidr.ui.components.rememberOfflinePlaylists
import eu.bradshaw.seidr.ui.primaryFocus
import eu.bradshaw.seidr.ui.wrapped.PlaylistCover
import eu.bradshaw.seidr.ui.wrapped.WrappedCover
import eu.bradshaw.seidr.ui.wrapped.WrappedPageBackdrop
import eu.bradshaw.seidr.ui.wrapped.WrappedYear
import eu.bradshaw.seidr.ui.wrapped.wrappedLook

/** Every Wrapped! of theirs, as a folder that's only for keeping them together ([WrappedRules.folder]). */
@Composable
fun WrappedFolderScreen() {
    val actions = LocalActions.current
    val years by actions.graph.library.wrapped.collectAsStateWithLifecycle()
    val offline = rememberOfflinePlaylists()
    val look = remember { wrappedLook(WrappedYear.NONE) }
    val spill = if (LocalWideShell.current) 40f else 190f
    ArtPage(null, look, { m -> WrappedPageBackdrop(WrappedYear.NONE, m) }) {
        CollectionLayout(
            title = WrappedRules.FOLDER_NAME,
            art = { m -> WrappedCover(WrappedYear.NONE, m.aspectRatio(1f), ground = false, spill = spill) },
            titleInArt = true,
            fullArt = FullArt(null, wrapped = WrappedYear.NONE),
            subtitle = { HeaderFacts(playlistsText(years.size), downloaded = false) },
            onShuffle = {}, shuffleEnabled = false,
            playable = false,
            offline = null,
            trackCount = 0,
        ) { width ->
            val across = ((width - 20.dp) / 160.dp).toInt().coerceAtLeast(2)
            itemsIndexed(years.chunked(across), key = { _, row -> row.first().id }) { n, row ->
                Row(Modifier.fillMaxWidth().padding(top = if (n == 0) 14.dp else 2.dp, start = 10.dp, end = 10.dp, bottom = 2.dp)) {
                    row.forEachIndexed { i, w ->
                        GridTile(
                            w.name, songsText(w.playlist.songCount), onClick = { actions.open(Route.Playlist(w.id)) },
                            art = { m -> PlaylistCover(w.id, w.playlist.coverArt, m) },
                            modifier = Modifier.weight(1f).then(if (n == 0 && i == 0) Modifier.primaryFocus() else Modifier),
                            badge = if (w.id in offline) { { DownloadedBadge() } } else null,
                        )
                    }
                    repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
