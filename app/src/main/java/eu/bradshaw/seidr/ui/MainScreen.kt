package eu.bradshaw.seidr.ui

import androidx.compose.ui.res.stringResource
import eu.bradshaw.seidr.R
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.coroutineScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.LaunchedEffect
import eu.bradshaw.seidr.ui.components.FullArt
import eu.bradshaw.seidr.ui.components.FullArtView
import androidx.compose.runtime.key
import androidx.compose.ui.draw.drawBehind
import eu.bradshaw.seidr.ui.player.lerpScheme
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.FlowCollector
import androidx.activity.BackEventCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import eu.bradshaw.seidr.ui.components.LocalBottomChrome
import eu.bradshaw.seidr.ui.components.LocalWideShell
import eu.bradshaw.seidr.ui.components.SettingsButton
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.ui.wrapped.LocalCovered
import eu.bradshaw.seidr.ui.components.AddToPlaylistDialog
import eu.bradshaw.seidr.ui.player.NowPlayingScreen
import eu.bradshaw.seidr.ui.player.QueueScreen
import eu.bradshaw.seidr.ui.screens.AlbumScreen
import eu.bradshaw.seidr.ui.screens.ArtistScreen
import eu.bradshaw.seidr.ui.screens.DownloadsScreen
import eu.bradshaw.seidr.ui.screens.HomeScreen
import eu.bradshaw.seidr.ui.screens.LibraryScreen
import eu.bradshaw.seidr.ui.screens.PlaylistScreen
import eu.bradshaw.seidr.ui.screens.SearchScreen
import eu.bradshaw.seidr.ui.screens.SettingsScreen

private data class TabSpec(val tab: Tab, @androidx.annotation.StringRes val label: Int, val selected: ImageVector, val unselected: ImageVector)

private val tabs = listOf(
    TabSpec(Tab.HOME, R.string.nav_home, Icons.Filled.Home, Icons.Outlined.Home),
    TabSpec(Tab.SEARCH, R.string.nav_search, Icons.Filled.Search, Icons.Outlined.Search),
    TabSpec(Tab.LIBRARY, R.string.nav_library, Icons.Filled.LibraryMusic, Icons.Outlined.LibraryMusic),
)

@Composable
private fun RouteContent(route: Route) {
    when (route) {
        Route.Home -> HomeScreen()
        Route.Search -> SearchScreen()
        Route.Library -> LibraryScreen()
        is Route.Playlist -> PlaylistScreen(route.id)
        is Route.Stock -> eu.bradshaw.seidr.ui.screens.StockScreen(route.stock)
        Route.WrappedFolder -> eu.bradshaw.seidr.ui.screens.WrappedFolderScreen()
        is Route.Album -> AlbumScreen(route.id)
        is Route.Artist -> ArtistScreen(route.id)
        Route.Downloads -> DownloadsScreen()
        Route.Visualiser -> eu.bradshaw.seidr.ui.screens.VisualiserSettingsScreen()
        Route.Settings -> SettingsScreen()
        Route.SignInDevice -> eu.bradshaw.seidr.ui.pair.SignInDeviceScreen()
        Route.Licences -> eu.bradshaw.seidr.ui.screens.LicencesScreen()
        Route.WhatsNew -> eu.bradshaw.seidr.ui.screens.WhatsNewScreen()
        Route.Log -> eu.bradshaw.seidr.ui.screens.LogScreen()
        is Route.PlaylistHistory -> eu.bradshaw.seidr.ui.screens.PlaylistHistoryScreen(route.id)
        Route.DeletedPlaylists -> eu.bradshaw.seidr.ui.screens.DeletedPlaylistsScreen()
        is Route.SmartRules -> eu.bradshaw.seidr.ui.screens.SmartRulesScreen(route.id, route.name)
        is Route.LicenceText -> eu.bradshaw.seidr.ui.screens.LicenceTextScreen(route.title, route.file)
    }
}

/**
 * Per back-stack entry: its whole area (which remembers the last focused
 * child) and its main action ([LocalPrimaryFocus]), so a remote can be sent
 * into a screen.
 */
private class EntryFocus {
    class Targets(val area: FocusRequester, val primary: FocusRequester, val memory: FocusMemory)
    private val map = mutableMapOf<String, Targets>()
    /** The screen focus is in, or was before an overlay took it; null: the tabs. */
    var inside: Entry? = null
    operator fun get(entry: Entry): Targets = map.getOrPut(entry.id) { Targets(FocusRequester(), FocusRequester(), FocusMemory()) }
}

/** Each back-stack entry's [WashState]. */
private val LocalWashes = androidx.compose.runtime.staticCompositionLocalOf<EntryWashes?> { null }

private class EntryWashes {
    private val map = mutableMapOf<String, WashState>()
    operator fun get(entry: Entry): WashState = map.getOrPut(entry.id) { WashState() }
}

private data class Shown(val tab: Tab, val size: Int)

/** Focus somewhere at once (the back button), then the main action once it has loaded, unless something has [covered] the screen by then. */
private suspend fun EntryFocus.Targets.focusOpened(covered: () -> Boolean = { false }) {
    area.focusWhenReady()
    repeat(40) {
        if (covered()) return
        if (runCatching { primary.requestFocus() }.getOrDefault(false)) return
        kotlinx.coroutines.delay(50)
    }
}

/**
 * Back where focus was. A screen coming back with its tab is composed afresh
 * and its lists lay out a moment later, so then [retry] for a little while.
 */
private suspend fun EntryFocus.Targets.restoreFocus(retry: Boolean): Boolean {
    repeat(if (retry) 10 else 1) { i ->
        if (memory.restore()) return true
        if (i < 9) kotlinx.coroutines.delay(30)
    }
    return false
}

/** Renders one back-stack entry with its own ViewModels and saved UI state. */
@Composable
private fun EntryHost(entry: Entry, saveable: SaveableStateHolder, focus: EntryFocus) {
    val targets = focus[entry]
    saveable.SaveableStateProvider(entry.id) {
        CompositionLocalProvider(
            LocalViewModelStoreOwner provides entry, LocalPrimaryFocus provides targets.primary, LocalFocusMemory provides targets.memory,
            LocalWash provides LocalWashes.current?.get(entry),
        ) {
            Box(Modifier.fillMaxSize().onFocusChanged { if (it.hasFocus) focus.inside = entry }.stopsHeldArrow().focusArea(targets.area)) { RouteContent(entry.route) }
        }
    }
}

/**
 * The app shell. Cover screen (narrow): bottom nav. Inner screen (wide):
 * navigation rail, the tab's root list beside the open detail. Both carry a
 * Now Playing item after the tabs; Now Playing and the queue are full-screen
 * overlays on both.
 */
@Composable
fun MainScreen(graph: Graph, nav: Navigator) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Plain helpers (pluralSongs, formatBytes, ...) read their strings from this.
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val actions = remember(nav) { AppActions(graph, nav, snackbar, scope) }
    androidx.compose.runtime.LaunchedEffect(actions) { graph.connect.messages.collect { actions.toast(it) } }
    val saveable = rememberSaveableStateHolder()
    val focus = remember { EntryFocus() }
    val washes = remember { EntryWashes() }
    val mainFocus = remember { FocusRequester() }
    val nowPlayingPrimary = remember { FocusRequester() } // play/pause
    val queuePrimary = remember { FocusRequester() } // the "Now playing" row
    val input = LocalInputModeManager.current
    val storyPrimary = remember { FocusRequester() } // the pages
    val overlay = actions.nowPlayingOpen || actions.queueOpen || actions.wrapped != null

    // Touch: a text field underneath would keep the keyboard up, and its selection handles and
    // toolbar (windows of their own) would show on top. With keys, overlayFocus moves focus instead.
    val focusManager = LocalFocusManager.current
    val screensCovered = overlay || actions.fullArt != null
    LaunchedEffect(screensCovered) { if (screensCovered && !input.keys) focusManager.clearFocus(force = true) }

    androidx.compose.runtime.LaunchedEffect(nav.requestNowPlaying) {
        if (nav.requestNowPlaying) { actions.nowPlayingOpen = true; nav.requestNowPlaying = false }
    }

    // Let into someone's queue: straight to what's playing in it.
    val inQueue = graph.share.joined.collectAsStateWithLifecycle().value != null
    var wasInQueue by remember { mutableStateOf(inQueue) }
    LaunchedEffect(inQueue) {
        if (inQueue && !wasInQueue) { actions.fullArt = null; actions.nowPlayingOpen = true }
        wasInQueue = inQueue
    }

    // Remote/keyboard: opening a screen focuses its main action, going back returns
    // to where you were, switching tabs leaves focus on the tab. Closing an overlay
    // returns focus to where it was.
    var shown by remember { mutableStateOf<Shown?>(null) }
    androidx.compose.runtime.LaunchedEffect(nav.top) {
        val before = shown
        shown = Shown(nav.tab, nav.stack.size)
        val into = nav.focusIntoTab.also { nav.focusIntoTab = null }
        if (overlay || !input.keys || (before != null && before.tab != nav.tab && into == null)) return@LaunchedEffect
        val targets = focus[nav.top]
        // The focused control has just gone with its tab, and its focus is handed on (to the
        // first tab) after this frame; take it into the screen once that's happened.
        if (into != null) androidx.compose.runtime.withFrameNanos {}
        if (before == null || into == TabFocus.OPENED || nav.stack.size > before.size) targets.focusOpened { actions.wrapped != null }
        else if (!targets.restoreFocus(retry = into != null)) targets.area.focusWhenReady()
    }
    var hadOverlay by remember { mutableStateOf(false) }
    /** The open story's [WrappedShow.first][eu.bradshaw.seidr.ui.wrapped.WrappedShow.first]; null without one. */
    var storyFirst by remember { mutableStateOf<Boolean?>(null) }
    androidx.compose.runtime.LaunchedEffect(overlay) {
        if (hadOverlay && !overlay && input.keys) {
            // After a story, its playlist's page: back on its button, or if the story came up
            // with the page, which hasn't had focus yet, on the main action.
            when (storyFirst) {
                true -> focus[nav.top].focusOpened()
                false -> focus[nav.top].let { if (!it.restoreFocus(retry = false)) it.area.focusWhenReady() }
                // The focus groups' own restoring works for the tabs, but loses its place inside a
                // screen's list (it went to the first tab), so there it's the screen's memory.
                null -> if (focus.inside?.let { focus[it].restoreFocus(retry = false) } != true) mainFocus.focusWhenReady()
            }
        }
        storyFirst = actions.wrapped?.first
        hadOverlay = overlay
    }

    // How far a back swipe has pulled Now Playing / the queue down (0..1). Left there while it
    // slides out (it's already off screen), and put back when it next opens.
    val npSwipe = remember { Animatable(0f) }
    val queueSwipe = remember { Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(actions.nowPlayingOpen) { if (actions.nowPlayingOpen) npSwipe.snapTo(0f) }
    androidx.compose.runtime.LaunchedEffect(actions.queueOpen) { if (actions.queueOpen) queueSwipe.snapTo(0f) }

    // Now Playing and the queue slide over the screens; once one covers them, the screens
    // underneath stay composed but aren't drawn. Drawn anyway, a TV's GPU spent most of each
    // frame of a cover slide on Home's covers hidden under Now Playing.
    val npShown = remember { MutableTransitionState(false) }
    // The art shown full screen, kept while it fades out; and how far a back swipe has faded it.
    var shownArt by remember { mutableStateOf<FullArt?>(null) }
    actions.fullArt?.let { if (it != shownArt) shownArt = it }
    val artSwipe = remember { Animatable(0f) }
    LaunchedEffect(actions.fullArt) { if (actions.fullArt != null) artSwipe.snapTo(0f) }
    // The same for a Wrapped! story.
    var shownStory by remember { mutableStateOf<eu.bradshaw.seidr.ui.wrapped.WrappedShow?>(null) }
    actions.wrapped?.let { if (it !== shownStory) shownStory = it }
    val storySwipe = remember { Animatable(0f) }
    LaunchedEffect(actions.wrapped) { if (actions.wrapped != null) storySwipe.snapTo(0f) }
    val storyShown = remember { MutableTransitionState(false) }
    if (storyShown.targetState != (actions.wrapped != null)) storyShown.targetState = actions.wrapped != null
    val queueShown = remember { MutableTransitionState(false) }
    if (npShown.targetState != actions.nowPlayingOpen) npShown.targetState = actions.nowPlayingOpen
    if (queueShown.targetState != actions.queueOpen) queueShown.targetState = actions.queueOpen
    val covered by remember {
        derivedStateOf {
            (npShown.isIdle && npShown.currentState && npSwipe.value == 0f) ||
                (queueShown.isIdle && queueShown.currentState && queueSwipe.value == 0f) ||
                (storyShown.isIdle && storyShown.currentState && storySwipe.value == 0f)
        }
    }

    val hidden = remember(actions) { { covered || actions.fullArt != null } }
    CompositionLocalProvider(LocalActions provides actions, LocalWashes provides washes) {
        CompositionLocalProvider(eu.bradshaw.seidr.ui.wrapped.LocalCovered provides hidden) { BoxWithConstraints(Modifier.fillMaxSize().drawWithContent { if (!covered) drawContent() }
            .background(MaterialTheme.colorScheme.background).focusArea(mainFocus)) {
            val wide = maxWidth >= 600.dp
            // How far a back swipe has slid the top screen off (0..1).
            val swipe = remember { Animatable(0f) }
            var swiping by remember { mutableStateOf(false) }
            PredictiveBackHandler(enabled = actions.fullArt != null || actions.wrapped != null || actions.queueOpen || actions.nowPlayingOpen || nav.stack.size > 1 || nav.tab != Tab.HOME) { events ->
                if (actions.fullArt != null) {
                    // The art fades with the swipe; letting go finishes the fade.
                    followBack(artSwipe, scope) { events.collect(it) }
                    actions.fullArt = null
                    return@PredictiveBackHandler
                }
                if (actions.queueOpen || actions.nowPlayingOpen) {
                    // The sheet follows the swipe down, then carries on off the bottom.
                    followBack(if (actions.queueOpen) queueSwipe else npSwipe, scope) { events.collect(it) }
                    if (actions.queueOpen) actions.queueOpen = false else actions.nowPlayingOpen = false
                    return@PredictiveBackHandler
                }
                if (actions.wrapped != null) {
                    followBack(storySwipe, scope) { events.collect(it) }
                    actions.wrapped = null
                    return@PredictiveBackHandler
                }
                // Like iOS: the screen follows the finger off to the right, uncovering the one
                // below (from a tab's root, Home).
                followBack(swipe, scope, onStart = { swiping = true }, onCancelled = { swiping = false }) { events.collect(it) }
                nav.pop()
                swiping = false
                swipe.snapTo(0f)
            }
            if (wide) WideLayout(nav, saveable, focus, actions, snackbar, if (swiping) swipe.value else null)
            else NarrowLayout(nav, saveable, focus, actions, snackbar, if (swiping) swipe.value else null)
        } }
        // Now Playing and the queue cover the whole window on both screens.
        // A drag down pulls Now Playing with it too; outside its layer, so the finger isn't measured from a moving sheet.
        val npPull = Modifier.pullDownToClose(npSwipe) { actions.nowPlayingOpen = false }
            .graphicsLayer { translationY = npSwipe.value * size.height }
        val queuePull = Modifier.graphicsLayer { translationY = queueSwipe.value * size.height }
        // Full-screen art fades in over everything (bar and rail included) and out again.
        AnimatedVisibility(actions.fullArt != null, enter = fadeIn(tween(FULL_ART_FADE_MS)), exit = fadeOut(tween(FULL_ART_FADE_MS))) {
            shownArt?.let { FullArtView(it, back = { artSwipe.value }, onClose = { actions.fullArt = null }) }
        }
        AnimatedVisibility(storyShown, enter = fadeIn(tween(STORY_FADE_MS)), exit = fadeOut(tween(STORY_FADE_MS))) {
            shownStory?.let { s ->
                val active = actions.wrapped != null && !actions.sheetOpen
                eu.bradshaw.seidr.ui.wrapped.WrappedStory(s, active, storyPrimary, back = { storySwipe.value }, onClose = { actions.wrapped = null },
                    modifier = Modifier.overlayFocus(active, storyPrimary))
            }
        }
        AnimatedVisibility(npShown, npPull, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            CompositionLocalProvider(LocalPrimaryFocus provides nowPlayingPrimary) {
                NowPlayingScreen(onClose = { actions.nowPlayingOpen = false }, onQueue = { actions.queueOpen = true },
                    modifier = Modifier.overlayFocus(actions.nowPlayingOpen && !actions.queueOpen, nowPlayingPrimary))
            }
        }
        AnimatedVisibility(queueShown, queuePull, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            CompositionLocalProvider(LocalPrimaryFocus provides queuePrimary) {
                QueueScreen(onClose = { actions.queueOpen = false }, modifier = Modifier.overlayFocus(actions.queueOpen, queuePrimary))
            }
        }
        // Over the queue too: the screens' own one isn't drawn under it. Now Playing has its own, clear of its buttons.
        if ((actions.sheetOpen || actions.wrapped != null) && !(actions.nowPlayingOpen && !actions.queueOpen)) Box(Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 16.dp), contentAlignment = Alignment.BottomCenter) {
            SnackbarHost(snackbar)
        }
        AddToPlaylistDialog()
        eu.bradshaw.seidr.ui.components.JourneyDialog()
        eu.bradshaw.seidr.ui.components.NotificationsDialog()
        eu.bradshaw.seidr.ui.components.ShareCardDialog()
        eu.bradshaw.seidr.ui.accounts.ArtAsProfilePicture()
        eu.bradshaw.seidr.ui.components.JoinRequests()
        eu.bradshaw.seidr.ui.components.DeleteAsk()
        eu.bradshaw.seidr.ui.components.PlayWhere()
        eu.bradshaw.seidr.ui.screens.CheckCode(graph.connect, graph.settings.active.collectAsStateWithLifecycle().value?.name)
    }
}

/**
 * Drag down to pull a full-screen sheet with the finger ([pull]: how far, 0..1 of its height),
 * and let go far enough down, or flung down, to close it; otherwise it springs back. Children
 * see the drag first, so sideways pagers, the scrubber and scrolling lyrics keep theirs.
 */
private fun Modifier.pullDownToClose(pull: Animatable<Float, AnimationVector1D>, onClose: () -> Unit) = pointerInput(pull) {
    coroutineScope {
        val tracker = VelocityTracker()
        var total = 0f
        fun settle(close: Boolean) = launch {
            if (close) {
                pull.animateTo(1f, tween(160))
                onClose()
            } else pull.animateTo(0f, tween(200))
        }
        detectVerticalDragGestures(
            onDragStart = { total = 0f; tracker.resetTracking() },
            onDragEnd = {
                val v = tracker.calculateVelocity().y
                val fling = 1_000.dp.toPx()
                settle(v > fling || (total > 120.dp.toPx() && v > -fling / 2))
            },
            onDragCancel = { settle(false) },
        ) { change, dy ->
            change.consume()
            tracker.addPosition(change.uptimeMillis, change.position)
            total = (total + dy).coerceAtLeast(0f)
            launch { pull.snapTo(total / size.height) }
        }
    }
}

/** The nav destinations, as slim icon-and-label items: bold and filled when selected, no pill. */
@Composable
private fun NavItem(spec: TabSpec, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    NavItemLayout(
        if (selected) spec.selected else spec.unselected, stringResource(spec.label), color, bold = selected,
        modifier.clip(RoundedCornerShape(12.dp)).selectable(selected, onClick = onClick, role = Role.Tab),
    )
}

/**
 * Opens Now Playing; sits after the tabs. Filled and in the theme colour while
 * something plays, dimmed and disabled while the queue is empty.
 */
@Composable
private fun NowPlayingItem(actions: AppActions, modifier: Modifier = Modifier) {
    val ui by actions.player.ui.collectAsStateWithLifecycle()
    val cs = MaterialTheme.colorScheme
    val has = ui.current != null
    val color = when {
        ui.isPlaying -> cs.primary
        has -> cs.onSurfaceVariant
        else -> cs.onSurfaceVariant.copy(alpha = 0.38f)
    }
    NavItemLayout(
        if (ui.isPlaying) Icons.Filled.PlayCircle else Icons.Outlined.PlayCircle, stringResource(R.string.nav_now_playing), color, bold = false,
        modifier.clip(RoundedCornerShape(12.dp))
            .clickable(enabled = has, role = Role.Button) { actions.nowPlayingOpen = true },
    )
}

@Composable
private fun NavItemLayout(icon: ImageVector, label: String, color: Color, bold: Boolean, modifier: Modifier) {
    Column(
        modifier.padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = color)
        Text(
            // Shrinks to fit rather than wrapping (which drops the second word): the
            // rail is narrow, and "Now Playing" outgrows it at larger font scales.
            label, color = color, maxLines = 1, softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 11.sp),
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * Follows a back swipe's progress (0..1) with [pull], and once it's committed carries it on
 * to 1; cancelled, it springs back to 0 and the cancellation carries on. A remote's Back has
 * no progress: then nothing moves (and [onStart] isn't called) and the caller just closes.
 * [collect] collects the handler's events into the collector it's given (lint wants to see
 * each handler collect its own).
 */
internal suspend fun followBack(
    pull: Animatable<Float, AnimationVector1D>, scope: CoroutineScope,
    onStart: () -> Unit = {}, onCancelled: () -> Unit = {},
    collect: suspend (FlowCollector<BackEventCompat>) -> Unit,
) {
    var moved = false
    try {
        collect {
            if (!moved) { moved = true; onStart() }
            pull.snapTo(it.progress)
        }
        if (moved) pull.animateTo(1f, tween(160))
    } catch (e: CancellationException) {
        scope.launch { pull.animateTo(0f, tween(200)); onCancelled() }
        throw e
    }
}

/**
 * The [top] page, and mid back-swipe ([swipe], 0..1) the one [below] it too: the top
 * follows the finger off to the right, uncovering the one below, which comes in from
 * [parallax] of the width to the left and out of shadow. Keyed by page, so the one below
 * carries on (rather than starting over) once the swipe takes the top one away.
 */
@Composable
internal fun <T : Any> SwipeStack(
    top: T, below: T?, swipe: Float?, parallax: Float, shape: Shape,
    page: @Composable (T) -> Modifier, content: @Composable (T) -> Unit,
) {
    val shown = if (swipe != null && below != null) listOf(below, top) else listOf(top)
    shown.forEach { entry ->
        key(entry) {
            val under = swipe != null && entry !== top
            val p = swipe ?: 0f
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        if (swipe == null) return@graphicsLayer
                        translationX = if (under) -parallax * size.width * (1f - p) else p * size.width
                        if (!under) { shadowElevation = 24.dp.toPx(); this.shape = shape }
                    }
                    .then(page(entry))
                    .drawWithContent {
                        drawContent()
                        if (under) drawRect(Color.Black.copy(alpha = 0.35f * (1f - p)))
                    },
            ) { content(entry) }
        }
    }
}

/**
 * Cover screen: the screen fills the window and scrolls under the floating
 * chrome (a slim nav bar on a fade to the background).
 * Screens pad their ends by [LocalBottomChrome] so the last row clears it.
 */
@Composable
private fun NarrowLayout(
    nav: Navigator, saveable: SaveableStateHolder, focus: EntryFocus, actions: AppActions, snackbar: SnackbarHostState,
    /** While a back swipe is under way, how far the top screen has slid off (0..1). */
    swipe: Float?,
) {
    val density = LocalDensity.current
    var chrome by remember { mutableStateOf(0.dp) }
    val bg = MaterialTheme.colorScheme.background
    val washes = LocalWashes.current!!
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalBottomChrome provides chrome) {
            SwipeStack(nav.top, nav.below, swipe, parallax = 0.25f, shape = RectangleShape,
                page = { Modifier.background(bg).background(washBrush()).artBackground(washes[it]) }) { entry ->
                PageBackdrop(washes[entry])
                Box(Modifier.fillMaxSize().statusBarsPadding()) { EntryHost(entry, saveable, focus) }
            }
        }
        // The nav bar follows the top page, and mid back-swipe moves toward the
        // one coming back in step with the slide.
        val topWash = washes[nav.top]
        val underWash = nav.below?.takeIf { swipe != null }?.let { washes[it] } ?: topWash
        val swipeP = if (underWash === topWash) 0f else swipe ?: 0f
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { chrome = with(density) { it.height.toDp() } }
                .drawBehind {
                    // Fades into the page's own background (an album's art colours).
                    val under = lerp(topWash.bottom(bg), underWash.bottom(bg), swipeP)
                    drawRect(Brush.verticalGradient(0f to under.copy(alpha = 0f), 0.3f to under.copy(alpha = 0.9f), 0.5f to under))
                }
                .navigationBarsPadding()
                .padding(top = 24.dp),
        ) {
            // Tinted like the page under it (an album's art colours).
            val base = MaterialTheme.colorScheme
            val navScheme = lerpScheme(rememberPageScheme(topWash, base), rememberPageScheme(underWash, base), swipeP)
            MaterialTheme(colorScheme = navScheme) {
                Row(Modifier.fillMaxWidth().height(60.dp).padding(top = 4.dp).onFocusChanged { if (it.hasFocus) focus.inside = null }) {
                    tabs.forEach { t -> NavItem(t, nav.tab == t.tab, { nav.select(t.tab) }, Modifier.weight(1f).fillMaxHeight()) }
                    NowPlayingItem(actions, Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
        if (!actions.sheetOpen && actions.wrapped == null) SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = chrome))
    }
}

/**
 * Inner screen (and TV): a rail (tabs, Now Playing, Settings at the foot), then
 * rounded panes (the tab's root list beside the open detail) on a darker
 * ground. Nothing overlaps, so a remote's focus never hides.
 */
@Composable
private fun WideLayout(
    nav: Navigator, saveable: SaveableStateHolder, focus: EntryFocus, actions: AppActions, snackbar: SnackbarHostState,
    /** While a back swipe is under way, how far the top screen has slid off (0..1). */
    swipe: Float?,
) {
    val cs = MaterialTheme.colorScheme
    val pane = RoundedCornerShape(12.dp)
    val washes = LocalWashes.current!!
    val paneBrush = washBrush(height = 360.dp, themeStrength = 0.7f)
    Box(Modifier.fillMaxSize().background(lerp(cs.background, Color.Black, 0.45f))) {
        Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 4.dp, end = 8.dp, bottom = 8.dp)) {
            Column(
                Modifier.width(80.dp).fillMaxHeight().onFocusChanged { if (it.hasFocus) focus.inside = null },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                tabs.forEach { t ->
                    NavItem(t, nav.tab == t.tab, { nav.select(t.tab) }, Modifier.width(76.dp).padding(vertical = 2.dp).height(60.dp))
                }
                NowPlayingItem(actions, Modifier.width(76.dp).padding(vertical = 2.dp).height(60.dp))
                Spacer(Modifier.weight(1f))
                eu.bradshaw.seidr.ui.accounts.SwitchAccountButton(Modifier.width(76.dp).height(60.dp), label = true)
                SettingsButton(Modifier.width(76.dp).height(60.dp), label = true)
            }
            CompositionLocalProvider(LocalWideShell provides true) {
                BoxWithConstraints(Modifier.weight(1f)) {
                    // Unfolded in portrait is only ~700dp: show one pane rather than squeeze two.
                    val detail = nav.stack.size > 1
                    val split = detail && maxWidth >= 720.dp
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // One pane: the whole stack, as on the cover screen. Split: the root on its
                        // own, the rest in the detail pane, whose last page slides off to the ground.
                        // The same call either way, so the root carries on when the split closes.
                        val page: @Composable (Entry) -> Modifier = {
                            Modifier.clip(pane).background(cs.background).background(paneBrush).artBackground(washes[it])
                        }
                        // On a TV, the Wrapped! card beside an open page rests: moving, it redraws every
                        // frame, which a slow GPU needs for the list being scrolled.
                        val rest by rememberUpdatedState(split && LocalIsTv.current)
                        val covered = LocalCovered.current
                        val still = remember(covered) { { rest || covered() } }
                        CompositionLocalProvider(LocalCovered provides still) {
                            Box(Modifier.fillMaxHeight().weight(if (split) 0.4f else 1f)) {
                                SwipeStack(if (split) nav.root else nav.top, nav.below.takeUnless { split }, swipe, 0f, pane, page) {
                                    PageBackdrop(washes[it])
                                    EntryHost(it, saveable, focus)
                                }
                            }
                        }
                        if (split) Box(Modifier.fillMaxHeight().weight(0.6f)) {
                            SwipeStack(nav.top, nav.below.takeIf { nav.stack.size > 2 }, swipe, 0f, pane, page) {
                                PageBackdrop(washes[it])
                                EntryHost(it, saveable, focus)
                            }
                        }
                    }
                }
            }
        }
        if (!actions.sheetOpen && actions.wrapped == null) SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
    }
}

/** A Wrapped! story's fade in and out. */
private const val STORY_FADE_MS = 300
/** Full-screen art's fade in and out. */
private const val FULL_ART_FADE_MS = 220
