package eu.bradshaw.seidr.ui.wrapped

import android.animation.ValueAnimator
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.Wrapped
import eu.bradshaw.seidr.data.WrappedPage
import eu.bradshaw.seidr.data.WrappedRules
import eu.bradshaw.seidr.data.WrappedStats
import eu.bradshaw.seidr.data.WrappedTop
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.LocalIsTv
import eu.bradshaw.seidr.ui.components.sharePicture
import eu.bradshaw.seidr.ui.components.Cover
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.isSelect
import kotlinx.coroutines.CancellationException
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * A story to play over everything: [playlist] is [wrapped]'s with its songs, [picture] its own
 * picture if it has one. [first]: it opened by itself, with its playlist's page.
 */
data class WrappedShow(val wrapped: Wrapped, val playlist: Playlist, val picture: String?, val first: Boolean)

/** How long each page stays, in seconds. The last one waits. */
private fun WrappedPage.seconds(): Float = when (this) {
    WrappedPage.INTRO -> 4f
    WrappedPage.MINUTES, WrappedPage.ALBUM -> 6f
    WrappedPage.GENRES, WrappedPage.ARTISTS, WrappedPage.MONTHS -> 7.5f
    WrappedPage.SONGS -> 9f
    WrappedPage.TOP_SONG -> 9f
    WrappedPage.SUMMARY -> Float.POSITIVE_INFINITY
}

/** The covers the pages show, by the stats' ids (looked up: the stats only name things). */
private class Arts(val artists: Map<WrappedTop, String>, val album: String?)

/**
 * The year as a story: a page at a time, by itself or by tapping (right on, left
 * back, hold to wait; a remote's arrows and select do the same). Its music
 * ([StoryMusic][eu.bradshaw.seidr.playback.StoryMusic]) is the playlist, from the
 * last of the top songs, skipping to number one at its page.
 *
 * Pages are laid out at one size and scaled to fit the window. [back] is how far a back swipe has gone.
 */
@Composable
fun WrappedStory(show: WrappedShow, active: Boolean, primary: FocusRequester, back: () -> Float, onClose: () -> Unit, modifier: Modifier = Modifier) {
    CompositionLocalProvider(LocalWrappedYear provides WrappedYear.of(show.wrapped.year)) { Story(show, active, primary, back, onClose, modifier) }
}

@Composable
private fun Story(show: WrappedShow, active: Boolean, primary: FocusRequester, back: () -> Float, onClose: () -> Unit, modifier: Modifier) {
    val actions = LocalActions.current
    val graph = actions.graph
    val context = LocalContext.current
    val tv = LocalIsTv.current
    val songs = show.playlist.entry
    val stats = remember(show) { WrappedRules.statsFor(show.wrapped, songs, graph.kids.current) }
    val pages = remember(stats) { WrappedRules.pages(stats) }
    var at by remember(show) { mutableIntStateOf(0) }
    val page = pages[at.coerceIn(pages.indices)]

    // Still pictures for anyone who's turned animations off, and no page turns under a screen reader.
    val still = remember { !ValueAnimator.areAnimatorsEnabled() }
    val reader = remember { context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true }
    /** Seconds into this page; everything on it is drawn from this, so holding it holds the page. */
    val clock = remember { mutableFloatStateOf(0f) }
    /** Seconds into the story, for the backdrop. */
    val running = remember { mutableFloatStateOf(0f) }
    var held by remember { mutableStateOf(false) }

    fun go(to: Int) {
        if (to !in pages.indices) return
        clock.floatValue = if (still) STILL else 0f
        at = to
    }
    fun next() = if (at == pages.lastIndex) onClose() else go(at + 1)

    val lifecycle = LocalLifecycleOwner.current
    val playing by rememberUpdatedState(active)
    LaunchedEffect(show) {
        clock.floatValue = if (still) STILL else 0f
        if (still) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var last = 0L
            while (true) withFrameNanos { now ->
                // A dropped frame or two is fine; coming back from elsewhere isn't a jump.
                val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.1f)
                last = now
                if (!playing) return@withFrameNanos
                running.floatValue += dt
                if (!held) clock.floatValue += dt
                if (!reader && clock.floatValue >= pages[at].seconds()) go(at + 1)
            }
        }
    }

    // --- Music ---
    val music = graph.storyMusic
    val sound by music.on.collectAsStateWithLifecycle()
    // Not ===: playing it again makes an equal show, and the shell keeps the first.
    val open = actions.wrapped == show
    DisposableEffect(show, open) {
        if (open) {
            go(0)
            // From the last of the top songs, until the first one's page.
            if (!graph.readOnly) music.open(songs, stats.topSongs.lastOrNull()?.id)
        }
        onDispose { if (open) music.close() }
    }
    LaunchedEffect(page) { if (page == WrappedPage.TOP_SONG) music.skipTo(stats.topSongs.first().id) }
    LifecycleStartEffect(music) {
        music.hold(false)
        onStopOrDispose { music.hold(true) }
    }

    val arts = rememberArts(stats, show.playlist)
    val card = rememberGraphicsLayer()
    var sharing by remember { mutableStateOf(false) }
    val shareFailed = stringResource(R.string.common_share_failed)
    val share = {
        if (!sharing) {
            sharing = true
            actions.launch {
                try {
                    sharePicture(context, card, "Wrapped-${show.wrapped.year}")
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    actions.toast(shareFailed)
                } finally {
                    sharing = false
                }
            }
        }
        Unit
    }

    val soundFocus = remember { FocusRequester() }
    val doneFocus = remember { FocusRequester() }
    val nextLabel = stringResource(R.string.player_next)
    val previousLabel = stringResource(R.string.player_previous)
    Box(
        modifier.fillMaxSize().keepScreenOn().graphicsLayer { alpha = 1f - back() }.background(LocalWrappedYear.current.ground)
            // Nothing underneath gets a touch the story doesn't want.
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        AnimatedContent(page, Modifier.fillMaxSize(), { fadeIn(tween(350)) togetherWith fadeOut(tween(350)) }, label = "backdrop") { p ->
            WrappedBackdrop(WrappedScene.of(p), Modifier.fillMaxSize(), confetti = if (p == WrappedPage.SUMMARY) 50 else 24,
                unrolled = { if (p == page) clock.floatValue / 1.1f else 1f }, seconds = { running.floatValue })
        }
        // Under the pages, which take no touches themselves.
        Box(
            Modifier.fillMaxSize()
                .pointerInput(show) {
                    detectTapGestures(
                        onPress = { held = true; tryAwaitRelease(); held = false },
                        // A hold only pauses.
                        onLongPress = {},
                        // The last page stays until it's closed: a tap too many shouldn't lose it.
                        onTap = { go(if (it.x < size.width / 3f) at - 1 else at + 1) },
                    )
                }
                .focusRequester(primary)
                // The buttons are inside this one's bounds, so the arrows need telling where they are.
                .focusProperties {
                    up = soundFocus
                    down = if (page == WrappedPage.SUMMARY) doneFocus else FocusRequester.Cancel
                }
                .onKeyEvent { e ->
                    val forward = e.key == Key.DirectionRight || e.isSelect
                    if (!forward && e.key != Key.DirectionLeft) return@onKeyEvent false
                    if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) {
                        // Only select leaves from the last page: an arrow too many shouldn't.
                        if (e.isSelect) next() else go(if (forward) at + 1 else at - 1)
                    }
                    true
                }
                .semantics {
                    contentDescription = show.wrapped.name
                    onClick(nextLabel) { next(); true }
                    customActions = listOf(CustomAccessibilityAction(previousLabel) { go(at - 1); true })
                }
                .focusable(),
        )
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Segments(pages.size, at) { (clock.floatValue / page.seconds()).coerceIn(0f, 1f) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(show.wrapped.name, Modifier.padding(start = 12.dp).weight(1f), color = WrappedColours.Cream, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = music::toggle, Modifier.focusRequester(soundFocus).focusProperties { down = primary }) {
                    Icon(if (sound) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                        stringResource(if (sound) R.string.player_pause else R.string.player_play), tint = WrappedColours.Cream)
                }
                IconButton(onClick = onClose, Modifier.focusProperties { down = primary }) { Icon(Icons.Filled.Close, stringResource(R.string.common_close), tint = WrappedColours.Cream) }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val density = LocalDensity.current
                val wide = maxWidth > maxHeight * 1.2f
                val fit = (if (wide) minOf(maxWidth.value / WIDE_WIDTH, maxHeight.value / WIDE_HEIGHT)
                    else minOf(maxWidth.value / PAGE_WIDTH, maxHeight.value / PAGE_HEIGHT)).coerceAtLeast(0.4f)
                AnimatedContent(page, Modifier.fillMaxSize(), { fadeIn(tween(250, 100)) togetherWith fadeOut(tween(150)) }, label = "page") { p ->
                    // A page on its way out stays finished while the clock starts over.
                    val t: () -> Float = { if (p == page) clock.floatValue else STILL }
                    if (p == WrappedPage.SUMMARY) Summary(show.wrapped.year, stats, arts, wide, card, if (tv) null else share, onClose, sharing,
                        Modifier.focusProperties { up = primary }, doneFocus)
                    else CompositionLocalProvider(LocalDensity provides Density(density.density * fit, density.fontScale.coerceAtMost(1.15f))) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(Modifier.widthIn(max = if (wide && p in SPLIT) WIDE_WIDTH.dp else (PAGE_WIDTH + 60).dp).fillMaxWidth().padding(horizontal = 28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                when (p) {
                                    WrappedPage.INTRO -> Intro(show.wrapped.year, stats, t)
                                    WrappedPage.MINUTES -> Minutes(stats, t)
                                    WrappedPage.MONTHS -> Months(stats, wide, t)
                                    WrappedPage.GENRES -> Genres(stats, t)
                                    WrappedPage.ARTISTS -> Artists(stats, arts, wide, t)
                                    WrappedPage.ALBUM -> TopOne(stringResource(R.string.wrapped_your_album), stats.topAlbums.first(), arts.album, wide, t)
                                    WrappedPage.SONGS -> Countdown(stats, show.playlist, t)
                                    WrappedPage.TOP_SONG -> stats.topSongs.first().let { s ->
                                        TopOne(stringResource(R.string.wrapped_your_song), s, show.playlist.entry.find { it.id == s.id }?.coverArt, wide, t)
                                    }
                                    WrappedPage.SUMMARY -> {}
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The size pages are laid out at, in dp, before they're scaled to the window. */
private const val PAGE_WIDTH = 360f
private const val PAGE_HEIGHT = 600f
/** The same in a window wider than it's tall, where the taller pages ([SPLIT]) go side by side. */
private const val WIDE_WIDTH = 640f
private const val WIDE_HEIGHT = 400f
private val SPLIT = setOf(WrappedPage.MONTHS, WrappedPage.ARTISTS, WrappedPage.ALBUM, WrappedPage.TOP_SONG)

/** One half above the other, [gap] dp apart, or beside it when [wide]. */
@Composable
private fun Halves(wide: Boolean, gap: Int, first: @Composable ColumnScope.() -> Unit, second: @Composable ColumnScope.() -> Unit) {
    if (wide) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(36.dp)) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, content = first)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, content = second)
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally, content = first)
        Spacer(Modifier.height(gap.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, content = second)
    }
}

/** A page clock long past everything's entrance. */
private const val STILL = 60f

@Composable
private fun rememberArts(stats: WrappedStats, playlist: Playlist): Arts {
    val library = LocalActions.current.graph.library
    var arts by remember(stats) {
        val album = stats.topAlbums.firstOrNull()
        mutableStateOf(Arts(emptyMap(), playlist.entry.firstOrNull { album?.id != null && it.albumId == album.id }?.coverArt))
    }
    LaunchedEffect(stats) {
        val all = runCatching { library.artists() }.getOrDefault(emptyList())
        val byId = all.associateBy { it.id }
        val found = stats.topArtists.mapNotNull { t ->
            val a = t.id?.let(byId::get) ?: all.find { it.name.equals(t.name, ignoreCase = true) }
            // No picture (a kid never gets one): one of their songs' covers, from the playlist.
            val art = a?.coverArt ?: playlist.entry.firstOrNull { (t.id != null && it.artistId == t.id) || it.artistLine.equals(t.name, ignoreCase = true) }?.coverArt
            art?.let { t to it }
        }.toMap()
        val album = arts.album ?: stats.topAlbums.firstOrNull()?.id?.let { runCatching { library.album(it).coverArt }.getOrNull() }
        arts = Arts(found, album)
    }
    return arts
}

/** One bar per page across the top: past ones full, this one filling. */
@Composable
private fun Segments(count: Int, at: Int, progress: () -> Float) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).height(3.dp).drawBehind {
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (count - 1)) / count
        val round = CornerRadius(size.height / 2)
        for (i in 0 until count) {
            val x = i * (w + gap)
            drawRoundRect(WrappedColours.Cream.copy(alpha = 0.3f), Offset(x, 0f), Size(w, size.height), round)
            val full = if (i < at) 1f else if (i == at) progress() else 0f
            if (full > 0f) drawRoundRect(WrappedColours.Cream, Offset(x, 0f), Size(w * full, size.height), round)
        }
    })
}

/** Comes in [after] seconds into the page: up a little, and out of nothing. */
private fun Modifier.reveal(t: () -> Float, after: Float): Modifier = graphicsLayer {
    val p = easeOut((t() - after) / 0.6f)
    alpha = p
    translationY = (1f - p) * 28.dp.toPx()
}

/** As [reveal], but popping up from small. */
private fun Modifier.pop(t: () -> Float, after: Float): Modifier = graphicsLayer {
    val p = easeOut((t() - after) / 0.7f)
    alpha = p
    scaleX = 0.6f + 0.4f * p
    scaleY = scaleX
    rotationZ = (1f - p) * -12f
}

internal fun number(n: Long): String = NumberFormat.getIntegerInstance(Locale.getDefault()).format(n)

/** For plurals: a language's rules care about the last digits, so far-too-big counts keep them. */
private fun quantity(n: Long): Int = if (n > Int.MAX_VALUE) (n % 1_000_000 + 1_000_000).toInt() else n.toInt()

@Composable
private fun playsText(n: Long) = pluralStringResource(R.plurals.wrapped_plays, quantity(n), number(n))

/** One line, as big as [max] sp or whatever fits. [sizedFor] sizes it for other text, so a running count doesn't jump about. */
@Composable
internal fun FitText(text: String, max: Float, colour: Color, modifier: Modifier = Modifier, sizedFor: String = text, align: TextAlign = TextAlign.Start) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val style = TextStyle(fontSize = max.sp, fontWeight = FontWeight.Black, textAlign = align, fontFeatureSettings = "tnum")
        val width = remember(sizedFor, max, LocalDensity.current) { measurer.measure(sizedFor, style, softWrap = false, maxLines = 1).size.width }
        val size = max * minOf(1f, constraints.maxWidth / (width + 1f))
        // Long names stop shrinking somewhere readable and are cut short instead.
        val shown = size.coerceAtLeast(minOf(max, max * 0.45f))
        Text(text, Modifier.fillMaxWidth(), color = colour, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            style = style.copy(fontSize = shown.sp, lineHeight = (shown * 1.15f).sp))
    }
}

@Composable
private fun Title(text: String, t: () -> Float, modifier: Modifier = Modifier) {
    Text(text, modifier.reveal(t, 0.1f), color = WrappedColours.Cream, fontSize = 24.sp, lineHeight = 29.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
}

@Composable
private fun Line(text: String, modifier: Modifier = Modifier, strong: Boolean = false) {
    Text(text, modifier, color = if (strong) WrappedColours.Cream else WrappedColours.Cream.copy(alpha = 0.8f), fontSize = 17.sp, lineHeight = 22.sp,
        fontWeight = if (strong) FontWeight.Bold else FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Intro(year: Int, stats: WrappedStats, t: () -> Float) {
    FitText("Wrapped!", 72f, LocalWrappedYear.current.lettering[0], Modifier.pop(t, 0.2f), align = TextAlign.Center)
    FitText("$year", 92f, LocalWrappedYear.current.lettering[1], Modifier.pop(t, 0.6f), align = TextAlign.Center)
    Spacer(Modifier.height(12.dp))
    Line(stringResource(R.string.wrapped_year_in_music), Modifier.reveal(t, 1.1f), strong = true)
    dateRange(LocalContext.current, stats.from, stats.to)?.let { Line(it, Modifier.padding(top = 6.dp).reveal(t, 1.4f)) }
    Spacer(Modifier.height(90.dp))
}

@Composable
private fun Minutes(stats: WrappedStats, t: () -> Float) {
    val minutes = stats.minutes ?: return
    val counted by remember(minutes) { derivedStateOf { (minutes * easeOut((t() - 0.5f) / 1.8f).toDouble()).roundToLong() } }
    Title(stringResource(R.string.wrapped_minutes_of_music), t)
    FitText(number(counted), 104f, LocalWrappedYear.current.loud, Modifier.padding(vertical = 4.dp).reveal(t, 0.4f), sizedFor = number(minutes), align = TextAlign.Center)
    val hours = (minutes - 1) / 60
    if (hours >= 2) Line(pluralStringResource(R.plurals.wrapped_hours, quantity(hours), number(hours)), Modifier.padding(top = 10.dp).reveal(t, 2.4f))
    Spacer(Modifier.height(110.dp))
}

@Composable
private fun Months(stats: WrappedStats, wide: Boolean, t: () -> Float) {
    val best = stats.months.maxByOrNull { it.second }
    val day = stats.topDay
    when {
        best != null && day != null -> Halves(wide, 28, { BestMonth(stats, best, t) }) { BestDay(day, 1.8f, t) }
        best != null -> Column { BestMonth(stats, best, t) }
        day != null -> BestDay(day, 0.2f, t)
    }
}

@Composable
private fun ColumnScope.BestMonth(stats: WrappedStats, best: Pair<YearMonth, Long>, t: () -> Float) {
    val locale = LocalConfiguration.current.locales[0]
    val look = LocalWrappedYear.current
    Title(stringResource(R.string.wrapped_biggest_month), t, Modifier.align(Alignment.CenterHorizontally))
    FitText(best.first.month.getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, locale), 56f, LocalWrappedYear.current.loud,
        Modifier.reveal(t, 0.3f), align = TextAlign.Center)
    Line(pluralStringResource(R.plurals.wrapped_minutes, quantity(best.second), number(best.second)), Modifier.align(Alignment.CenterHorizontally).reveal(t, 0.5f))
    Spacer(Modifier.height(24.dp))
    Row(Modifier.fillMaxWidth().height(170.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
        stats.months.forEachIndexed { i, (month, minutes) ->
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                val top = month == best.first
                val share = minutes / best.second.toFloat()
                Box(Modifier.weight(1f).fillMaxWidth().drawBehind {
                    val w = minOf(size.width, 18.dp.toPx())
                    val h = (size.height * share * easeOut((t() - 0.6f - i * 0.07f) / 0.8f)).coerceAtLeast(w / 2)
                    drawRoundRect(if (top) look.loud else look.pink.colour,
                        Offset((size.width - w) / 2, size.height - h), Size(w, h), CornerRadius(w / 2))
                })
                Text(month.month.getDisplayName(java.time.format.TextStyle.NARROW_STANDALONE, locale), Modifier.padding(top = 6.dp),
                    color = WrappedColours.Cream.copy(alpha = if (top) 1f else 0.75f), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun BestDay(day: Pair<LocalDate, Long>, after: Float, t: () -> Float) {
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(day, locale) { day.first.format(DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMM"), locale)) }
    Column(Modifier.reveal(t, after), horizontalAlignment = Alignment.CenterHorizontally) {
        Line(stringResource(R.string.wrapped_biggest_day))
        FitText(date, 34f, WrappedColours.Cream, align = TextAlign.Center)
        Line(pluralStringResource(R.plurals.wrapped_minutes, quantity(day.second), number(day.second)))
    }
}

@Composable
private fun Genres(stats: WrappedStats, t: () -> Float) {
    Title(stringResource(R.string.wrapped_your_genres), t)
    stats.genres?.let { Line(pluralStringResource(R.plurals.wrapped_genres, quantity(it), number(it)), Modifier.padding(top = 4.dp).reveal(t, 0.3f)) }
    Spacer(Modifier.height(24.dp))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        stats.topGenres.forEachIndexed { i, g ->
            val after = 0.6f + i * 0.35f
            Row(verticalAlignment = Alignment.CenterVertically) {
                Rank(i + 1, Modifier.reveal(t, after))
                // The ribbon unrolls from its rank.
                Box(
                    Modifier.graphicsLayer {
                        scaleX = easeOut((t() - after) / 0.5f)
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }.background(LocalWrappedYear.current.bright[i % 4], RibbonShape).padding(start = 12.dp, end = 26.dp, top = 5.dp, bottom = 5.dp),
                ) {
                    val size = 30 - i * 2
                    Text(g.name, color = LocalWrappedYear.current.ink, fontSize = size.sp, lineHeight = (size + 6).sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun Rank(n: Int, modifier: Modifier = Modifier) {
    Text(number(n.toLong()), modifier.width(30.dp), color = WrappedColours.Cream, fontSize = 20.sp, fontWeight = FontWeight.Black)
}

@Composable
private fun Artists(stats: WrappedStats, arts: Arts, wide: Boolean, t: () -> Float) {
    val first = stats.topArtists.first()
    val rest = stats.topArtists.drop(1)
    val one: @Composable ColumnScope.() -> Unit = {
        Title(stringResource(R.string.wrapped_your_artists), t)
        Spacer(Modifier.height(14.dp))
        Cover(arts.artists[first], Modifier.pop(t, 0.3f).size(170.dp).shadow(16.dp, CircleShape), size = 600, shape = CircleShape, artist = true)
        Spacer(Modifier.height(10.dp))
        FitText(first.name, 36f, LocalWrappedYear.current.loud, Modifier.reveal(t, 0.6f), align = TextAlign.Center)
        first.plays?.let { Line(playsText(it), Modifier.reveal(t, 0.8f)) }
    }
    if (rest.isEmpty()) Column(horizontalAlignment = Alignment.CenterHorizontally, content = one)
    else Halves(wide, 14, one) {
        rest.forEachIndexed { i, a ->
            TopRow(i + 2, a.name, a.plays?.let { playsText(it) }, Modifier.padding(vertical = 4.dp).reveal(t, 1.3f + i * 0.3f)) { m ->
                Cover(arts.artists[a], m, shape = CircleShape, artist = true)
            }
        }
    }
}

@Composable
private fun TopRow(rank: Int, name: String, sub: String?, modifier: Modifier, art: @Composable (Modifier) -> Unit) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Rank(rank)
        art(Modifier.size(46.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = WrappedColours.Cream, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, color = WrappedColours.Cream.copy(alpha = 0.75f), fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The top album or song, with its cover big. */
@Composable
private fun TopOne(title: String, top: WrappedTop, art: String?, wide: Boolean, t: () -> Float) {
    val shape = RoundedCornerShape(12.dp)
    val cover: @Composable () -> Unit = { Cover(art, Modifier.pop(t, 0.3f).size(240.dp).shadow(20.dp, shape), size = 600, shape = shape) }
    Halves(wide, 22, {
        if (!wide) { Title(title, t); Spacer(Modifier.height(22.dp)) }
        cover()
    }) {
        if (wide) { Title(title, t); Spacer(Modifier.height(10.dp)) }
        FitText(top.name, 38f, LocalWrappedYear.current.loud, Modifier.reveal(t, 0.7f), align = TextAlign.Center)
        top.artist?.let { Line(it, Modifier.reveal(t, 0.9f), strong = true) }
        top.plays?.let { Line(playsText(it), Modifier.padding(top = 4.dp).reveal(t, 1.1f)) }
    }
}

/** Five, four, three, two… each a beat apart, filling in towards number one, which has the next page. */
@Composable
private fun Countdown(stats: WrappedStats, playlist: Playlist, t: () -> Float) {
    val rest = stats.topSongs.drop(1)
    Title(stringResource(R.string.wrapped_your_songs), t)
    Spacer(Modifier.height(24.dp))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val end = 0.5f + rest.size * 1.2f
        Row(Modifier.reveal(t, end), verticalAlignment = Alignment.CenterVertically) {
            Rank(1)
            Box(Modifier.size(46.dp).graphicsLayer {
                val s = 1f + 0.08f * abs(kotlin.math.sin(t() * 3f))
                scaleX = s; scaleY = s
            }.background(LocalWrappedYear.current.loud, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                Text("?", color = LocalWrappedYear.current.ink, fontSize = 26.sp, fontWeight = FontWeight.Black)
            }
        }
        rest.forEachIndexed { i, s ->
            val sub = listOfNotNull(s.artist, s.plays?.let { playsText(it) }).joinToString(" · ").ifEmpty { null }
            TopRow(i + 2, s.name, sub, Modifier.reveal(t, 0.5f + (rest.size - 1 - i) * 1.2f)) { m ->
                Cover(playlist.entry.find { it.id == s.id }?.coverArt, m, shape = RoundedCornerShape(6.dp))
            }
        }
    }
}

/** The card, and what to do with it. [onShare] is null on TV. */
@Composable
private fun Summary(
    year: Int, stats: WrappedStats, arts: Arts, wide: Boolean, card: androidx.compose.ui.graphics.layer.GraphicsLayer,
    onShare: (() -> Unit)?, onClose: () -> Unit, sharing: Boolean, button: Modifier, doneFocus: FocusRequester,
) {
    val art = stats.topArtists.firstOrNull()?.let(arts.artists::get)
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val ratio = cardRatio(wide)
            val byHeight = maxWidth / maxHeight > ratio
            WrappedSummaryCard(year, stats, art, wide, card,
                (if (byHeight) Modifier.fillMaxHeight() else Modifier.fillMaxWidth()).aspectRatio(ratio, matchHeightConstraintsFirst = byHeight))
        }
        Row(Modifier.padding(top = 14.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onShare != null) Button(onShare, button.focusRing(CircleShape, WrappedColours.Cream), enabled = !sharing,
                colors = ButtonDefaults.buttonColors(LocalWrappedYear.current.loud, LocalWrappedYear.current.ink),
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                Icon(Icons.Outlined.Share, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.common_share), fontWeight = FontWeight.Bold)
            }
            Button(onClose, button.focusRequester(doneFocus).focusRing(CircleShape, WrappedColours.Cream),
                colors = ButtonDefaults.buttonColors(WrappedColours.Cream.copy(alpha = 0.2f), WrappedColours.Cream)) {
                Text(stringResource(R.string.common_done), fontWeight = FontWeight.Bold)
            }
        }
    }
}
