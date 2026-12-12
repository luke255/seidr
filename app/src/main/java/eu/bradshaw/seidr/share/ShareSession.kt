package eu.bradshaw.seidr.share

import android.content.Context
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.connect.ConnectMessage
import eu.bradshaw.seidr.connect.ConnectSession
import eu.bradshaw.seidr.connect.RemoteOp
import eu.bradshaw.seidr.connect.RemotePlayer
import eu.bradshaw.seidr.connect.VolumeRules
import eu.bradshaw.seidr.data.DeviceStatus
import eu.bradshaw.seidr.data.KidRules
import eu.bradshaw.seidr.data.ListeningRules
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.playback.PlayerPrefs
import eu.bradshaw.seidr.playback.QueueEntry
import eu.bradshaw.seidr.playback.songIdOf
import eu.bradshaw.seidr.playback.toEntry
import eu.bradshaw.seidr.playback.toMediaItem
import eu.bradshaw.seidr.sync.Notifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.abs

/**
 * Shared queues inside PlaybackService (what goes between devices: `ShareRules.kt`).
 * A device is one of two things at a time:
 *
 * - **Host**: others are in its queue. It carries out what they ask ([ShareOp]) on
 *   whatever the session plays through, so it makes no difference whether that's
 *   this device, a speaker or another Seiðr under Connect, or that it changes.
 * - **Guest**: in someone else's. A [RemotePlayer] stands in for this device's own
 *   player, as under Connect, and its queue waits, paused, until they leave.
 *
 * Everything runs on the main thread except talking to the server.
 */
@OptIn(UnstableApi::class)
class ShareSession(
    private val context: Context,
    private val graph: Graph,
    /** This device's own player. */
    private val home: Player,
    private val connectSession: ConnectSession,
    /** What the session plays through now. */
    private val player: () -> Player,
    private val setPlayer: (Player) -> Unit,
    /** Android Auto is connected. */
    private val inCar: () -> Boolean,
) {
    private val share = graph.share
    private val connect = graph.connect
    private val settings = graph.settings
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val announcer by lazy { Announcer(context) }

    fun start() {
        share.session = this
        follow(player())
        scope.launch { graph.library.allPlaylists.collect { if (it != null) heard(it) } }
        scope.launch { for (n in news) { delay(GATHER_MS); refresh() } }
        scope.launch { for (d in dirty) { delay(GATHER_MS); write() } }
        scope.launch { combine(connect.active, connect.devices) { _, _ -> }.collect { changed() } }
        scope.launch { while (true) { delay(TICK_MS); tick() } }
        sweep()
    }

    private var sweeping: Job? = null

    /** An account is in use here: what an earlier run left on the server goes, before anything new is made. */
    fun sweep() {
        val login = settings.server.value?.takeIf { !it.guest } ?: return
        sweeping = graph.scope.launch { runCatching { ShareBox.sweep(graph.client.strictFor(login), login.username, connect.deviceId) } }
    }

    /** The service is going, or another account's coming in. */
    fun close() {
        leave()
        stopAsking()
        requests(emptyList())
        graph.live.keep(false)
        share.session = null
        follow(null)
        scope.cancel()
        announcer.close()
    }

    /** As [close], but for the next account. */
    fun leaveAccount() {
        leave()
        stopAsking()
        requests(emptyList())
        missing.clear()
        graph.live.keep(false)
    }

    // --- The server ------------------------------------------------------------------

    private val news = Channel<Unit>(Channel.CONFLATED)
    private val dirty = Channel<Unit>(Channel.CONFLATED)
    private var box: ShareBox? = null
    private var sent: ShareNote? = null
    private var sentAt = 0L
    private var fetchedAt = 0L

    private val hosting get() = members.isNotEmpty()
    private val playing get() = player().let { it.playWhenReady && it.mediaItemCount > 0 }
    /** Whether anyone could ask to join: they'd have to see it's playing. */
    private val findable get() = graph.listening.sharing.value && player().mediaItemCount > 0 &&
        (playing || SystemClock.elapsedRealtime() - playedAt < ListeningRules.PAUSED_MS)
    private var playedAt = -ListeningRules.PAUSED_MS

    fun nudged() { scope.launch { if (hosting || asking != null || guest != null || findable) news.trySend(Unit) } }

    private suspend fun refresh() {
        if (!graph.status.online.value) return
        fetchedAt = SystemClock.elapsedRealtime()
        try {
            val g = guest
            if (g == null) withContext(Dispatchers.IO) { graph.library.fetchAllPlaylists() }
            else {
                val note = withContext(Dispatchers.IO) { ShareBox.read(g.api, g.room) }
                if (guest === g) heard(g, note?.room)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "couldn't look: $e")
        }
    }

    private fun changed() { if (box != null || hosting) dirty.trySend(Unit) }

    private suspend fun write() {
        val note = note() ?: return
        val was = sent
        if (was != null && same(was, note)) return
        val login = settings.server.value ?: return
        sweeping?.join()
        val b = box ?: ShareBox(graph.client.strictFor(login)).also { box = it }
        try {
            withContext(Dispatchers.IO) { b.put(note) }
            if (box !== b) return
            // Only a sign of life is no news.
            val news = was == null || !same(was.still(), note.still())
            sent = note
            sentAt = SystemClock.elapsedRealtime()
            if (news) nudge()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "couldn't write: $e")
            delay(RETRY_MS)
            dirty.trySend(Unit)
        }
    }

    private fun note(): ShareNote? {
        val g = guest
        val a = asking
        return when {
            g != null -> ShareNote(ask = g.ask.copy(ops = g.ops.toList(), beat = beat))
            a != null -> ShareNote(ask = a.ask.copy(beat = beat))
            hosting -> ShareNote(room = room())
            else -> null
        }
    }

    private var beat = System.currentTimeMillis()

    private fun ShareNote.still() = copy(ask = ask?.copy(beat = 0), room = room?.copy(beat = 0))

    /** Nothing worth sending: a song that's simply played on a bit. */
    private fun same(a: ShareNote, b: ShareNote): Boolean {
        fun ShareNote.timeless() = copy(room = room?.copy(state = room.state.copy(positionMs = 0, at = 0)))
        if (a.timeless() != b.timeless()) return false
        val x = a.room?.state ?: return true
        val y = b.room?.state ?: return true
        val expected = x.positionMs + if (x.play && x.playback == Player.STATE_READY) y.at - x.at else 0
        return abs(y.positionMs - expected) < 3_000
    }

    /** Tells every open app to look (`Listening.nudge`). */
    private fun nudge() {
        val p = home
        val here = p.currentMediaItem?.mediaId?.let(::songIdOf)
        // What this device plays, if it says so anyway; else any song will do, stopped.
        val says = here != null && p.isPlaying && graph.listening.sharing.value
        val song = here ?: player().currentMediaItem?.mediaId?.let(::songIdOf) ?: asking?.someone?.songId ?: return
        val position = p.currentPosition
        graph.scope.launch { graph.listening.nudge(song, if (says) DeviceStatus.PLAY else DeviceStatus.STOP, if (says) position else 0) }
    }

    private fun closeBox() {
        val b = box ?: return
        box = null
        sent = null
        // Not this scope: it may be going.
        graph.scope.launch { b.close() }
        nudge()
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val busy = hosting || asking != null || guest != null
        if (playing) playedAt = now
        graph.live.keep(busy || (findable && cheap()))
        val every = when {
            busy -> if (graph.live.connected) CALM_MS else BUSY_MS
            findable && !graph.live.connected -> IDLE_MS
            else -> Long.MAX_VALUE
        }
        if (now - fetchedAt >= every) news.trySend(Unit)
        if (busy && System.currentTimeMillis() - beat > BEAT_MS) { beat = System.currentTimeMillis(); changed() }
        if (hosting) {
            for ((session, since) in missing.toMap()) if (now - since > GONE_MS) { missing -= session; gone(session) }
            if (box != null && volume().level != sent?.room?.state?.volume) changed()
        }
        asking?.let { if (now - it.since > ASK_MS) { stopAsking(); refused(it.someone, R.string.share_no_answer, it.someone.user) } }
        guest?.let { if (now - it.heardAt > ShareRules.QUIET_MS) { leave(); say(R.string.connect_lost_connection, it.user) } }
    }

    /** Listening costs little: on Wi-Fi, or plugged in (as in most cars). Otherwise it looks now and then. */
    private fun cheap() = inCar() || context.getSystemService(BatteryManager::class.java).isCharging ||
        !context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    private fun say(id: Int, vararg args: Any) = connect.tell(connect.str(id, *args))

    private fun heard(lists: List<Playlist>) {
        val login = settings.server.value?.takeIf { !it.guest } ?: return
        if (guest != null) return
        val posts = ShareRules.posts(lists)
        asking?.let { answered(it, posts) }
        if (guest == null) host(login.username, posts)
    }

    // --- Host --------------------------------------------------------------------------

    private var members: List<Member> = emptyList()
        set(value) {
            field = value
            share._members.value = value.filter { it.ok }
        }
    /** Members whose list has gone from the server, and since when: one listing could be an old one. */
    private val missing = mutableMapOf<String, Long>()

    private fun host(me: String, posts: List<ShareRules.Post>) {
        val now = System.currentTimeMillis()
        val asks = posts.mapNotNull { p -> p.note.ask?.let { p.owner to it } }
            .filter { (user, a) -> ShareRules.same(a.toUser, me) && !ShareRules.same(user, me) && abs(now - a.beat) < ShareRules.QUIET_MS }
        for (m in members) {
            val a = asks.find { (user, a) -> a.session == m.session && ShareRules.same(user, m.user) }?.second
            if (a == null) { missing.getOrPut(m.session) { SystemClock.elapsedRealtime() }; continue }
            missing -= m.session
            if (m.ok) carryOut(m, a.ops)
        }
        // Another of this user's devices may have answered already (see below).
        val answered = posts.filter { ShareRules.same(it.owner, me) }.mapNotNull { it.note.room }.filter { it.device != connect.deviceId }
            .flatMap { it.members }.map { it.session } + members.map { it.session }
        // For this device, or the one it's controlling: whoever's holding the remote can answer.
        val here = setOfNotNull(connect.deviceId, connect.active.value?.takeUnless { it.cast }?.id)
        val open = asks.filter { (_, a) -> a.session !in answered && a.toDevice in here }
        val waiting = share._requests.value.filter { r -> open.any { it.second.session == r.session } }.toMutableList()
        for ((user, a) in open) {
            if (waiting.any { it.session == a.session }) continue
            val mine = settings.kidLogins.value.any { !it.guest && ShareRules.same(it.username, user) }
            val kid = mine || a.kidOf != null
            val r = Sharing.Request(a.session, user, kid)
            // In the car with only the kids, there's nobody to say yes.
            if (inCar() && kid && (mine || ShareRules.same(a.kidOf, me))) { admit(r, a.device); continue }
            waiting += r
            if (inCar()) announcer.say(connect.str(R.string.share_request, user))
            if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) Notifications.joinRequest(context, r)
        }
        devices = open.associate { it.second.session to it.second.device }
        requests(waiting)
    }

    /** Which device each request is from. */
    private var devices: Map<String, String> = emptyMap()

    private fun requests(now: List<Sharing.Request>) {
        for (r in share._requests.value) if (now.none { it.session == r.session }) Notifications.clearJoinRequest(context, r.session)
        share._requests.value = now
    }

    fun answer(session: String, letIn: Boolean) {
        val r = share._requests.value.find { it.session == session } ?: return
        requests(share._requests.value - r)
        if (letIn) admit(r, devices[session].orEmpty())
        else { members = members + Member(session, r.user, devices[session].orEmpty(), r.kid, ok = false); startHosting() }
    }

    private fun admit(r: Sharing.Request, device: String) {
        stopAsking()
        // Again from the same device: their last visit ended badly.
        members = members.filterNot { it.device == device && ShareRules.same(it.user, r.user) } + Member(r.session, r.user, device, r.kid)
        startHosting()
        if (inCar()) announcer.say(connect.str(R.string.share_joined, r.user))
        say(R.string.share_joined, r.user)
        Log.i(TAG, "${if (r.kid) "a kid" else "someone"} joined")
    }

    private fun startHosting() { tick(); dirty.trySend(Unit) }

    /** They've left, or the answer they were told (no) has been read. */
    private fun gone(session: String) {
        val m = members.find { it.session == session } ?: return
        members = members - m
        if (m.ok) say(R.string.share_left, m.user)
        afterRemoval()
    }

    fun remove(session: String) {
        members = members.map { if (it.session == session) it.copy(ok = false) else it }
        afterRemoval()
    }

    private fun afterRemoval() { if (hosting) changed() else closeBox() }

    /** Whatever this device's queue was shared as is over. Guests see their list go. */
    private fun stopHosting() {
        if (!hosting) return
        members = emptyList()
        missing.clear()
        closeBox()
    }

    /** Playback has gone to another of this user's devices (Connect), which nobody here asked to join. */
    fun movedAway() = stopHosting()

    private var following: Player? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = changed()
    }

    /** The session plays through [p] now. */
    fun follow(p: Player?) {
        following?.removeListener(listener)
        following = p
        p?.addListener(listener)
        changed()
    }

    /** The volume where the music is. */
    private fun volume(): VolumeRules.Shown = player().let { p ->
        if (p === home) connectSession.volume.shown()
        else VolumeRules.Shown(p.deviceVolume, p.deviceInfo.maxVolume, stepsOnly = !p.isCommandAvailable(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS))
    }

    private fun queueOf(p: Player): List<QueueEntry> = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).toEntry() }

    private fun room(): Room {
        val p = player()
        // Read as it's needed: a queue can be thousands long.
        val queue = object : AbstractList<QueueEntry>() {
            override val size = p.mediaItemCount
            override fun get(index: Int) = p.getMediaItemAt(index).toEntry()
        }
        val (entries, index) = ShareRules.window(queue, p.currentMediaItemIndex)
        val volume = volume()
        val state = SharedState(
            entries = entries.toList(), index = index,
            positionMs = p.currentPosition.coerceAtLeast(0), at = System.currentTimeMillis(), durationMs = p.duration.coerceAtLeast(0),
            play = p.playWhenReady,
            // Buffering comes and goes with every song: not worth telling anyone.
            playback = if (p.playbackState == Player.STATE_BUFFERING) Player.STATE_READY else p.playbackState,
            repeat = p.repeatMode, shuffle = PlayerPrefs.shuffle(context),
            volume = volume.level, maxVolume = volume.max, volumeSteps = volume.stepsOnly,
        )
        // Not signed-out devices: they'd want a code checked here.
        val places = (connect.devices.value.filter { !it.guest || it.open } + listOfNotNull(connect.active.value)).distinctBy { it.id }
            .map { Place(it.id, it.name, it.kind, it.cast) }
        return Room(connect.deviceId, connect.name, connect.kind, places, connect.active.value?.id, members, state, beat)
    }

    private fun carryOut(m: Member, ops: List<NumberedOp>) {
        val todo = ops.filter { it.n > m.ack }.sortedBy { it.n }
        if (todo.isEmpty()) return
        for (o in todo) {
            try {
                apply(o.op, m)
            } catch (e: RuntimeException) {
                Log.w(TAG, "${o.op::class.simpleName} failed", e)
            }
        }
        members = members.map { if (it.session == m.session) it.copy(ack = todo.last().n) else it }
        changed()
    }

    private fun apply(op: ShareOp, m: Member) {
        val p = player()
        val current = p.currentMediaItemIndex
        fun find(key: String) = (0 until p.mediaItemCount).firstOrNull { p.getMediaItemAt(it).mediaId == key }
        fun mark(e: QueueEntry) = if (e.user) e.copy(by = m.user) else e
        if (m.kid) return applyKids(op, m)
        when (op) {
            is ShareOp.Set -> {
                if (op.entries.isEmpty()) return
                op.shuffle?.let(::shuffleFlag)
                // What they'd left in "Next in queue" keeps the name of whoever put it there.
                val names = queueOf(p).associate { it.key to it.by }
                p.setMediaItems(op.entries.take(ShareRules.MAX_SET).map { e -> (if (e.key in names) e.copy(by = names[e.key]) else mark(e)).toMediaItem(graph) }, 0, op.positionMs)
                p.prepare()
            }
            is ShareOp.Add -> {
                val queue = queueOf(p)
                val fresh = op.entries.filter { e -> queue.none { it.key == e.key } }
                val empty = queue.isEmpty()
                p.addMediaItems(ShareRules.placeAfter(queue, current, op.after), fresh.map { mark(it).toMediaItem(graph) })
                if (empty) p.prepare()
            }
            is ShareOp.Move -> {
                var after = op.after
                for (key in op.keys) {
                    val from = find(key)?.takeIf { it > current } ?: continue
                    val to = ShareRules.placeAfter(queueOf(p).filter { it.key != key }, current, after)
                    if (from != to) p.moveMediaItem(from, to)
                    after = key
                }
            }
            is ShareOp.Remove -> for (key in op.keys) find(key)?.takeIf { it != p.currentMediaItemIndex }?.let(p::removeMediaItem)
            is ShareOp.Go -> if (op.key == null) p.seekTo(current, op.positionMs) else find(op.key)?.let { p.seekTo(it, op.positionMs) }
            is ShareOp.Skip -> if (op.from == p.currentMediaItem?.mediaId) { if (op.next) p.seekToNext() else p.seekToPrevious() }
            is ShareOp.Play -> if (!op.play) p.pause() else {
                if (p.playbackState == Player.STATE_IDLE) p.prepare()
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(current, 0)
                p.play()
            }
            is ShareOp.Repeat -> p.repeatMode = op.mode
            is ShareOp.Shuffle -> if (op.on != PlayerPrefs.shuffle(context)) graph.player.toggleShuffle()
            is ShareOp.Volume -> {
                val v = volume()
                when {
                    p === home -> connectSession.volume.set(op.volume, op.step, told = sent?.room?.state?.volume ?: v.level)
                    !v.stepsOnly -> p.setDeviceVolume(op.volume.coerceIn(0, v.max), 0)
                    op.step > 0 -> p.increaseDeviceVolume(0)
                    op.step < 0 -> p.decreaseDeviceVolume(0)
                }
            }
            is ShareOp.PlayOn -> {
                val to = op.place?.let { id -> connect.devices.value.find { it.id == id && (!it.guest || it.open) } ?: return }
                connect.playOn(to)
            }
        }
    }

    /** A kid may only add songs, a few at a time and in turns, and take back their own. */
    private fun applyKids(op: ShareOp, m: Member) {
        val p = player()
        when (op) {
            is ShareOp.Add -> for (e in op.entries) {
                val queue = queueOf(p)
                val at = p.currentMediaItemIndex
                if (queue.any { it.key == e.key } || ShareRules.kidMayAdd(queue, at, m.user, e.songId) != ShareRules.KidAnswer.OK) continue
                val kids = members.filter { it.kid }.mapTo(HashSet()) { it.user.trim().lowercase() }
                val entry = e.copy(user = true, ctxIndex = -1, ctxName = null, ctxPlaylist = null, ctxArt = null, by = m.user)
                p.addMediaItem(if (queue.isEmpty()) 0 else ShareRules.kidPlace(queue, at, m.user, kids), entry.toMediaItem(graph))
                if (queue.isEmpty()) p.prepare()
            }
            is ShareOp.Remove -> for (key in op.keys) {
                val i = (0 until p.mediaItemCount).firstOrNull { p.getMediaItemAt(it).mediaId == key } ?: continue
                if (i != p.currentMediaItemIndex && ShareRules.same(p.getMediaItemAt(i).toEntry().by, m.user)) p.removeMediaItem(i)
            }
            else -> {}
        }
    }

    private fun shuffleFlag(on: Boolean) {
        if (PlayerPrefs.shuffle(context) == on) return
        PlayerPrefs.setShuffle(context, on)
        graph.player.syncShuffle(on)
        connectSession.shuffleChanged(on)
    }

    // --- Guest -------------------------------------------------------------------------

    private class Asking(val someone: Sharing.Someone, val ask: Ask) { val since = SystemClock.elapsedRealtime() }
    private var asking: Asking? = null
        set(value) { field = value; share._asking.value = value?.someone }

    fun ask(to: Sharing.Someone) {
        val login = settings.server.value?.takeIf { !it.guest } ?: return
        if (asking != null || guest != null) return
        if (!graph.status.online.value) return refused(to, R.string.common_cant_reach_server)
        share._refused.value = null
        stopHosting()
        closeBox()
        asking = Asking(to, Ask(UUID.randomUUID().toString(), connect.deviceId, to.user, to.deviceId, login.kidOf))
        beat = System.currentTimeMillis()
        tick()
        dirty.trySend(Unit)
    }

    /** Asking [who] came to nothing. */
    private fun refused(who: Sharing.Someone, id: Int, vararg args: Any) {
        if (share.shown > 0) share._refused.value = who.deviceId to connect.str(id, *args) else say(id, *args)
    }

    fun stopAsking() {
        if (asking == null) return
        asking = null
        closeBox()
    }

    private fun answered(a: Asking, posts: List<ShareRules.Post>) {
        for (p in posts) {
            val room = p.note.room?.takeIf { ShareRules.same(p.owner, a.someone.user) } ?: continue
            val m = room.members.find { it.session == a.ask.session } ?: continue
            if (m.ok) enter(a, p, room) else { stopAsking(); refused(a.someone, R.string.share_declined, p.owner) }
            return
        }
    }

    private inner class Guest(val user: String, val room: String, val ask: Ask, val limited: Boolean, val player: RemotePlayer) {
        val api = graph.client.strictFor(settings.server.value!!)
        val ops = mutableListOf<NumberedOp>()
        var seq = 0L
        var last: Room? = null
        var heardAt = SystemClock.elapsedRealtime()
        /** Their list wasn't there, last time. */
        var gone = false
        /** This device's own shuffle, put back on leaving. */
        val shuffle = PlayerPrefs.shuffle(context)
    }
    private var guest: Guest? = null

    private fun enter(a: Asking, post: ShareRules.Post, room: Room) {
        val limited = settings.server.value?.isKid == true || room.members.find { it.session == a.ask.session }?.kid == true
        val g = Guest(post.owner, post.id, a.ask, limited, RemotePlayer(graph, ::send, if (limited) RemotePlayer.LOOKING else null, ACK_MS))
        guest = g
        asking = null
        scope.launch {
            connectSession.putAway()
            if (guest !== g) return@launch
            setPlayer(g.player)
            heard(g, room)
            say(R.string.share_you_joined, g.user)
        }
    }

    private fun heard(g: Guest, room: Room?) {
        val m = room?.members?.find { it.session == g.ask.session }
        if (room == null || m == null) {
            // Twice, in case that was a slip of the server's.
            if (!g.gone) { g.gone = true; scope.launch { delay(1_500); news.trySend(Unit) }; return }
            leave(); say(R.string.share_ended, g.user); return
        }
        g.gone = false
        if (!m.ok) { leave(); say(R.string.share_removed, g.user); return }
        if (room == g.last) return
        if (room.beat != g.last?.beat || room.state != g.last?.state) g.heardAt = SystemClock.elapsedRealtime()
        g.last = room
        g.ops.removeAll { it.n <= m.ack }
        val s = room.state
        // Their clock and this one are both set by the network; if not, don't guess.
        val age = (System.currentTimeMillis() - s.at).takeIf { s.play && s.playback == Player.STATE_READY && it in 0..MAX_AGE_MS } ?: 0
        val rules = graph.kids.current
        g.player.update(ConnectMessage.State(
            ack = m.ack, version = 0, queue = if (rules == null) s.entries else s.entries.map { forKid(it, rules) },
            index = s.index, positionMs = s.positionMs + age, durationMs = s.durationMs, playWhenReady = s.play, playbackState = s.playback,
            repeat = s.repeat, shuffle = s.shuffle, volume = s.volume, maxVolume = s.maxVolume, volumeSteps = s.volumeSteps,
        ))
        // While this device's own change is on its way, what it shows is newer.
        if (g.ops.isEmpty() && PlayerPrefs.shuffle(context) != s.shuffle) { PlayerPrefs.setShuffle(context, s.shuffle); graph.player.syncShuffle(s.shuffle) }
        share._joined.value = Sharing.Joined(
            g.user, room.people.filterNot { ShareRules.same(it, m.user) }, g.limited, room.places, room.place, Place(room.device, room.name, room.kind),
        )
    }

    /** As `KidRules.song`: what plays may not be something a kid's allowed the name or cover of. */
    private fun forKid(e: QueueEntry, rules: KidRules) = if (rules.playable(e.songId)) e else {
        val title = rules.showTitle(e.songId)
        e.copy(title = if (title) e.title else KidRules.HIDDEN_TITLE, artist = if (title) e.artist else "", album = if (title) e.album else "",
            albumId = null, artistId = null, coverArt = e.coverArt.takeIf { rules.showArt(e.songId) }, ctxArt = null)
    }

    /** From [RemotePlayer], which still shows the queue as it was before this. */
    private fun send(o: RemoteOp): Long? {
        val g = guest ?: return null
        val op = ShareRules.byKey(o, queueOf(g.player), g.player.currentMediaItemIndex) ?: return null
        return op(if (op is ShareOp.Set) op.copy(shuffle = PlayerPrefs.shuffle(context)) else op)
    }

    /** Asks the host for [op]; its number, or null when this isn't in anyone's queue. */
    fun op(op: ShareOp): Long? {
        val g = guest ?: return null
        if (g.limited && op !is ShareOp.Add && op !is ShareOp.Remove) return null
        // Only the last of several levels matters; where there are just steps, every press does.
        if (op is ShareOp.Volume && g.last?.state?.volumeSteps != true) g.ops.removeAll { it.op is ShareOp.Volume }
        g.ops += NumberedOp(++g.seq, op)
        dirty.trySend(Unit)
        return g.seq
    }

    /** Back to this device's own queue, or everyone out of it. */
    fun leave() {
        val g = guest
        if (g == null) { stopHosting(); return }
        guest = null
        share._joined.value = null
        closeBox()
        g.player.detach()
        setPlayer(home)
        if (PlayerPrefs.shuffle(context) != g.shuffle) { PlayerPrefs.setShuffle(context, g.shuffle); graph.player.syncShuffle(g.shuffle) }
    }

    /** Music is about to play on this device for another reason: it isn't anyone's guest any more. */
    fun playsHere() { if (guest != null) leave() }

    companion object {
        const val TAG = "SeidrShare"
        /** Several changes often come together. */
        private const val GATHER_MS = 250L
        private const val TICK_MS = 3_000L
        /** How often to look: while nudges arrive, while they don't, and while it's only in case someone asks. */
        private const val CALM_MS = 20_000L
        private const val BUSY_MS = 4_000L
        private const val IDLE_MS = 45_000L
        private const val BEAT_MS = 60_000L
        private const val RETRY_MS = 2_000L
        private const val GONE_MS = 6_000L
        private const val ASK_MS = 2 * 60_000L
        private const val ACK_MS = 15_000L
        private const val MAX_AGE_MS = 10 * 60_000L
    }
}
