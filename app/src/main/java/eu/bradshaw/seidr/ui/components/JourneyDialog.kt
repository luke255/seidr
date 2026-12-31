package eu.bradshaw.seidr.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.ui.LocalActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Picks the song a journey ends with (`AppActions.journeyFrom`). */
@Composable
fun JourneyDialog() {
    val actions = LocalActions.current
    val from = actions.journeyFrom ?: return
    val dismiss = { actions.journeyFrom = null }
    var query by remember(from) { mutableStateOf("") }
    // Null until something's been looked for.
    var found by remember(from) { mutableStateOf<List<Song>?>(null) }
    var failed by remember(from) { mutableStateOf(false) }
    LaunchedEffect(from, query) {
        failed = false
        if (query.isBlank()) { found = null; return@LaunchedEffect }
        delay(250) // not one request per keystroke
        try {
            found = actions.graph.library.search(query.trim()).song.filter { it.id != from.id && !it.locked }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            found = null
            failed = true
        }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.menu_journey_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.menu_journey_about, from.title))
                SearchField(query, { query = it }, stringResource(R.string.menu_journey_hint), Modifier.fillMaxWidth())
                // Always as tall, so the box doesn't jump about as they're found.
                LazyColumn(Modifier.fillMaxWidth().height(260.dp)) {
                    val none = found?.isEmpty() == true
                    if (failed || none) item {
                        Text(stringResource(if (failed) R.string.search_failed else R.string.search_no_results, query.trim()),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(found.orEmpty(), key = { it.id }) { s ->
                        ListRow(s.title, s.artistLine, onClick = { dismiss(); actions.journey(from, s) }, art = { m -> Cover(s.coverArt, m, size = 120) }, artSize = 44.dp)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
