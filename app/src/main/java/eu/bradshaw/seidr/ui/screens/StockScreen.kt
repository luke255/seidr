package eu.bradshaw.seidr.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.data.db.OfflineSource
import eu.bradshaw.seidr.data.db.SourceType
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.components.LocalWideShell
import eu.bradshaw.seidr.ui.Route
import eu.bradshaw.seidr.ui.components.AppText
import eu.bradshaw.seidr.ui.components.CoverCard
import eu.bradshaw.seidr.ui.components.cardCovers
import eu.bradshaw.seidr.ui.components.CollectionLayout
import eu.bradshaw.seidr.ui.components.ShareCard
import eu.bradshaw.seidr.ui.components.HeaderFacts
import eu.bradshaw.seidr.ui.components.Load
import eu.bradshaw.seidr.ui.components.LoadContent
import eu.bradshaw.seidr.ui.components.StarButton
import eu.bradshaw.seidr.ui.components.TrackRow
import eu.bradshaw.seidr.data.Star
import eu.bradshaw.seidr.data.Stock
import eu.bradshaw.seidr.ui.components.approvedCount
import eu.bradshaw.seidr.ui.components.formatLongDuration
import androidx.compose.ui.res.stringResource
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.ui.components.rememberAllDownloaded
import kotlinx.coroutines.launch
import eu.bradshaw.seidr.ui.components.rememberTopSongs
import eu.bradshaw.seidr.ui.components.reloadOnChanges
import eu.bradshaw.seidr.ui.components.reloaded
import kotlinx.coroutines.Job

/** What a built-in playlist is called, in the user's language. */
val Stock.title: String
    get() = AppText.res?.getString(
        when (this) {
            Stock.LOVED -> R.string.loved_title
            Stock.ANTHEMS -> R.string.stock_anthems
            Stock.HOT -> R.string.stock_hot
            Stock.REDISCOVER -> R.string.stock_rediscover
        }
    ) ?: name

/** Its download source, named as it is now; Downloads goes by its id. */
val Stock.source: OfflineSource
    get() = if (this == Stock.LOVED) OfflineSource(sourceId, SourceType.STARRED, "starred", title) else OfflineSource(sourceId, SourceType.STOCK, key, title)

/** The built-in playlists to show: Loved, then those there's anything in. The guest account has none. */
@Composable
fun rememberStock(): Map<Stock, List<String>?> {
    val graph = LocalActions.current.graph
    val starred by graph.library.starredSongs.collectAsStateWithLifecycle()
    val played by graph.library.stock.collectAsStateWithLifecycle()
    if (graph.guestAccount) return emptyMap()
    // Null until the starred list has loaded.
    return remember(starred, played) { mapOf(Stock.LOVED to starred.toList().ifEmpty { null }) + played.mapValues { (_, songs) -> songs.map { it.id } } }
}

/** A built-in playlist's card, on Home. [songs] as [rememberStock] has them. */
@Composable
fun StockCard(stock: Stock, songs: List<String>?, modifier: Modifier = Modifier) {
    val actions = LocalActions.current
    CoverCard(stock.title, songs?.let { songsText(it.size) }, null, onClick = { actions.open(Route.Stock(stock)) }, art = { m -> StockArt(stock, m) }, modifier = modifier)
}

class StockVm(private val graph: Graph, private val stock: Stock) : ViewModel() {
    var state by mutableStateOf<Load<List<Song>>>(Load.Loading)
        private set

    init {
        // Worked out from several fetches, so show the last one meanwhile.
        if (stock != Stock.LOVED) graph.library.stock.value[stock]?.let { state = Load.Ready(it) }
        load(quiet = state is Load.Ready)
        // Opening it is a sync trigger, as for playlists.
        if (stock.sourceId in graph.downloads.sources.value) graph.sync.request(setOf(stock.sourceId))
        // Loves made elsewhere add rows; un-loves just hide (below) until the next load.
        if (stock == Stock.LOVED) viewModelScope.launch {
            var known = graph.library.starredSongs.value
            graph.library.starredSongs.collect { now -> if (!known.containsAll(now)) load(quiet = true); known = now }
        }
        reloadOnChanges(graph) { load(quiet = true) }
    }

    private var loading: Job? = null

    /** [quiet]: a live update, so a failure keeps what's showing. */
    fun load(quiet: Boolean = false) {
        loading?.cancel()
        loading = viewModelScope.launch {
            state = state.reloaded(runCatching { if (stock == Stock.LOVED) graph.library.starredSongsList() else graph.library.stockSongs(stock) }, quiet)
        }
    }
}

/** A built-in playlist, with its own Download switch. */
@Composable
fun StockScreen(stock: Stock) {
    val actions = LocalActions.current
    val graph = actions.graph
    val vm = viewModel(key = "stock:${stock.key}") { StockVm(graph, stock) }
    val starred by graph.library.starredSongs.collectAsStateWithLifecycle()
    val ui by graph.player.ui.collectAsStateWithLifecycle()
    LoadContent(vm.state, vm::load) { all ->
        // Hide songs un-loved since the list loaded.
        val songs = remember(all, starred) { if (stock == Stock.LOVED) all.filter { it.id in starred } else all }
        fun play(i: Int, shuffle: Boolean? = null) {
            graph.playlistPlays.record(stock.key)
            actions.player.playContext(songs, i, stock.title, shuffle)
        }
        CollectionLayout(
            title = stock.title,
            art = { m -> StockArt(stock, m) },
            subtitle = {
                val about = when (stock) {
                    Stock.LOVED -> null
                    Stock.ANTHEMS -> R.string.stock_anthems_about
                    Stock.HOT -> R.string.stock_hot_about
                    Stock.REDISCOVER -> R.string.stock_rediscover_about
                }
                if (about != null) Text(stringResource(about), style = MaterialTheme.typography.bodyMedium, textAlign = if (LocalWideShell.current) null else TextAlign.Center)
                HeaderFacts(
                    listOfNotNull(songsText(songs.size), approvedCount(songs), formatLongDuration(songs.sumOf { it.duration }))
                        .joinToString(" · "),
                    downloaded = rememberAllDownloaded(remember(songs) { songs.map { it.id } }),
                )
            },
            onShuffle = { play(-1, true) },
            shuffleEnabled = songs.any { !it.locked },
            onPlay = { play(0, false) },
            shufflePrimary = true,
            offline = stock.source,
            trackCount = songs.size,
            topActions = { StarButton(Star.OfStock(stock, null)) },
            share = if (stock == Stock.LOVED) ShareCard(stock.title, null, songsText(songs.size), emptyList(), stock.title, loved = true, top = rememberTopSongs(songs))
                else ShareCard(stock.title, null, songsText(songs.size), cardCovers(songs.mapNotNull { it.coverArt }, null), stock.title, top = rememberTopSongs(songs)),
        ) {
            if (songs.isEmpty() && stock != Stock.LOVED) item(key = "empty") {
                Text(stringResource(R.string.stock_empty), Modifier.fillMaxWidth().padding(24.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            itemsIndexed(songs, key = { _, s -> s.id }) { i, song ->
                TrackRow(song, onClick = { play(i) }, playing = ui.current?.songId == song.id)
            }
        }
    }
}

/** A built-in playlist's art: its sign on the theme's colours. */
@Composable
fun StockArt(stock: Stock, modifier: Modifier) {
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(4)).background(
            Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiaryContainer))
        ),
        contentAlignment = Alignment.Center,
    ) {
        val sign = when (stock) {
            Stock.LOVED -> Icons.Filled.Favorite
            Stock.ANTHEMS -> Icons.Filled.EmojiEvents
            Stock.HOT -> Icons.Filled.LocalFireDepartment
            Stock.REDISCOVER -> Icons.Filled.Explore
        }
        Icon(sign, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.fillMaxSize(0.4f))
    }
}

@Composable
fun LovedArt(modifier: Modifier) = StockArt(Stock.LOVED, modifier)
