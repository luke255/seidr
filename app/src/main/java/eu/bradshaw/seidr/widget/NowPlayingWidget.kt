package eu.bradshaw.seidr.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.Gravity
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.MainActivity
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.ui.theme.ArtScheme

/** The home screen widget: what's playing, with the usual buttons. [Widgets] keeps it up to date. */
class NowPlayingWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Graph.get(context).widgets.redraw()

    /** Resized. Android 12 and later pick from the sizes they've been given. */
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        if (Build.VERSION.SDK_INT < 31) Graph.get(context).widgets.redraw()
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action !in ACTIONS) return super.onReceive(context, intent)
        // Held until the player's been told: with the app closed, it has to start first.
        val held = goAsync()
        val graph = Graph.get(context)
        val player = graph.player
        player.whenReady(held::finish) {
            if (!graph.widgets.mayPress()) graph.widgets.redraw() else when (action) {
                PLAY_PAUSE -> player.playPause()
                NEXT -> player.next()
                PREVIOUS -> player.previous()
                LOVE -> player.toggleLove()
            }
        }
    }

    companion object {
        private const val PLAY_PAUSE = "eu.bradshaw.seidr.widget.PLAY_PAUSE"
        private const val NEXT = "eu.bradshaw.seidr.widget.NEXT"
        private const val PREVIOUS = "eu.bradshaw.seidr.widget.PREVIOUS"
        private const val LOVE = "eu.bradshaw.seidr.widget.LOVE"
        private val ACTIONS = setOf(PLAY_PAUSE, NEXT, PREVIOUS, LOVE)

        fun component(context: Context) = ComponentName(context, NowPlayingWidget::class.java)

        /**
         * One look for each shape it can be resized to; the launcher picks. Before Android 12 it
         * can't, so it's given the one for [size], in dp.
         */
        fun views(context: Context, state: WidgetState, look: ArtScheme, art: Bitmap?, size: SizeF?): RemoteViews {
            fun of(layout: Int) = RemoteViews(context.packageName, layout).apply { fill(context, state, look, art) }
            // Everything's said for each width: resized, the launcher keeps the views it has.
            fun row(text: Boolean, next: Boolean, love: Boolean) = of(R.layout.widget_row).apply {
                fun show(id: Int, on: Boolean) = setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
                show(R.id.widget_text, text)
                show(R.id.widget_next, next && state.song != null)
                show(R.id.widget_love, love && state.canLove)
                setInt(android.R.id.background, "setGravity", if (text) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER)
            }
            val shapes = listOf<Pair<SizeF, () -> RemoteViews>>(
                SizeF(100f, 40f) to { row(text = false, next = false, love = false) },
                SizeF(200f, 40f) to { row(text = false, next = true, love = false) },
                SizeF(250f, 40f) to { row(text = true, next = true, love = false) },
                SizeF(310f, 40f) to { row(text = true, next = true, love = true) },
                SizeF(100f, 100f) to { of(R.layout.widget_square) },
                SizeF(250f, 100f) to { of(R.layout.widget_card) },
                // The card's cover is as wide as it's tall: taller, it needs more room beside it for the buttons.
                SizeF(250f, 120f) to { of(R.layout.widget_square) },
                SizeF(300f, 120f) to { of(R.layout.widget_card) },
                SizeF(300f, 160f) to { of(R.layout.widget_square) },
                SizeF(340f, 160f) to { of(R.layout.widget_card) },
                SizeF(340f, 200f) to { of(R.layout.widget_square) },
                SizeF(360f, 200f) to { of(R.layout.widget_card) },
                SizeF(360f, 230f) to { of(R.layout.widget_square) },
                SizeF(400f, 230f) to { of(R.layout.widget_card) },
            )
            if (Build.VERSION.SDK_INT >= 31) return RemoteViews(shapes.associate { (s, make) -> s to make() })
            // The last that fits: they go from small to big.
            return (shapes.lastOrNull { (s, _) -> size != null && s.width <= size.width && s.height <= size.height } ?: shapes.first()).second()
        }

        private fun RemoteViews.fill(context: Context, state: WidgetState, look: ArtScheme, art: Bitmap?) {
            val song = state.song
            val text = look.scheme.onBackground.toArgb()
            // A widget's background can't be coloured before Android 12: it stays dark, and play goes without its circle.
            val coloured = Build.VERSION.SDK_INT >= 31
            if (coloured) setColorStateList(android.R.id.background, "setBackgroundTintList", ColorStateList.valueOf(look.wash.toArgb()))
            setTextViewText(R.id.widget_title, song?.title ?: context.getString(R.string.app_name))
            setTextViewText(R.id.widget_artist, song?.artist ?: context.getString(R.string.player_nothing_playing))
            setTextColor(R.id.widget_title, text)
            setTextColor(R.id.widget_artist, look.scheme.onSurfaceVariant.toArgb())
            if (art != null) setImageViewBitmap(R.id.widget_art, art) else setImageViewResource(R.id.widget_art, R.drawable.widget_no_art)

            setImageViewResource(R.id.widget_play, if (state.pause) R.drawable.ic_widget_pause else R.drawable.ic_widget_play)
            setContentDescription(R.id.widget_play, context.getString(if (state.pause) R.string.player_pause else R.string.player_play))
            if (coloured) setColorStateList(R.id.widget_play, "setBackgroundTintList", ColorStateList.valueOf(text))
            else setInt(R.id.widget_play, "setBackgroundResource", 0)
            setInt(R.id.widget_play, "setColorFilter", if (coloured) look.wash.toArgb() else text)
            setImageViewResource(R.id.widget_love, if (state.loved) R.drawable.ic_widget_loved else R.drawable.ic_widget_love)
            setContentDescription(R.id.widget_love, context.getString(if (state.loved) R.string.playback_unlove else R.string.playback_love))
            setInt(R.id.widget_love, "setColorFilter", if (state.loved) look.scheme.primary.toArgb() else text)
            for (id in listOf(R.id.widget_next, R.id.widget_previous)) setInt(id, "setColorFilter", text)

            // Nothing to play from here: the buttons go, and all of it opens the app.
            val shown = if (song != null) View.VISIBLE else View.GONE
            for (id in listOf(R.id.widget_play, R.id.widget_next, R.id.widget_previous)) setViewVisibility(id, shown)
            setViewVisibility(R.id.widget_love, if (state.canLove) shown else View.GONE)

            setOnClickPendingIntent(android.R.id.background, open(context, nowPlaying = song != null))
            setOnClickPendingIntent(R.id.widget_play, press(context, PLAY_PAUSE))
            setOnClickPendingIntent(R.id.widget_next, press(context, NEXT))
            setOnClickPendingIntent(R.id.widget_previous, press(context, PREVIOUS))
            setOnClickPendingIntent(R.id.widget_love, press(context, LOVE))
        }

        private fun press(context: Context, action: String) = PendingIntent.getBroadcast(
            context, 0, Intent(context, NowPlayingWidget::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** Request codes of its own: the notification's is the same intent with something else in it. */
        private fun open(context: Context, nowPlaying: Boolean) = PendingIntent.getActivity(
            context, if (nowPlaying) 101 else 102,
            Intent(context, MainActivity::class.java).apply { if (nowPlaying) putExtra("open", "nowplaying") },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
