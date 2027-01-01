package eu.bradshaw.seidr.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.vis.xr.XrVisualiserActivity
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.MainActivity
import eu.bradshaw.seidr.ui.isTv
import eu.bradshaw.seidr.vis.TapSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns the ExoPlayer and the media session (notification, lockscreen,
 * Bluetooth and headset controls, and Android Auto via [LibraryTree]). Queue logic lives in [PlayerConnection];
 * this service only plays what it's given, resolving each track to its local
 * file when one exists and to the original stream otherwise.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private lateinit var graph: Graph
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession
    /** The session's player while playback is on this device. */
    private lateinit var fading: FadingPlayer
    /** Seiðr Connect: serves this device to others, and controls another one. */
    private lateinit var connect: eu.bradshaw.seidr.connect.ConnectSession
    /** Shared queues: others in this device's, or this device in someone else's. */
    private lateinit var share: eu.bradshaw.seidr.share.ShareSession
    /** One queue per person: their other devices follow this one, or it follows them. */
    private lateinit var own: eu.bradshaw.seidr.share.OwnSession
    private lateinit var tree: LibraryTree
    /** Where the queue is kept for the account it belongs to; null while it's nobody's (a guest's, which isn't kept). */
    private var queueStore: QueueStore? = null
    /** Listening now: tells others what plays here. */
    private lateinit var listening: ListeningReporter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var tickJob: Job? = null
    /** Non-null on Android TV, where Cast (and Home Assistant) need http artwork. */
    private var publicArt: PublicArt? = null
    /** Queue slot of the last real transition; a metadata-only replace keeps it. */
    private var currentKey: String? = null

    // Scrobble bookkeeping for the current track.
    private var playedMs = 0L
    /** Up to when [playedMs] has been counted (elapsed time); 0 while nothing plays. */
    private var countedAt = 0L
    private var ticks = 0

    private fun count(on: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (countedAt != 0L) playedMs += now - countedAt
        countedAt = if (on) now else 0L
    }

    private var scrobbled = false
    private var startedAt = 0L
    private var consecutiveErrors = 0

    override fun onCreate() {
        super.onCreate()
        graph = Graph.get(this)
        queueStore = graph.settings.active.value?.let { QueueStore(this, it.key) }
        tree = LibraryTree(this, graph)

        // The audio sink is wrapped so the visualiser can see what's playing
        // (idle unless it's on screen). Never enable audio offload: the tap
        // would go silent.
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, float: Boolean, params: Boolean): AudioSink? =
                super.buildAudioSink(context, float, params)?.let(::TapSink)
        }
        player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(SongSource.factory(this, graph))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        // Buffer the start of the next item while this one plays, so a manual
        // skip to a streamed track doesn't wait on a fresh connection.
        player.preloadConfiguration = ExoPlayer.PreloadConfiguration(PRELOAD_NEXT_US)

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).putExtra("open", "nowplaying"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fading = FadingPlayer(player, scope)
        session = MediaLibrarySession.Builder(this, fading, Callback())
            .setSessionActivity(open)
            .build()
        // The playlists changed (an edit, here or elsewhere): the car's lists follow.
        scope.launch {
            graph.library.playlists.drop(1).collectLatest {
                for (id in listOf(LibraryTree.RECENT, LibraryTree.PLAYLISTS)) {
                    runCatching { session.notifyChildrenChanged(id, tree.children(id).size, null) }
                }
            }
        }
        listening = ListeningReporter(this, graph, scope) { cars.isNotEmpty() }
        listening.start()
        listening.follow(fading)
        graph.widgets.follow(fading)
        connect = eu.bradshaw.seidr.connect.ConnectSession(this, graph, fading, ::setSessionPlayer, ::blocked)
        connect.start()
        share = eu.bradshaw.seidr.share.ShareSession(this, graph, fading, connect, { session.player }, ::setSessionPlayer, { cars.isNotEmpty() }, { arrivals.there })
        share.start()
        carSignal.start()
        own = eu.bradshaw.seidr.share.OwnSession(this, graph, fading, connect, share, { session.player }, ::setSessionPlayer, { cars.isNotEmpty() }, ::blocked)

        if (isTv(this)) publicArt = PublicArt(graph, scope, player)
        player.addListener(listener)
        restoreQueue()
        // With its queue back, which it answers for from now on.
        own.start()
        graph.accounts.playback = handover
        updateLikeButton()
        scope.launch { graph.library.starredSongs.collectLatest { updateLikeButton() } }
        scope.launch { graph.kids.clean.collectLatest { updateLikeButton() } }
        scope.launch { graph.settings.shareListening.collectLatest { updateLikeButton() } }
        scope.launch {
            kotlinx.coroutines.flow.combine(graph.bad.skipped, graph.kids.rules, graph.kids.cleanRules) { _, _, _ -> }
                .collect { listsChanged = true; tidy() }
        }
        scope.launch { graph.sleep.mode.collectLatest(::sleep) }
        scope.launch { graph.loudness.on.collect { applyGain() } }
    }

    /** Another account is taking over (see `Accounts`): one queue goes away before the next comes out. */
    private val handover = object : eu.bradshaw.seidr.data.PlaybackHandover {
        override val playing: Boolean get() = session.player.playWhenReady && session.player.mediaItemCount > 0

        override fun hush() { if (player.playWhenReady) player.pause() }

        override fun park() {
            own.leaveAccount()
            share.leaveAccount()
            connect.leaveAccount()
            player.pause()
            saveQueue(now = true)
            // From here the player's queue is nobody's: emptying it mustn't empty the saved one.
            queueStore = null
            hidden = emptyList()
            player.stop()
            player.clearMediaItems()
            currentKey = null
            NowPlaying.currentSongId = null
            refreshedAt.clear()
        }

        override fun resume() {
            // Whatever a guest was playing here while nobody was signed in stops.
            connect.leaveAccount()
            player.stop()
            player.clearMediaItems()
            queueStore = graph.settings.active.value?.let { QueueStore(this@PlaybackService, it.key) }
            restoreQueue()
            updateLikeButton()
            share.sweep()
            own.arrive()
        }
    }

    /** ReplayGain for the current song, by its place in the queue ([Loudness]). */
    private fun applyGain() {
        val item = player.currentMediaItem
        if (!graph.loudness.on.value || item == null) { fading.gain = 1f; return }
        val i = player.currentMediaItemIndex
        fun albumAt(j: Int) = if (j in 0 until player.mediaItemCount) player.getMediaItemAt(j).mediaMetadata.extras?.getString("albumId") else null
        val x = item.mediaMetadata.extras
        fading.gain = Loudness.volume(
            x?.takeIf { it.containsKey("trackGain") }?.getFloat("trackGain"),
            x?.takeIf { it.containsKey("albumGain") }?.getFloat("albumGain"),
            Loudness.albumMode(albumAt(i), albumAt(i - 1), albumAt(i + 1)),
        )
    }

    /**
     * Carries out the sleep timer on whatever the session plays (here, or a
     * device it's controlling). A timed stop fades out over its last
     * [SleepTimer.FADE_MS]; the end of a song is ExoPlayer's own pause there,
     * or a pause as the next song starts on another device.
     */
    private suspend fun sleep(mode: SleepTimer.Mode?) {
        player.pauseAtEndOfMediaItems = mode == SleepTimer.Mode.EndOfSong
        if (mode !is SleepTimer.Mode.At) return
        delay((mode.atElapsedMs - SystemClock.elapsedRealtime() - SleepTimer.FADE_MS).coerceAtLeast(0))
        val p = session.player
        if (p === fading) fading.pauseSlowly(SleepTimer.FADE_MS) else p.pause()
        graph.sleep.done(mode)
    }

    /** Songs kept out of the queue: in Bad: Songs, or (a kid's login, or clean mode) not approved. */
    private fun blocked(songId: String): Boolean = !receiving && (
        songId in graph.bad.skipped.value || graph.kids.playing?.playable(songId) == false)

    /** Playing what another device sent, which has checked it. */
    private val receiving get() = graph.receiving

    private fun anyBlocked() = !receiving && (graph.bad.skipped.value.isNotEmpty() || graph.kids.playing != null)

    /** Queue entries whose song is blocked, out of the player until it isn't. */
    private var hidden: List<HiddenEntry> = emptyList()

    /**
     * The queue this device answers for: its own, or the one it sent to play elsewhere.
     * Not one it has joined.
     */
    private fun queuePlayer(): Player = sentTo() ?: player

    private fun sentTo(): Player? = session.player.takeIf { it is eu.bradshaw.seidr.cast.CastPlayer || (it as? eu.bradshaw.seidr.connect.RemotePlayer)?.peer != null }

    private fun timelineKeys(q: Player = queuePlayer()) = (0 until q.mediaItemCount).map { q.getMediaItemAt(it).mediaId }

    /** What's blocked has changed since [restoreFixedSongs] last ran. */
    private var listsChanged = false

    /** Keeps what's blocked out of the queue. Another device's, once it's caught up: until then, the one here may be out of date. */
    private fun tidy() {
        val remote = queuePlayer() as? eu.bradshaw.seidr.connect.RemotePlayer
        if (remote?.behind == true) { remote.caughtUp = { scope.launch { tidy() } }; return }
        if (listsChanged) { listsChanged = false; restoreFixedSongs() }
        hideBadSongs()
    }

    /**
     * Takes songs in Bad: Songs out of the queue, wherever they came from (the
     * app, Android Auto, a restored queue), and keeps them in [hidden].
     * Hiding the current one moves playback on to the next, as a skip would.
     */
    private fun hideBadSongs() {
        if (!anyBlocked()) return
        val q = queuePlayer()
        hidden = HiddenQueue.ofThis(timelineKeys(q), hidden)
        val plan = HiddenQueue.hide(timelineKeys(q), ::blocked)
        if (plan.isEmpty()) return
        hidden = HiddenQueue.add(timelineKeys(q), hidden, plan.map { (i, prev, next) -> HiddenEntry(q.getMediaItemAt(i).toEntry(), prev, next) })
            .takeLast(MAX_HIDDEN)
        val current = q.currentMediaItemIndex
        val out = plan.mapTo(HashSet()) { it.first }
        // The current item goes last.
        rewrite(q, (0 until q.mediaItemCount).filter { it !in out || it == current }.map(q::getMediaItemAt))
        if (current in out) q.removeMediaItem(q.currentMediaItemIndex)
        saveQueue()
    }

    /** Makes [q]'s queue [items], in as few changes as it takes. What's playing is in both, and carries on. */
    private fun rewrite(q: Player, items: List<MediaItem>) {
        for (e in HiddenQueue.edits(timelineKeys(q), items.map { it.mediaId }, q.currentMediaItem?.mediaId)) {
            if (e.from < e.to) q.removeMediaItems(e.from, e.to)
            if (e.newFrom < e.newTo) q.addMediaItems(e.from, items.subList(e.newFrom, e.newTo))
        }
    }

    /**
     * Puts hidden entries back where they were once their song leaves Bad: Songs
     * (fixed, or the integration switched off), so skipping back reaches them.
     * Only on a change to that list, not on queue edits: a shuffle toggle
     * rebuilds the queue in steps, and a half-built queue would look like a
     * replaced one and drop entries.
     */
    private fun restoreFixedSongs() {
        if (hidden.isEmpty()) return
        val q = queuePlayer()
        val r = HiddenQueue.restore(timelineKeys(q), hidden, ::blocked)
        hidden = r.hidden
        if (r.restored.isNotEmpty()) {
            val here = (0 until q.mediaItemCount).map(q::getMediaItemAt).associateBy { it.mediaId }
            rewrite(q, r.keys.map { here[it] ?: r.restored.getValue(it).toMediaItem(graph) })
        }
        saveQueue()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

    /**
     * Swiping the app away quits it, music and notification included. The
     * app's own controller lets go so nothing keeps the service bound; one
     * Android Auto still holds keeps it alive (paused) for the car. Leaving
     * the headset's immersive visualiser ends its own task too; that isn't
     * quitting.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (rootIntent?.component?.className == XrVisualiserActivity::class.java.name) return
        player.pause()
        saveQueue(now = true)
        graph.player.disconnect()
        stopSelf()
    }

    override fun onDestroy() {
        saveQueue(now = true)
        graph.widgets.follow(null)
        if (graph.accounts.playback === handover) graph.accounts.playback = null
        own.close()
        carSignal.close()
        share.close()
        listening.stop()
        connect.close()
        scope.cancel()
        session.release()
        player.release()
        NowPlaying.currentSongId = null
        super.onDestroy()
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            publicArt?.let { scope.launch { it.fill() } }
            // Same queue slot, new metadata (PublicArt's swap): not a new play.
            if (mediaItem?.mediaId == currentKey && reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
            currentKey = mediaItem?.mediaId
            applyGain()
            val previous = NowPlaying.currentSongId
            val songId = mediaItem?.mediaId?.let(::songIdOf)
            NowPlaying.currentSongId = songId
            playedMs = 0; scrobbled = false; startedAt = System.currentTimeMillis()
            if (countedAt != 0L) countedAt = SystemClock.elapsedRealtime()
            if (songId != null) scope.launch(Dispatchers.IO) { NowPlaying.nowPlaying(graph, songId) }
            // A track removed from its offline playlist while playing can go now.
            if (previous != null && previous != songId) { graph.sync.sweep(); graph.streamQuality.forget(previous) }
            updateLikeButton()
            saveQueue()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            tickJob?.cancel()
            // The part of a second since the last tick.
            count(on = isPlaying)
            if (isPlaying) {
                consecutiveErrors = 0
                // A restored queue "starts" its track at app launch; the play really starts now.
                if (playedMs == 0L) startedAt = System.currentTimeMillis()
                tickJob = scope.launch {
                    while (isActive) {
                        delay(1000)
                        count(on = true)
                        maybeScrobble()
                        if (++ticks % 10 == 0) checkpointPosition()
                    }
                }
            } else saveQueue()
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                // Posted: changing the timeline from inside its own callback confuses other listeners.
                if (anyBlocked() || listsChanged) scope.launch { tidy() }
                publicArt?.let { scope.launch { it.fill() } }
                applyGain()
                saveQueue()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) graph.sleep.done(SleepTimer.Mode.EndOfSong)
            watchStall()
        }

        override fun onPlaybackStateChanged(playbackState: Int) = watchStall()

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            Log.w("Playback", "error on ${player.currentMediaItem?.mediaId}: $error")
            // Streaming hits a dead server before anything else does; switch to offline mode
            // now (SeidrApp keeps probing and switches back).
            if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            ) graph.status.reportFailure()
            // Skip a track that won't play (offline and not downloaded, say) rather than
            // stall, but give up after a run of failures so repeat-all can't spin forever.
            if (player.playWhenReady && ++consecutiveErrors < 5) {
                val next = nextPlayableIndex() ?: return
                player.seekTo(next, 0)
                player.prepare()
            }
        }
    }

    private var stallJob: Job? = null

    /**
     * A stream that keeps buffering (a weak signal, or a server that answers
     * slowly or not at all while the phone still has a network) would hold the
     * music up for as long as bytes trickle in: no timeout fires. After
     * [STALL_MS] the server counts as unreachable, so offline mode takes over
     * (SeidrApp keeps probing and switches back) and playback moves on to the
     * next downloaded song.
     */
    private fun watchStall() {
        stallJob?.cancel()
        if (player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady) return
        val key = player.currentMediaItem?.mediaId ?: return
        stallJob = scope.launch {
            delay(STALL_MS)
            if (player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady || player.currentMediaItem?.mediaId != key) return@launch
            val songId = songIdOf(key)
            // A downloaded song can't be waiting on the network; leave the server's status alone.
            val local = graph.downloads.localFile(songId) != null
            Log.w("Playback", "stalled ${STALL_MS / 1000}s on $songId (${if (local) "local" else "stream"}), moving on")
            if (!local) graph.status.reportFailure()
            val next = nextPlayableIndex(downloadedOnly = !local) ?: return@launch
            player.seekTo(next, 0)
        }
    }

    /** The next item to try after an error. Offline, that's the next downloaded one. */
    private fun nextPlayableIndex(downloadedOnly: Boolean = !graph.status.online.value): Int? {
        val count = player.mediaItemCount
        if (count == 0) return null
        val wrap = player.repeatMode == Player.REPEAT_MODE_ALL
        if (!downloadedOnly) {
            return player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }
        }
        val from = player.currentMediaItemIndex
        for (step in 1 until count) {
            val i = from + step
            if (i >= count && !wrap) return null
            val item = player.getMediaItemAt(i % count)
            if (graph.downloads.localFile(songIdOf(item.mediaId)) != null) return i % count
        }
        return null
    }

    private fun maybeScrobble() {
        if (scrobbled) return
        val item = player.currentMediaItem ?: return
        val durMs = player.duration.takeIf { it > 0 } ?: return
        // The usual rule: half the track or four minutes, whichever is first.
        if (playedMs >= minOf(durMs / 2, 240_000L)) {
            scrobbled = true
            val songId = songIdOf(item.mediaId)
            val at = startedAt
            // Everyone in the queue gets it too: their own devices see to that.
            share.counted(item.mediaId, at)
            // Playing for a guest: their login is only here while they are, so no retries later.
            val keep = graph.settings.server.value != null
            scope.launch(Dispatchers.IO) { NowPlaying.scrobble(graph, songId, at, keepForLater = keep) }
        }
    }

    private var saveJob: Job? = null

    /** Snapshot on the main thread (the player lives there), write on IO: queues can be thousands long. */
    private fun saveQueue(now: Boolean = false) {
        if (!::player.isInitialized) return
        // Signed out, the queue is a guest's: it isn't kept.
        val queueStore = queueStore ?: return
        val n = player.mediaItemCount
        val snapshot = if (n == 0) null else SavedQueue(
            (0 until n).map { player.getMediaItemAt(it).toEntry() },
            player.currentMediaItemIndex, player.currentPosition.coerceAtLeast(0),
            PlayerPrefs.shuffle(this), player.repeatMode, hidden,
        )
        val write = { if (snapshot == null) queueStore.clear() else queueStore.save(snapshot) }
        saveJob?.cancel()
        if (now) { write(); return }
        saveJob = scope.launch(Dispatchers.IO) { write() }
    }

    private fun checkpointPosition() {
        val queueStore = queueStore ?: return
        val key = player.currentMediaItem?.mediaId ?: return
        val index = player.currentMediaItemIndex
        val pos = player.currentPosition
        scope.launch(Dispatchers.IO) { queueStore.savePosition(index, key, pos) }
    }

    private fun restoreQueue() {
        val saved = queueStore?.load() ?: return
        if (saved.entries.isEmpty()) return
        player.setMediaItems(saved.entries.map { it.toMediaItem(graph) }, saved.index.coerceIn(0, saved.entries.lastIndex), saved.positionMs)
        player.repeatMode = saved.repeat
        if (PlayerPrefs.shuffle(this) != saved.shuffle) { PlayerPrefs.setShuffle(this, saved.shuffle); graph.player.syncShuffle(saved.shuffle) }
        hidden = saved.hidden
        // Not prepared here: preparing would hit the network (and, offline, skip
        // tracks via onPlayerError). PlayerConnection.playPause prepares on demand.
        NowPlaying.currentSongId = player.currentMediaItem?.mediaId?.let(::songIdOf)
    }

    /**
     * Under Connect, the session (app, notification, lockscreen, volume keys)
     * drives another device's [eu.bradshaw.seidr.connect.RemotePlayer];
     * [fading] stays this device's own.
     */
    private fun setSessionPlayer(p: Player) {
        val old = session.player
        if (old === p) return
        if (old !== fading) old.removeListener(remoteListener)
        if (p !== fading) p.addListener(remoteListener)
        session.player = p
        graph.widgets.follow(p)
        if (old !== fading) old.release()
        share.follow(p)
        if (::own.isInitialized) own.follow(p)
        updateLikeButton()
        // A Seiðr it's sent to tells others what it plays; a Cast device can't, so this one does.
        val cast = p as? eu.bradshaw.seidr.cast.CastPlayer
        listening.follow(if (p === fading || cast != null) p else null, cast?.peer)
        // This device's to keep clean, wherever it plays: it may have come from another one, or a change was waiting on the last player.
        if (anyBlocked() || listsChanged) scope.launch { tidy() }
    }

    private val remoteListener = object : Player.Listener {
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            // As for this device's own queue (see [listener]).
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED && sentTo() != null && anyBlocked()) {
                scope.launch { tidy() }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateLikeButton()
            // The other device can't pause at the end of a song for us: pause as the next begins.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && graph.sleep.mode.value == SleepTimer.Mode.EndOfSong) {
                session.player.pause()
                graph.sleep.done(SleepTimer.Mode.EndOfSong)
            }
        }
    }

    // --- Like button on the notification and lockscreen ---------------------------

    private fun updateLikeButton() {
        val id = session.player.currentMediaItem?.mediaId?.let(::songIdOf)
        val liked = id != null && id in graph.library.starredSongs.value
        val button = CommandButton.Builder(if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
            .setDisplayName(getString(if (liked) R.string.playback_unlove else R.string.playback_love))
            .setSessionCommand(SessionCommand(CMD_LIKE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        // While a car is connected it also gets clean mode's switch, for when passengers get in.
        // It has to go in the session-wide list: Android Auto reads the platform session's custom
        // actions, and Media3 drops per-controller preferences for its (legacy) controllers.
        // So the phone's notification shows the switch too while the car is connected.
        val clean = if (cars.isEmpty()) null else cleanButton()
        // And private listening, so nobody in the back can join in.
        val private = if (cars.isEmpty()) null else privateButton()
        // The guest account is read-only: nothing to love with.
        val love = button.takeUnless { graph.guestAccount }
        session.setMediaButtonPreferences(ImmutableList.copyOf(listOfNotNull(love, clean, private)))
    }

    /** Car controllers connected now (Android Auto, Automotive), kept from connect/disconnect callbacks. */
    private val cars = mutableSetOf<MediaSession.ControllerInfo>()
    private val carSignal = CarSignal(this, scope) { carSays = it; carMoved() }
    private var carSays: Boolean? = null
    private val arrivals = CarArrivals()

    /** A car that's just connected takes this device out of anybody else's queue. */
    private fun carMoved() { if (arrivals.arrived(carSays, cars.isNotEmpty())) share.arrivedInCar() }

    /** Clean mode's switch, shown as on or off; none for a kid's login (always approved-only). */
    private fun cleanButton(): CommandButton? {
        if (graph.kids.isKid) return null
        val on = graph.kids.clean.value
        return CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(if (on) R.drawable.ic_clean_on else R.drawable.ic_clean_off)
            .setDisplayName(getString(if (on) R.string.clean_turn_off else R.string.clean_turn_on))
            .setSessionCommand(SessionCommand(CMD_CLEAN, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
    }

    /** Private listening's switch; none where it can't change (a kid always shares, a guest never does). */
    private fun privateButton(): CommandButton? {
        val login = graph.settings.server.value ?: return null
        if (login.isKid || login.guest) return null
        val on = !graph.settings.shareListening.value
        return CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(if (on) R.drawable.ic_private_on else R.drawable.ic_private_off)
            .setDisplayName(getString(if (on) R.string.private_turn_off else R.string.private_turn_on))
            .setSessionCommand(SessionCommand(CMD_PRIVATE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
    }

    private fun isCar(c: MediaSession.ControllerInfo) = c.packageName in CAR_PACKAGES

    private val refreshedAt = mutableMapOf<String, Long>()

    /**
     * Browse lists are served from the last-seen copies; this fetches behind them
     * and tells browsers to reload if anything changed. At most every 30 s per list,
     * since the reload asks for the list again.
     */
    private fun refreshInBackground(parentId: String) {
        val now = SystemClock.elapsedRealtime()
        if (refreshedAt[parentId]?.let { now - it < 30_000 } == true) return
        refreshedAt[parentId] = now
        scope.launch {
            val count = withContext(Dispatchers.IO) { runCatching { tree.refresh(parentId) }.getOrNull() }
            if (count != null) session.notifyChildrenChanged(parentId, count, null)
        }
    }

    /** Runs [block] on the service scope and hands its result to Media3 as a future. */
    private fun <T> future(block: suspend () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        scope.launch { runCatching { block() }.fold(f::set, f::setException) }
        return f
    }

    private inner class Callback : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val base = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(SessionCommand(CMD_LIKE, Bundle.EMPTY))
                .add(SessionCommand(CMD_CLEAN, Bundle.EMPTY))
                .add(SessionCommand(CMD_PRIVATE, Bundle.EMPTY))
                .add(SessionCommand(CMD_FADE, Bundle.EMPTY))
                .build()
            // Shuffle is ours (PlayerConnection reorders the queue); ExoPlayer's must never switch on,
            // so other controllers (Android Auto, Bluetooth) don't get its toggle.
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .remove(Player.COMMAND_SET_SHUFFLE_MODE)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(base)
                .setAvailablePlayerCommands(playerCommands)
                .build()
        }

        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (!isCar(controller)) return
            if (cars.add(controller)) {
                updateLikeButton()
                listening.changed()
                carMoved()
                own.arrivedInCar()
            }
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (cars.remove(controller)) {
                carMoved()
                updateLikeButton()
                listening.changed()
            }
        }

        // --- Browsing (Android Auto) ---

        override fun onGetLibraryRoot(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(LibraryResult.ofItem(tree.root(), params))

        override fun onGetChildren(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
            page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
            val all = withContext(Dispatchers.IO) { tree.children(parentId) }
            refreshInBackground(parentId)
            val from = (page * pageSize).coerceAtMost(all.size)
            val to = (from + pageSize).coerceAtMost(all.size)
            LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = future {
            tree.item(mediaId)?.let { LibraryResult.ofItem(it, null) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        }

        /** A browse item or voice search becomes a whole queue; the app's own items pass through. */
        override fun onSetMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
            startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val single = mediaItems.singleOrNull()
            val query = single?.requestMetadata?.searchQuery
            val browseId = single?.mediaId?.takeIf { id -> listOf("play/", "shuffle/", LibraryTree.PL, LibraryTree.AL).any(id::startsWith) }
            // Another device's music, with that person's login: nothing's picked here.
            if (receiving && (query != null || browseId != null)) return Futures.immediateFailedFuture(UnsupportedOperationException("playing for someone else"))
            if (query == null && browseId == null) {
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }
            return future {
                ((if (browseId != null) tree.resolve(browseId) else tree.search(query!!))
                    ?: throw IllegalArgumentException("Nothing to play for ${browseId ?: query}")).also { graph.own.picked() }
            }
        }

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == CMD_LIKE) {
                val id = session.player.currentMediaItem?.mediaId?.let(::songIdOf)
                if (id != null && !graph.guestAccount) scope.launch {
                    val now = id !in graph.library.starredSongs.value
                    if (graph.library.setSongStarred(id, now)) graph.lovedChanged()
                    updateLikeButton()
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == CMD_CLEAN) {
                if (!graph.kids.isKid) {
                    if (graph.kids.clean.value) graph.kids.cleanOff() else scope.launch { graph.kids.setClean(true) }
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == CMD_PRIVATE) {
                val login = graph.settings.server.value
                if (login != null && !login.isKid && !login.guest) graph.settings.setShareListening(!graph.settings.shareListening.value)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == CMD_FADE) {
                // Another device fades its own way.
                val p = session.player
                val ms = args.getInt(FADE_MS)
                when {
                    args.getBoolean(FADE_PLAY) -> if (p === fading) fading.playSlowly(ms) else p.play()
                    else -> if (p === fading) fading.pauseSlowly(ms) else p.pause()
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        // Controllers strip the URI from items they send, so put it back from the id.
        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
            mediaItems.map { it.buildUpon().setUri(songUri(songIdOf(it.mediaId))).build() }.toMutableList()
        )

        override fun onPlaybackResumption(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val saved = queueStore?.load()
                ?: return Futures.immediateFailedFuture(UnsupportedOperationException("no saved queue"))
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                saved.entries.map { it.toMediaItem(graph) }, saved.index, saved.positionMs,
            ))
        }
    }

    companion object {
        const val CMD_LIKE = "eu.bradshaw.seidr.LIKE"
        const val CMD_CLEAN = "eu.bradshaw.seidr.CLEAN"
        const val CMD_PRIVATE = "eu.bradshaw.seidr.PRIVATE"
        /** Play ([FADE_PLAY]) or pause, over [FADE_MS]. */
        const val CMD_FADE = "eu.bradshaw.seidr.FADE"
        const val FADE_PLAY = "play"
        const val FADE_MS = "ms"
        /** Android Auto, and Android Automotive's media app. */
        private val CAR_PACKAGES = setOf("com.google.android.projection.gearhead", "com.android.car.media")
        private const val PRELOAD_NEXT_US = 10_000_000L
        /** How long a stream may buffer before it counts as stalled ([watchStall]). */
        private const val STALL_MS = 10_000L
        private const val MAX_HIDDEN = 1000
    }
}
