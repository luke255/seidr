package eu.bradshaw.seidr.playback

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.data.api.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A story's own music, on a player of its own: the queue is never touched.
 * Whatever the queue was playing (here, or on the device being controlled)
 * fades to a pause for it and fades back in after. These songs play on the
 * device showing the story, aren't scrobbled, and end with it.
 *
 * Main thread only.
 */
@OptIn(UnstableApi::class)
class StoryMusic(private val context: Context, private val graph: Graph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var exo: ExoPlayer? = null
    private var songs: List<Song> = emptyList()
    private var first: String? = null
    /** What's happening now: the queue fading out or in, or a fade here. Each new thing takes over from the last. */
    private var job: Job? = null
    /** The queue was playing, so it's to play again. */
    private var owed = false
    /** The app isn't on screen. */
    private var held = false
    private var level = 0f
    private var gain = 1f
    private var errors = 0

    private val _on = MutableStateFlow(false)
    /** The sound button: on unless it's been switched off, or something else has stopped the music. */
    val on: StateFlow<Boolean> = _on.asStateFlow()

    /** Starts [list] at [songId], once the queue has faded out. With nothing that can play, the queue is left alone. */
    fun open(list: List<Song>, songId: String?) {
        job?.cancel()
        release()
        songs = list.filter(::playable)
        first = songId
        if (songs.isEmpty()) {
            // Opened again as the last one was closing: the queue still gets to come back.
            if (owed) close()
            return
        }
        _on.value = true
        errors = 0
        job = scope.launch {
            if (owed || graph.player.ui.value.showPause) {
                owed = true
                graph.player.fade(play = false, QUEUE_OUT_MS)
                delay(QUEUE_OUT_MS + 100L)
            }
            start()
            ramp(1f, IN_MS)
        }
    }

    private fun playable(s: Song): Boolean =
        !s.locked && graph.kids.playing?.playable(s.id) != false && s.id !in graph.bad.skipped.value &&
            (graph.status.online.value || graph.downloads.isDownloaded(s.id))

    private fun start() {
        val p = ExoPlayer.Builder(context)
            .setMediaSourceFactory(SongSource.factory(context, graph))
            // Focus of its own: if the queue is played meanwhile (the notification, another device), this stops.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        exo = p
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = applyGain()

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) return
                // Headphones out, another app, or the queue itself: it's not for the story to start anything again.
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                    owed = false
                    _on.value = false
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w("Story", "can't play ${p.currentMediaItem?.mediaId}: $error")
                if (++errors > 3 || !p.hasNextMediaItem()) { _on.value = false; return }
                p.seekToNextMediaItem()
                p.prepare()
            }
        })
        val at = songs.indexOfFirst { it.id == first }.coerceAtLeast(0)
        level = 0f
        p.setMediaItems(songs.map { MediaItem.Builder().setMediaId(it.id).setUri(songUri(it.id)).build() }, at, 0)
        applyGain()
        p.prepare()
        p.playWhenReady = _on.value && !held
    }

    /** The story has reached [songId]. Not in the list: whatever's playing carries on. */
    fun skipTo(songId: String?) {
        val p = exo
        // Still waiting for the queue to fade: it'll start there.
        if (p == null) { if (songs.any { it.id == songId }) first = songId; return }
        val at = songs.indexOfFirst { it.id == songId }
        if (at < 0 || at == p.currentMediaItemIndex) return
        job?.cancel()
        job = scope.launch {
            if (p.isPlaying) ramp(0f, SKIP_OUT_MS)
            p.seekTo(at, 0)
            ramp(1f, SKIP_IN_MS)
        }
    }

    /** The sound button. */
    fun toggle() {
        if (songs.isEmpty()) return
        _on.value = !_on.value
        val p = exo ?: return
        job?.cancel()
        job = scope.launch {
            if (_on.value) {
                if (p.playbackState == Player.STATE_IDLE) p.prepare()
                p.play()
                ramp(1f, SKIP_IN_MS)
            } else {
                ramp(0f, SKIP_OUT_MS)
                p.pause()
            }
        }
    }

    /** Waits while the app is off screen: there's no notification to stop it from. */
    fun hold(hold: Boolean) {
        held = hold
        exo?.playWhenReady = !hold && _on.value
    }

    /** The story is over: its music fades away, and the queue comes back if it had been playing. */
    fun close() {
        job?.cancel()
        songs = emptyList()
        // Closed behind the user's back, with the app off screen: music shouldn't start up from nowhere.
        if (held) owed = false
        job = scope.launch {
            if (exo?.isPlaying == true) ramp(0f, OUT_MS)
            release()
            if (!owed) return@launch
            graph.player.fade(play = true, QUEUE_IN_MS)
            // Owed until it's really playing, in case a story opens again first.
            withTimeoutOrNull(2_000) { graph.player.ui.first { it.showPause } }
            owed = false
        }
    }

    private fun release() {
        val p = exo ?: return
        exo = null
        p.currentMediaItem?.mediaId?.let(graph.streamQuality::forget)
        p.release()
        _on.value = false
    }

    private fun applyGain() {
        val song = songs.getOrNull(exo?.currentMediaItemIndex ?: return)
        gain = if (song == null || !graph.loudness.on.value) 1f else Loudness.volume(song.replayGain?.trackGain, song.replayGain?.albumGain, albumMode = false)
        setLevel(level)
    }

    private fun setLevel(v: Float) {
        level = v
        // Squared sounds even, as in FadingPlayer.
        exo?.volume = v * v * gain
    }

    private suspend fun ramp(to: Float, ms: Int) {
        val from = level
        val steps = ms / 16
        for (i in 1..steps) {
            setLevel(from + (to - from) * i / steps)
            delay(16)
        }
    }

    private companion object {
        const val QUEUE_OUT_MS = 700
        const val QUEUE_IN_MS = 1500
        const val IN_MS = 700
        const val OUT_MS = 300 // the story's own fade, after which it's cut off
        const val SKIP_OUT_MS = 200
        const val SKIP_IN_MS = 350
    }
}
