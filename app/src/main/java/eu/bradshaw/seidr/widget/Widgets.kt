package eu.bradshaw.seidr.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import eu.bradshaw.seidr.CoverArt
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.playback.QueueStore
import eu.bradshaw.seidr.playback.toEntry
import eu.bradshaw.seidr.ui.player.loadArtLook
import eu.bradshaw.seidr.ui.player.lookOrDefault
import eu.bradshaw.seidr.ui.theme.ArtScheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Draws [NowPlayingWidget] whenever what it shows changes. `PlaybackService` says what's playing
 * ([follow]); without it, the widget shows where the queue was left.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class Widgets(private val graph: Graph) {
    private val context: Context get() = graph.app
    /** Null while `PlaybackService` isn't running. */
    private val playing = MutableStateFlow<WidgetRules.Playing?>(null)
    /** Goes up when the launcher wants it drawn, changed or not. */
    private val asked = MutableStateFlow(0)
    private var player: Player? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = read(player)
    }

    /** The session's player, whichever it is now; null as the service goes. Main thread. */
    fun follow(p: Player?) {
        player?.removeListener(listener)
        player = p
        if (p == null) { playing.value = null; return }
        p.addListener(listener)
        read(p)
    }

    private fun read(p: Player) {
        playing.value = WidgetRules.Playing(p.currentMediaItem?.toEntry(), !Util.shouldShowPlayButton(p), p.playbackState != Player.STATE_IDLE)
    }

    fun redraw() { asked.value++ }

    private fun who(): WidgetRules.Who {
        val settings = graph.settings
        val active = settings.active.value
        return WidgetRules.Who(
            signedIn = active != null,
            asks = graph.accounts.asking.value != null || active?.let { graph.accounts.locks.of(it.id) } != null ||
                (graph.accounts.asks() && settings.profiles.value.size > 1),
            stopsOnLeaving = !settings.playsInBackground.value,
        )
    }

    /**
     * Whether a button may do anything, now there's a player. What's on the home screen can be out
     * of date (Android ended the app before it could be drawn again), and mustn't get past a PIN.
     */
    fun mayPress(): Boolean = WidgetRules.song(playing.value, null, who()) != null

    fun start() {
        val settings = graph.settings
        val who = combine(
            settings.active, settings.profiles, settings.askWho, settings.playsInBackground,
            combine(graph.accounts.asking, graph.accounts.locks.all) { _, _ -> },
        ) { active, _, _, _, _ -> active to who() }
        graph.scope.launch {
            combine(playing, who, graph.library.starredSongs, asked) { now, (active, who), loved, n ->
                val saved = if (now == null && active != null) QueueStore(context, active.key).load()?.let { it.entries.getOrNull(it.index) } else null
                val song = WidgetRules.song(now, saved, who)
                n to WidgetState(song, song != null && now?.pause == true, song?.songId in loved, song != null && !graph.guestAccount)
            }.distinctUntilChanged().collectLatest { (_, state) ->
                try {
                    draw(state)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("Widgets", "couldn't draw: $e")
                }
            }
        }
    }

    private suspend fun draw(state: WidgetState) = coroutineScope {
        // None on a TV or a headset.
        val manager: AppWidgetManager = context.getSystemService(AppWidgetManager::class.java) ?: return@coroutineScope
        val widget = NowPlayingWidget.component(context)
        val ids = manager.getAppWidgetIds(widget)
        if (ids.isEmpty()) return@coroutineScope
        fun views(art: Pair<Bitmap?, ArtScheme?>, size: SizeF?) = NowPlayingWidget.views(context, state, lookOrDefault(art.second), art.first, size)
        fun show(art: Pair<Bitmap?, ArtScheme?>) {
            if (Build.VERSION.SDK_INT >= 31) manager.updateAppWidget(widget, views(art, null))
            else for (id in ids) manager.updateAppWidget(id, views(art, size(manager.getAppWidgetOptions(id))))
        }

        val cover = state.song?.coverArt ?: return@coroutineScope show(null to null)
        val loading = async { bitmap(cover) to loadArtLook(context, cover) }
        // The buttons answer at once even if the cover's slow; it follows.
        withTimeoutOrNull(COVER_WAIT_MS) { loading.await() } ?: show(null to null)
        show(loading.await())
    }

    /** Upright, a widget is its narrowest and tallest; on its side, the other way about. */
    private fun size(options: Bundle): SizeF {
        val upright = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        fun of(key: String) = options.getInt(key).toFloat()
        return if (upright) SizeF(of(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), of(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT))
        else SizeF(of(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH), of(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT))
    }

    /** The last cover, so pausing doesn't read it again. */
    private var last: Pair<String, Bitmap>? = null

    private suspend fun bitmap(cover: String): Bitmap? {
        last?.takeIf { it.first == cover }?.let { return it.second }
        val request = ImageRequest.Builder(context).data(CoverArt(cover, 900)).size(ART_PX).allowHardware(false).build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return null
        return result.image.toBitmap().also { last = cover to it }
    }

    private companion object {
        /** Sharp enough for a big widget; the launcher refuses ones that are too large altogether. */
        const val ART_PX = 400
        const val COVER_WAIT_MS = 1_000L
    }
}
