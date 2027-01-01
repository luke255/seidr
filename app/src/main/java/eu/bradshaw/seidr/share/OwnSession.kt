package eu.bradshaw.seidr.share

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.connect.ConnectMessage
import eu.bradshaw.seidr.connect.ConnectSession
import eu.bradshaw.seidr.connect.Peer
import eu.bradshaw.seidr.connect.RemoteOp
import eu.bradshaw.seidr.connect.RemotePlayer
import eu.bradshaw.seidr.data.ListeningRules
import eu.bradshaw.seidr.playback.PlayerPrefs
import eu.bradshaw.seidr.playback.QueueEntry
import eu.bradshaw.seidr.playback.QueueStore
import eu.bradshaw.seidr.playback.SavedQueue
import eu.bradshaw.seidr.playback.toEntry
import eu.bradshaw.seidr.playback.toMediaItem
import eu.bradshaw.seidr.ui.isTv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.abs

/**
 * One queue per person, inside PlaybackService (the rules, and what goes between devices:
 * `OwnRules.kt`). A device either answers for the queue, which plays here or on a speaker
 * it looks after, or follows the one that does: a [RemotePlayer] stands in for its own
 * player, as under Connect, while its own queue waits, paused.
 *
 * Following is for a device someone's looking at. One that's put away only stops
 * playing when the music's started elsewhere, and looks again when it's next opened.
 *
 * Music this device sent over Connect is the receiver's to answer for, if it knows how
 * ([ConnectSession.sentOn]). Someone else's queue, joined, is nobody's business here.
 *
 * Everything runs on the main thread except talking to the server.
 */
@OptIn(UnstableApi::class)
class OwnSession(
    private val context: Context,
    private val graph: Graph,
    /** This device's own player. */
    private val home: Player,
    private val connectSession: ConnectSession,
    private val shareSession: ShareSession,
    /** What the session plays through now. */
    private val player: () -> Player,
    private val setPlayer: (Player) -> Unit,
    /** Android Auto is connected. */
    private val inCar: () -> Boolean,
    /** Songs this device may not send (kids' rules, clean mode, Bad: Songs). */
    private val blocked: (String) -> Boolean,
) {
    private val own = graph.own
    private val connect = graph.connect
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    private val tv = isTv(context)

    /** Whose queue it is. Not the guest account's, which is whoever's visiting, nor one anyone may join (Home Assistant's, on several TVs at once). */
    private val login get() = graph.login?.takeIf { !it.guest && graph.guest.value?.open != true && graph.settings.oneQueue.value }

    private val onScreen get() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    private val lifecycle = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_START) { awayAt = null; scope.launch { evaluate(); news.trySend(Unit) } }
        if (event == Lifecycle.Event.ON_STOP) awayAt = SystemClock.elapsedRealtime()
    }
    private var awayAt: Long? = null

    fun start() {
        own.session = this
        recall()
        home.addListener(listener)
        follow(player())
        ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycle)
        connectSession.volume.listen { if (watched()) changed() }
        scope.launch { graph.library.allPlaylists.collect { if (it != null) heard(it) } }
        scope.launch { for (n in news) { delay(GATHER_MS); refresh() } }
        scope.launch { for (d in dirty) { delay(GATHER_MS); write() } }
        scope.launch { graph.settings.oneQueue.drop(1).collect { if (!it) step(aside = true); evaluate(); changed() } }
        scope.launch { graph.accounts.asking.drop(1).collect { evaluate() } }
        scope.launch { graph.share.joined.drop(1).collect { evaluate(); changed() } }
        scope.launch { graph.status.online.drop(1).collect { if (it) { news.trySend(Unit); changed() } } }
        scope.launch { while (true) { tick(); delay(TICK_MS) } }
    }

    fun close() {
        step(aside = true)
        farewell()
        graph.live.keep(this, false)
        own.session = null
        following0?.removeListener(listener)
        home.removeListener(listener)
        ProcessLifecycleOwner.get().lifecycle.removeObserver(lifecycle)
        scope.cancel()
    }

    /** Another account's coming in, or a guest's music: this one's queue is left where it is. */
    fun leaveAccount() {
        step(aside = true)
        farewell()
        notes = emptyMap()
        lists = emptyMap()
        listed = false
        chosen = 0
        copied = false
        outranked = false
        acks.clear()
        own._earlier.value = false
        graph.live.keep(this, false)
    }

    /** The account now in use has its queue back. */
    fun arrive() { recall(); changed(); news.trySend(Unit) }

    /** The last word on what was playing, for whichever device is picked up next. */
    private fun farewell() {
        val b = box ?: return
        val last = note(playing = false)
        box = null
        sent = null
        // Not this scope: it may be going.
        graph.scope.launch(Dispatchers.IO) { if (last != null) runCatching { b.put(OwnRules.encode(last), news = true) } else b.close() }
    }

    /** The music someone sent here is over: its queue goes back with them, if it goes anywhere. */
    fun guestLeaves() {
        val b = box
        box = null
        sent = null
        chosen = 0
        outranked = false
        notes = emptyMap()
        if (b != null) graph.scope.launch(Dispatchers.IO) { b.close() }
    }

    // --- When this device's queue was last chosen ----------------------------------------

    /** By this device's clock; 0: never. */
    private var chosen = 0L
    /** The queue here came from another device, and hasn't been played since: that one's note still says it best. */
    private var copied = false

    private fun key() = graph.settings.active.value?.key
    private fun recall() {
        val k = key()
        chosen = k?.let { prefs.getLong("chosen/$it", 0) } ?: 0
        copied = k?.let { prefs.getBoolean("copied/$it", false) } ?: false
        own._earlier.value = k != null && earlierStore(k).load() != null
    }
    private fun remember() { val k = key() ?: return; prefs.edit { putLong("chosen/$k", chosen); putBoolean("copied/$k", copied) } }

    /** Play was pressed here, or something picked: from now on this is the queue. */
    fun chose() {
        // Clocks differ a little: later than anything it's known to come after.
        chosen = maxOf(System.currentTimeMillis(), chosen + 1, (notes.values.maxOfOrNull { it.hold?.chosen ?: 0 } ?: 0) + 1)
        copied = false
        outranked = false
        remember()
        evaluate()
        changed(urgent = true)
    }

    /**
     * Something else is about to play here. While music's playing the player doesn't start, so [listener] won't say it was
     * chosen, and a device that started just before, which hasn't been heard of yet, would win.
     */
    fun picked() { if (holder()?.playWhenReady == true) chose() }

    private var following0: Player? = null

    /** The session plays through [p] now. */
    fun follow(p: Player?) {
        if (following0 !== home) following0?.removeListener(listener)
        following0 = p
        if (p != null && p !== home) p.addListener(listener)
        changed()
    }

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val p = holder() ?: return
            if (playWhenReady && p.playWhenReady) {
                catchUp()
                chose()
            } else if (!playWhenReady && !p.playWhenReady) pausedAt = System.currentTimeMillis()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) { if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) changed() }

        override fun onEvents(player: Player, events: Player.Events) = changed()
    }

    private var pausedAt = 0L

    /** The player whose queue this device answers for; null while that's another device's to do. */
    private fun holder(): Player? = when {
        login == null || following != null || shareSession.inAnothers || connectSession.sentOn -> null
        else -> player()
    }

    /** Something's about to play here, which the player doesn't know yet. */
    private var aboutTo = -ABOUT_MS

    private val playing get() = SystemClock.elapsedRealtime() - aboutTo < ABOUT_MS || holder()?.let { it.playWhenReady && it.mediaItemCount > 0 && it.playbackState != Player.STATE_ENDED } == true

    // --- What the others say --------------------------------------------------------------

    /** The other devices' notes, by device: the newest of what the server and they themselves have said. */
    private var notes: Map<String, OwnNote> = emptyMap()
    private val heardDirectlyAt = mutableMapOf<String, Long>()
    /** This device's own lists on the server, by id. */
    private var lists: Map<String, OwnNote> = emptyMap()
    private var listed = false

    private val news = Channel<Unit>(Channel.CONFLATED)
    private val dirty = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var wanted = false
    private var fetchedAt = 0L

    /** From any thread. */
    fun nudged(): Boolean = wanted.also { if (it) news.trySend(Unit) }

    private suspend fun refresh() {
        if (!graph.status.online.value || login == null) return
        fetchedAt = SystemClock.elapsedRealtime()
        try {
            withContext(Dispatchers.IO) { graph.library.fetchAllPlaylists() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "couldn't look: $e")
        }
    }

    private fun heard(all: List<eu.bradshaw.seidr.data.api.Playlist>) {
        val me = login?.username ?: return
        fetchedAt = SystemClock.elapsedRealtime()
        val (mine, others) = OwnRules.notes(all, me).partition { it.second.device == connect.deviceId }
        lists = mine.toMap()
        listed = true
        val now = SystemClock.elapsedRealtime()
        val fresh = others.map { it.second }.groupBy { it.device }.mapValues { (_, of) -> of.maxBy { it.rev } }
        // One that spoke for itself just now may be ahead of the server.
        val direct = notes.filter { (id, n) -> now - (heardDirectlyAt[id] ?: -DIRECT_MS) < DIRECT_MS && n.rev > (fresh[id]?.rev ?: 0) }
        notes = fresh + direct
        evaluate()
        if (mine.size > 1 || (mine.isNotEmpty() && box == null)) changed()
    }

    /** Over the Wi-Fi, from the device itself. */
    fun heardDirectly(note: OwnNote) {
        if (login == null || note.v != OwnRules.VERSION || note.device == connect.deviceId || note.rev <= (notes[note.device]?.rev ?: 0)) return
        heardDirectlyAt[note.device] = SystemClock.elapsedRealtime()
        notes = notes + (note.device to note)
        evaluate()
    }

    /** Devices showing this one's queue. */
    private fun watchers(): List<OwnNote> {
        val now = System.currentTimeMillis()
        return notes.values.filter { n -> n.ask?.let { it.to == connect.deviceId && abs(now - it.beat) < OwnRules.WATCHED_MS } == true }
    }
    private fun watched() = watchers().isNotEmpty()

    // --- Who answers for it -----------------------------------------------------------------

    /** Another device's queue is the one that counts, so this one's isn't offered. */
    private var outranked = false
    private var givingWay = false

    private fun where(): OwnRules.Where = when {
        // Playing for someone else's phone, or asking who's there: nobody here to show it to.
        graph.receiving || graph.accounts.asking.value != null || graph.settings.server.value == null -> OwnRules.Where.AWAY
        inCar() -> OwnRules.Where.CAR
        onScreen -> OwnRules.Where.SCREEN
        // A glance at something else, or a sleep timer to see to. Not on a TV: its volume buttons would go on working the other device's.
        following != null && !tv && (graph.sleep.mode.value != null || awayAt.let { it == null || SystemClock.elapsedRealtime() - it < LINGER_MS }) -> OwnRules.Where.SCREEN
        else -> OwnRules.Where.AWAY
    }

    /** Android Auto's connected: from here on, play means in the car. */
    fun arrivedInCar() { evaluate(); news.trySend(Unit) }

    private fun evaluate() {
        if (givingWay || connectSession.moving) return
        if (login == null) { step(aside = true); return }
        if (shareSession.inAnothers) return
        // In the car, what's pressed is for the car: what it sent elsewhere carries on there, unless it's played here.
        if (connectSession.sentOn && !(inCar() && connectSession.letGoQuietly())) return
        // Someone's sending their queue here, and it isn't in yet: the last device's is meant to go on here, not win.
        if (graph.receiving && chosen == 0L) return
        val now = System.currentTimeMillis()
        val sentHere = graph.receiving || connectSession.sentHere
        val rivals = OwnRules.rivals(chosen, sentHere, notes.values)
        val v = OwnRules.decide(OwnRules.Mine(connect.deviceId, chosen, playing, where()), rivals, now)
        val was = outranked
        outranked = v != OwnRules.Verdict.Lead
        if (outranked != was) changed()
        if (v == OwnRules.Verdict.Lead) { step(aside = true); carryOut(); return }
        val winner = OwnRules.best(rivals, now)
        // It was paused here while that one played on: when that stops too, it's still the later of the two.
        winner?.hold?.let { if (chosen > it.chosen) { chosen = it.chosen - 1; remember() } }
        // A paused queue here needn't go anywhere, unless it's on a speaker, or is the music someone sent.
        if (following == null && (playing || player() !== home || sentHere)) { winner?.let(::giveWay); return }
        when (v) {
            is OwnRules.Verdict.Follow -> if (following?.device == v.note.device) update(v.note) else show(v.note)
            is OwnRules.Verdict.Copy -> { step(aside = true); copy(v.note) }
            else -> step(aside = true)
        }
    }

    /** The music's been started on [to]: it stops here. */
    private fun giveWay(to: OwnNote) {
        Log.i(TAG, "the music's on ${to.name} now")
        givingWay = true
        val members = graph.share.members.value
        shareSession.moveTo(to.device.takeIf { OwnRules.took(members, to.hold!!) })
        scope.launch {
            try {
                connectSession.endMine(null)
                if (graph.receiving) connectSession.endGuest(null) else connectSession.putAway()
            } finally {
                givingWay = false
            }
            evaluate()
        }
    }

    // --- Following ------------------------------------------------------------------------

    private inner class Following(val device: String, val name: String) {
        val session = UUID.randomUUID().toString()
        val player = RemotePlayer(graph, ::send, ackTimeoutMs = ACK_MS)
        val ops = mutableListOf<NumberedOp>()
        var seq = 0L
        var last: OwnNote? = null
        var answered = false
        /** This device's own shuffle, put back afterwards. */
        val shuffle = PlayerPrefs.shuffle(context)
    }
    private var following: Following? = null
        set(value) { field = value; own._following.value = value != null }
    val isFollowing get() = following != null
    /** The other people in the queue this device shows. */
    val members: List<Member> get() = following?.last?.hold?.members.orEmpty()

    private fun peer(n: OwnNote) = n.hold?.through ?: Peer(n.device, n.name, emptyList(), 0, n.kind)

    private fun show(n: OwnNote) {
        step(aside = true)
        val g = Following(n.device, n.name)
        following = g
        Log.i(TAG, "showing what's on ${n.name}")
        update(n)
        setPlayer(g.player)
        changed()
    }

    private fun update(n: OwnNote) {
        val g = following ?: return
        val h = n.hold ?: return
        connect._active.value.let { if (it != peer(n)) connect._active.value = peer(n) }
        if (g.last?.rev == n.rev) return
        val old = g.last?.hold?.state?.entries
        g.last = n
        val ack = h.acks[g.session] ?: 0
        if (g.ops.removeAll { it.n <= ack }) changed()
        val s = h.state
        g.player.update(ConnectMessage.State(
            ack = ack, version = 0, queue = s.entries.takeIf { it != old }, index = s.index, positionMs = h.positionAt(System.currentTimeMillis()),
            durationMs = s.durationMs, playWhenReady = s.play, playbackState = s.playback, repeat = s.repeat, shuffle = s.shuffle,
            volume = s.volume, maxVolume = s.maxVolume, volumeSteps = s.volumeSteps,
        ))
        // While this device's own change is on its way, what it shows is newer.
        if (g.ops.isEmpty()) shuffleFlag(s.shuffle)
    }

    private fun shuffleFlag(on: Boolean) {
        if (PlayerPrefs.shuffle(context) == on) return
        PlayerPrefs.setShuffle(context, on)
        graph.player.syncShuffle(on)
    }

    /** Back to this device's own player. [aside]: its own queue is as it was, shuffle and all. */
    fun step(aside: Boolean) {
        val g = following ?: return
        following = null
        own._question.value = null
        g.player.detach()
        connect._active.value = null
        setPlayer(home)
        if (aside) shuffleFlag(g.shuffle)
        changed()
    }

    /** From [RemotePlayer], which still shows the queue as it was before this. */
    private fun send(o: RemoteOp): Long? {
        val g = following ?: return null
        val p = g.player
        val op = ShareRules.byKey(o, (0 until p.mediaItemCount).map { p.getMediaItemAt(it).toEntry() }, p.currentMediaItemIndex, OwnRules.MAX_SET) ?: return null
        // Whoever sends a song checks it's allowed.
        return op(when (op) {
            is ShareOp.Set -> op.copy(entries = op.entries.filterNot { blocked(it.songId) }, shuffle = PlayerPrefs.shuffle(context)).also { if (it.entries.isEmpty()) return null }
            is ShareOp.Add -> op.copy(entries = op.entries.filterNot { blocked(it.songId) }).also { if (it.entries.isEmpty()) return null }
            else -> op
        })
    }

    /** Asks the device playing for [op]; its number, or null when this one isn't showing another's queue. */
    fun op(op: ShareOp): Long? {
        val g = following ?: return null
        if (op is ShareOp.Volume && g.last?.hold?.state?.volumeSteps != true) g.ops.removeAll { it.op is ShareOp.Volume }
        val n = ++g.seq
        g.ops += NumberedOp(n, op)
        changed(urgent = true)
        if (op is ShareOp.Play && op.play) scope.launch {
            delay(UNHEARD_MS)
            // It was paused there, and may have gone to sleep since: better here than nowhere.
            if (following === g && g.ops.any { it.n == n } && g.last?.hold?.playing(System.currentTimeMillis()) != true) {
                Log.i(TAG, "${g.name} isn't answering")
                connect.tell(connect.str(R.string.own_no_answer, g.name))
                take()
                home.play()
            }
        }
        return n
    }

    /**
     * The queue this device shows comes here, paused, with whoever's in it; whether it was
     * playing. The other device stops when it hears. Null if it wasn't showing one.
     */
    fun take(company: Boolean = true): Boolean? {
        val g = following ?: return null
        val p = g.player
        val entries = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).toEntry() }
        val index = p.currentMediaItemIndex
        val position = p.currentPosition
        val was = p.playWhenReady
        val with = members
        val shuffle = PlayerPrefs.shuffle(context)
        val repeat = p.repeatMode
        if (was) aboutTo = SystemClock.elapsedRealtime()
        step(aside = false)
        load(entries, index, position, repeat, shuffle)
        chose()
        if (company) shareSession.adopt(with)
        return was
    }

    // --- The prompt ------------------------------------------------------------------------

    /** The device to ask about before something new plays; null if there's nothing to ask. */
    fun asksAbout(): String? = following?.takeIf { !it.answered }?.let { it.last?.let(::peer)?.name ?: it.name }

    fun answered(here: Boolean) {
        val g = following ?: return
        if (!here) { g.answered = true; return }
        val with = members
        // What's about to play replaces the queue here.
        aboutTo = SystemClock.elapsedRealtime()
        keepEarlier(emptyList())
        step(aside = true)
        chose()
        shareSession.adopt(with)
    }

    // --- This device's queue ------------------------------------------------------------------

    private fun queueOf(p: Player): List<QueueEntry> = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).toEntry() }

    private fun load(entries: List<QueueEntry>, index: Int, positionMs: Long, repeat: Int, shuffle: Boolean) {
        if (entries.isEmpty()) return
        keepEarlier(entries)
        home.setMediaItems(entries.map { it.toMediaItem(graph) }, index.coerceIn(entries.indices), positionMs.coerceAtLeast(0))
        home.repeatMode = repeat
        shuffleFlag(shuffle)
    }

    /** [entries] are about to be this device's queue: the account's own, sent here. */
    fun replacing(entries: List<QueueEntry>) = keepEarlier(entries)

    /** What was last copied here: from where, its [OwnNote.rev], and what it said. */
    private var copy: OwnNote? = null

    private fun copy(n: OwnNote) {
        val h = n.hold ?: return
        if (copy?.device == n.device && copy?.rev == n.rev) return
        copy = n
        val s = h.state
        val at = h.positionAt(System.currentTimeMillis())
        if (queueOf(home).map { it.key } == s.entries.map { it.key }) home.seekTo(s.index, at)
        else load(s.entries, s.index, at, s.repeat, s.shuffle)
        chosen = h.chosen
        copied = true
        remember()
        changed()
    }

    /** Played here, from a copy of what's been playing elsewhere all along: on from where that is by now. */
    private fun catchUp() {
        val h = copy?.hold?.takeIf { copied } ?: return
        copy = null
        val now = System.currentTimeMillis()
        if (h.playing(now) && home.currentMediaItem?.mediaId == h.state.entries.getOrNull(h.state.index)?.key) home.seekTo(home.currentMediaItemIndex, h.positionAt(now))
    }

    private fun earlierStore(key: String) = QueueStore(context, "$key-earlier")

    /** This device's queue is about to be replaced by [entries], from another: it's kept, if it's another queue altogether. */
    private fun keepEarlier(entries: List<QueueEntry>) {
        val k = key() ?: return
        val now = queueOf(home)
        val current = home.currentMediaItem?.mediaId
        if (now.isEmpty() || copied || entries.any { it.key == current }) return
        val was = SavedQueue(now, home.currentMediaItemIndex, home.currentPosition.coerceAtLeast(0), following?.shuffle ?: PlayerPrefs.shuffle(context), home.repeatMode)
        own._earlier.value = true
        graph.scope.launch(Dispatchers.IO) { earlierStore(k).save(was) }
    }

    /** The queue this device had before it took another's. The one it has now takes its place. */
    fun playEarlier() {
        val k = key() ?: return
        scope.launch {
            val q = withContext(Dispatchers.IO) { earlierStore(k).load() }
            if (q == null || q.entries.isEmpty() || key() != k) { own._earlier.value = false; return@launch }
            if (connectSession.sentOn || shareSession.inAnothers) return@launch
            val with = members
            val shown = following?.player ?: player()
            val now = SavedQueue(queueOf(shown), shown.currentMediaItemIndex, shown.currentPosition.coerceAtLeast(0), PlayerPrefs.shuffle(context), shown.repeatMode)
            step(aside = true)
            if (player() !== home) connectSession.putAway()
            home.setMediaItems(q.entries.map { it.toMediaItem(graph) }, q.index.coerceIn(q.entries.indices), q.positionMs)
            home.repeatMode = q.repeat
            shuffleFlag(q.shuffle)
            copied = false
            aboutTo = SystemClock.elapsedRealtime()
            home.prepare()
            home.play()
            chose()
            shareSession.adopt(with)
            own._earlier.value = now.entries.isNotEmpty()
            withContext(Dispatchers.IO) { earlierStore(k).run { if (now.entries.isEmpty()) clear() else save(now) } }
        }
    }

    // --- Carrying out what the others ask ------------------------------------------------------

    /** The last op done, by session. */
    private val acks = LinkedHashMap<String, Long>()

    private fun carryOut() {
        for (n in watchers()) {
            val a = n.ask ?: continue
            val todo = a.ops.filter { it.n > (acks[a.session] ?: 0) }.sortedBy { it.n }
            if (todo.isEmpty()) continue
            // First: what it does comes back round to here.
            acks[a.session] = todo.last().n
            while (acks.size > MAX_ACKS) acks.remove(acks.keys.first())
            for (o in todo) try {
                shareSession.carryOutOwn(o.op, sent?.hold?.state?.volume)
            } catch (e: RuntimeException) {
                Log.w(TAG, "${o.op::class.simpleName} failed", e)
            }
            changed(urgent = true)
        }
    }

    // --- This device's note ---------------------------------------------------------------------

    private var box: ShareBox? = null
    private var sent: OwnNote? = null
    private var rev = 0L
    private var beat = System.currentTimeMillis()
    /** Worth telling devices on the Wi-Fi straight away. */
    private var urgent = false

    private fun changed(urgent: Boolean = false) { if (urgent) this.urgent = true; dirty.trySend(Unit) }

    /** [playing] false: this device is done with it, so it's only where they left off. */
    private fun note(playing: Boolean? = null): OwnNote? {
        rev = maxOf(rev + 1, System.currentTimeMillis())
        fun said(hold: Hold? = null, ask: OwnAsk? = null) = OwnNote(connect.deviceId, connect.name, connect.kind, rev, hold, ask)
        following?.let { g -> return said(ask = OwnAsk(g.device, g.session, g.ops.toList(), beat)) }
        val p = holder() ?: return null
        if (outranked || copied || chosen == 0L || p.mediaItemCount == 0) return null
        val queue = object : AbstractList<QueueEntry>() {
            override val size = p.mediaItemCount
            override fun get(index: Int) = p.getMediaItemAt(index).toEntry()
        }
        val (entries, index) = ShareRules.window(queue, p.currentMediaItemIndex, OwnRules.BEFORE, OwnRules.AFTER)
        val volume = shareSession.volume()
        val now = System.currentTimeMillis()
        val play = playing ?: (p.playWhenReady && p.playbackState != Player.STATE_ENDED)
        val duration = p.duration.takeIf { it > 0 } ?: ((p.currentMediaItem?.toEntry()?.duration ?: 0) * 1000L)
        val state = SharedState(
            entries = entries.toList(), index = index, positionMs = p.currentPosition.coerceAtLeast(0), at = now, durationMs = duration, play = play,
            playback = when (p.playbackState) {
                // Buffering comes and goes, and a queue that's only been put back is as good as ready.
                Player.STATE_BUFFERING, Player.STATE_IDLE -> Player.STATE_READY
                else -> p.playbackState
            },
            repeat = p.repeatMode, shuffle = PlayerPrefs.shuffle(context),
            volume = volume.level, maxVolume = volume.max, volumeSteps = volume.stepsOnly,
        )
        return said(hold = Hold(
            chosen, state, OwnRules.until(play, if (playing == false) 0 else pausedAt, now, state.positionMs, duration),
            through = connect.active.value?.copy(hosts = emptyList(), port = 0), members = graph.share.members.value, acks = acks.toMap(),
        ))
    }

    /** Nothing worth sending: a song that's simply played on a bit, or a volume nobody's looking at. */
    private fun same(a: OwnNote, b: OwnNote): Boolean {
        val loud = watched()
        fun OwnNote.plain() = copy(rev = 0, hold = hold?.let { h ->
            h.copy(until = 0, state = h.state.copy(positionMs = 0, at = 0, volume = if (loud) h.state.volume else 0))
        })
        if (a.plain() != b.plain()) return false
        val x = a.hold ?: return true
        return abs(b.hold!!.state.positionMs - x.positionAt(b.hold.state.at)) < 3_000
    }

    private suspend fun write() {
        // The music's on its way somewhere: what's true in a moment is all that matters.
        while (givingWay || connectSession.moving) delay(GATHER_MS)
        val login = login
        val note = if (login == null) null else note()
        if (note == null) {
            val b = box
            box = null
            sent = null
            val left = lists.keys.toList()
            lists = emptyMap()
            val l = graph.login
            if (graph.status.online.value) withContext(Dispatchers.IO) {
                if (b != null) b.close()
                // Left by an earlier run.
                else if (l != null) for (id in left) ShareBox(graph.client.strictFor(l), public = false, id = id).close()
            }
            return
        }
        val was = sent
        val straight = urgent
        urgent = false
        // Two may have been made, or an earlier run's is still there.
        val spare = lists.keys.toList().let { all -> box?.list?.let { all - it } ?: all.drop(1) }
        if (was != null && same(was, note) && spare.isEmpty()) return
        if (straight) connect.tellMine(ConnectMessage.Own(note), note.ask?.to)
        // It's told once it can be. Until the listing's been seen, there may be a list here already.
        if (!graph.status.online.value || !listed) return
        val api = graph.client.strictFor(login!!)
        val b = box ?: ShareBox(api, public = false, id = lists.keys.firstOrNull()).also { box = it }
        try {
            // Only a sign of life is no news.
            val news = was == null || !same(was.copy(ask = was.ask?.copy(beat = 0)), note.copy(ask = note.ask?.copy(beat = 0)))
            withContext(Dispatchers.IO) {
                b.put(OwnRules.encode(note), news)
                for (id in spare) ShareBox(api, public = false, id = id).close()
            }
            if (spare.isNotEmpty()) lists = lists - spare.toSet()
            if (box === b) sent = note
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "couldn't write: $e")
            delay(RETRY_MS)
            changed()
        }
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val following = following != null
        val watched = watched()
        // Played lately enough to be controlled from elsewhere.
        val live = holder() != null && chosen > 0 && !outranked && !copied && (playing || System.currentTimeMillis() - pausedAt < ListeningRules.PAUSED_MS)
        val was = wanted
        wanted = login != null && (following || live || inCar() || onScreen)
        // Whatever was said up to now went by unheard.
        if (wanted && !was) news.trySend(Unit)
        graph.live.keep(this, login != null && (following || inCar() || (live && (watched || shareSession.cheap()))))
        val every = when {
            login == null -> Long.MAX_VALUE
            following || (live && watched) -> if (graph.live.connected) CALM_MS else BUSY_MS
            (live || inCar()) && !graph.live.connected -> IDLE_MS
            else -> Long.MAX_VALUE
        }
        if (now - fetchedAt >= every) news.trySend(Unit)
        if (following && System.currentTimeMillis() - beat > BEAT_MS) { beat = System.currentTimeMillis(); changed() }
        evaluate()
    }

    private companion object {
        const val TAG = "SeidrOwn"
        const val GATHER_MS = 200L
        const val TICK_MS = 3_000L
        /** How often to look: while nudges arrive, while they don't, and while it's only in case. */
        const val CALM_MS = 20_000L
        const val BUSY_MS = 4_000L
        const val IDLE_MS = 45_000L
        const val BEAT_MS = 60_000L
        const val RETRY_MS = 3_000L
        /** A phone on mobile data may only look every [IDLE_MS]. */
        const val ACK_MS = 50_000L
        /** Play pressed, for music that's paused elsewhere, and nothing heard. */
        const val UNHEARD_MS = 12_000L
        /** Off screen for this long, the other device's music is no longer shown (or in this one's notification). */
        const val LINGER_MS = 2 * 60_000L
        /** A note that came straight over stands for this long against a listing without it. */
        const val DIRECT_MS = 10_000L
        const val ABOUT_MS = 3_000L
        const val MAX_ACKS = 8
    }
}
