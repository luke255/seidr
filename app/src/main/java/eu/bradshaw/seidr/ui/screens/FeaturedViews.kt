package eu.bradshaw.seidr.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.Account
import eu.bradshaw.seidr.data.Announcement
import eu.bradshaw.seidr.data.Announcements
import eu.bradshaw.seidr.data.Featured
import eu.bradshaw.seidr.data.FeaturedRules
import eu.bradshaw.seidr.data.FeaturedStore
import eu.bradshaw.seidr.data.Reader
import eu.bradshaw.seidr.data.Season
import eu.bradshaw.seidr.sync.EditResult
import eu.bradshaw.seidr.ui.AppActions
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.LocalIsTv
import eu.bradshaw.seidr.ui.Route
import eu.bradshaw.seidr.ui.components.CoverCard
import eu.bradshaw.seidr.ui.ignoreHeldSelect
import eu.bradshaw.seidr.ui.wrapped.PlaylistCover
import eu.bradshaw.seidr.ui.wrapped.WrappedBanner
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What everyone says of their playlists: seasons, and which are featured ([FeaturedRules.everyones]). */
@Composable
fun rememberSaid(): Map<String, Map<String, JsonElement>> {
    val graph = LocalActions.current.graph
    val all by graph.library.allPlaylists.collectAsStateWithLifecycle()
    val mine by graph.featured.said.collectAsStateWithLifecycle()
    val server by graph.settings.server.collectAsStateWithLifecycle()
    return remember(all, mine, server?.username) { FeaturedRules.everyones(all.orEmpty(), server?.username, mine) }
}

/** What Home features now. */
@Composable
fun rememberFeatured(): List<Featured> {
    val graph = LocalActions.current.graph
    val playlists by graph.library.playlists.collectAsStateWithLifecycle()
    val mine by graph.featured.said.collectAsStateWithLifecycle()
    val wrapped by graph.library.wrapped.collectAsStateWithLifecycle()
    val played by graph.wrappedSeen.years.collectAsStateWithLifecycle()
    val hidden = remember(mine) { FeaturedStore.hidden(mine) }
    return FeaturedRules.items(playlists.orEmpty(), rememberSaid(), hidden, if (graph.readOnly) emptyList() else wrapped, played, rememberNews(hidden),
        LocalDate.now(), System.currentTimeMillis())
}

/** Whether whoever's using the app runs the server. Only asked with [ask]; false until it has said. */
@Composable
fun rememberAdmin(ask: Boolean): Boolean {
    val graph = LocalActions.current.graph
    val server by graph.settings.server.collectAsStateWithLifecycle()
    val online by graph.status.online.collectAsStateWithLifecycle()
    val admin by produceState(false, server, ask, online) { if (ask) value = server?.let { Account.isAdmin(graph, it) } ?: value }
    return admin
}

/** The announcements they haven't read. */
@Composable
private fun rememberNews(hidden: Set<String>): List<Announcement> {
    val graph = LocalActions.current.graph
    val server by graph.settings.server.collectAsStateWithLifecycle()
    val tv = LocalIsTv.current
    val today = LocalDate.now()
    val since = remember { Announcements.since(graph.app) }
    fun toRead(admin: Boolean) = Announcements.forReader(Reader(admin, server?.isKid == true, graph.readOnly || server == null, tv, since), today)
        .filter { FeaturedRules.news(it.id) !in hidden }
    val anyway = toRead(admin = false)
    val asAdmin = toRead(admin = true)
    // The server's only asked when it makes a difference.
    return if (rememberAdmin(ask = asAdmin.size > anyway.size)) asAdmin else anyway
}

/** Takes [hides] out of Featured, with a way back. */
private fun AppActions.hide(hides: List<String>) {
    graph.featured.hide(hides)
    report(EditResult.Applied, graph.app.getString(R.string.featured_hidden)) { graph.featured.hide(hides, on = false) }
}

/** In a playlist's menu, while it's featured. */
@Composable
fun HideFromFeatured(hides: List<String>, modifier: Modifier = Modifier, close: () -> Unit) {
    val actions = LocalActions.current
    DropdownMenuItem({ Text(stringResource(R.string.featured_hide)) }, leadingIcon = { Icon(Icons.Filled.VisibilityOff, null) }, modifier = modifier,
        onClick = { close(); actions.hide(hides) })
}

/** One thing in Home's Featured section. Holding it offers to hide it. [line]: what's under a playlist's name. */
@Composable
fun FeaturedCard(item: Featured, modifier: Modifier, line: @Composable (eu.bradshaw.seidr.data.api.Playlist) -> String, onNews: (List<Announcement>) -> Unit) {
    val actions = LocalActions.current
    var menu by remember { mutableStateOf(false) }
    // The guest account keeps nothing.
    val hold: (() -> Unit)? = if (actions.graph.readOnly) null else { { menu = true } }
    Box {
        when (item) {
            is Featured.Year -> {
                val open = { actions.open(Route.Playlist(item.wrapped.id)) }
                if (item.banner) WrappedBanner(item.wrapped, modifier, hold, open)
                else CoverCard(item.wrapped.name, songsText(item.wrapped.playlist.songCount), null, open, modifier,
                    art = { m -> PlaylistCover(item.wrapped.id, null, m) }, onHold = hold)
            }
            is Featured.News -> CoverCard(stringResource(R.string.news_title), item.news.singleOrNull()?.let { stringResource(it.title) } ?: item.news.size.toString(), null,
                { onNews(item.news) }, modifier, art = { m -> SignArt(Icons.Filled.Campaign, m) }, onHold = hold)
            is Featured.OfPlaylist -> item.playlist.let { p ->
                CoverCard(p.name, line(p), p.coverArt, { actions.open(Route.Playlist(p.id)) }, modifier, art = { m -> PlaylistCover(p.id, p.coverArt, m) }, onHold = hold)
            }
        }
        DropdownMenu(menu, { menu = false }) { HideFromFeatured(item.hides, Modifier.ignoreHeldSelect()) { menu = false } }
    }
}

/** What Seiðr has to say. Closed, it's been read. */
@Composable
fun NewsDialog(news: List<Announcement>, onDismiss: () -> Unit) {
    val uris = LocalUriHandler.current
    val tv = LocalIsTv.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Campaign, null) },
        title = { Text(stringResource(R.string.news_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                news.forEachIndexed { i, a ->
                    if (i > 0) HorizontalDivider()
                    Column {
                        Text(stringResource(a.title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                        Text(stringResource(a.text), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
                        // A TV has nothing to open it with; the text says where it is.
                        if (a.link != null && !tv) TextButton(onClick = { runCatching { uris.openUri(a.link) } }) { Text(stringResource(R.string.news_open)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
    )
}

/** "25 November", as they'd say it. */
fun dayText(day: MonthDay): String {
    val locale = Locale.getDefault()
    return DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMM"), locale).format(day.atYear(LEAP))
}

fun seasonText(s: Season): String = if (s.from == s.to) dayText(s.from) else "${dayText(s.from)} – ${dayText(s.to)}"

/** Any year with a 29 February. */
private const val LEAP = 2024

/** Which part of the year a playlist is for. [onSave] is given null for none. */
@Composable
fun SeasonDialog(now: Season?, onDismiss: () -> Unit, onSave: (Season?) -> Unit) {
    val today = MonthDay.now()
    var from by remember { mutableStateOf(now?.from ?: today) }
    var to by remember { mutableStateOf(now?.to ?: today) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.season_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.season_about))
                DayButton(stringResource(R.string.season_from), from) { from = it }
                DayButton(stringResource(R.string.season_to), to) { to = it }
            }
        },
        confirmButton = { TextButton(onClick = { onDismiss(); onSave(Season(from, to)) }) { Text(stringResource(R.string.playlist_save)) } },
        dismissButton = {
            if (now != null) TextButton(onClick = { onDismiss(); onSave(null) }) { Text(stringResource(R.string.season_none)) }
            else TextButton(onClick = onDismiss) { Text(stringResource(R.string.playlist_cancel)) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayButton(label: String, day: MonthDay, onPick: (MonthDay) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text(dayText(day), Modifier.weight(1f)) }
    }
    if (open) {
        // The year it opens on doesn't matter: only the day and month are kept.
        val state = rememberDatePickerState(initialSelectedDateMillis = day.atYear(LocalDate.now().year).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { onPick(MonthDay.from(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC))) }
                    open = false
                }) { Text(stringResource(R.string.playlist_done)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.playlist_cancel)) } },
        ) { DatePicker(state) }
    }
}

/** Art for what's Seiðr's own: a [sign] on the theme's colours. */
@Composable
fun SignArt(sign: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier) {
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(4)).background(
            Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiaryContainer))
        ),
        contentAlignment = Alignment.Center,
    ) { Icon(sign, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.fillMaxSize(0.4f)) }
}
