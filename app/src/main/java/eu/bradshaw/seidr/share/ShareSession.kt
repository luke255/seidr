package eu.bradshaw.seidr.share

import androidx.lifecycle.LifecycleEventObserver
import android.bluetooth.BluetoothSocket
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
import eu.bradshaw.seidr.connect.ConnectChannel
import eu.bradshaw.seidr.connect.ConnectMessage
import eu.bradshaw.seidr.connect.ConnectSession
import eu.bradshaw.seidr.connect.RemoteOp
import eu.bradshaw.seidr.connect.RemotePlayer
import eu.bradshaw.seidr.connect.VolumeRules
import eu.bradshaw.seidr.data.DeviceStatus
import eu.bradshaw.seidr.data.KidRules
import eu.bradshaw.seidr.data.ListeningRules
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.playback.NowPlaying
import eu.bradshaw.seidr.playback.PlayerPrefs
import eu.bradshaw.seidr.playback.QueueEntry
import eu.bradshaw.seidr.playback.apart
import eu.bradshaw.seidr.playback.repeatMode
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Base64
import java.util.UUID
import kotlin.math.abs

/**
 * Shared queues inside PlaybackService (what goes between devices: `ShareRules.kt`).
 * A device is one of two things at a time:
 *
 * - **Host**: others are in its queue, which plays here (or on a Cast speaker), for the
 *   login in use or the one that came with the music. It carries out what they ask
 *   ([ShareOp]). When the music goes to another Seiðr, that one's the host and they go
 *   with it ([moveTo], [adopt]); this one shows who's there, and can answer ([mirror]).
 * - **Guest**: in someone else's. A [RemotePlayer] stands in for this device's own
 *   player, as under Connect, and its queue waits, paused, until they leave.
 *
 * Notes go by the server, and straight over when the two can reach each other ([Line]):
 * on the same Wi-Fi, or near enough for Bluetooth ([Nearby]), which needs no signal and is
 * also how someone asks to join without one.
 *
 * Everything runs on the main thread except talking to the server and the lines.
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
    /** Android Auto has a controller on the session. */
    private val inCar: () -> Boolean,
    /** Android Auto is connected, whatever its controllers do: this device joins nobody's queue meanwhile ([Seat]). */
    carConnected: () -> Boolean,
) {
    private val share = graph.share
    private val connect = graph.connect
    private val settings = graph.settings
    /** Whose queue plays here. The guest account doesn't share. */
    private val login get() = graph.login?.takeIf { !it.guest }
    /** This device's queue plays here, or on a speaker that can't look after it; not on another Seiðr. */
    private val runsHere get() = connect.active.value?.cast != false && graph.own.session?.isFollowing != true
    /** In someone else's queue, or on the way in. */
    internal val inAnothers get() = guest != null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val announcer by lazy { Announcer(context) }
    private val near = Nearby(context, scope)
    private val startedAt = SystemClock.elapsedRealtime()

    fun start() {
        share.session = this
        connectSession.volume.listen(::changed)
        follow(player())
        scope.launch { graph.library.allPlaylists.collect { if (it != null) heard(it) } }
        scope.launch { for (n in news) { delay(GATHER_MS); refresh() } }
        scope.launch { for (d in dirty) { delay(if (lines.isEmpty()) GATHER_MS else SOON_MS); sayDirectly(); unwritten.trySend(Unit) } }
        scope.launch {
            for (u in unwritten) {
                // Everyone has it already: the server's copy needn't keep up with every change.
                val since = SystemClock.elapsedRealtime()
                while (everyoneHeard() && SystemClock.elapsedRealtime() - since < LAZY_MS) delay(GATHER_MS)
                write()
            }
        }
        scope.launch { connect.active.collect { changed() } }
        scope.launch { graph.listening.sharing.drop(1).collect { if (!it) goPrivate() } }
        scope.launch { while (true) { delay(TICK_MS); tick() } }
        // Back in touch with the server: it hears what's happened meanwhile.
        scope.launch { graph.status.online.collect { if (it) { changed(); if (untidy && box == null) { untidy = false; sweep() } } } }
        scope.launch { share.looking.map { (all, hard) -> if (all > 0) hard > 0 else null }.distinctUntilChanged().collectLatest { if (it != null) look(it) else share._near.value = emptyList() } }
        ProcessLifecycleOwner.get().lifecycle.addObserver(leaving)
        sweep()
    }

    /** Whoever asked while the app was on screen, and hasn't had an answer, is asked about in a notification instead. */
    private val leaving = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP) share._requests.value.forEach { Notifications.joinRequest(context, it) }
    }

    private var sweeping: Job? = null
    /** A list may have been left on the server, for want of a signal to clear it up. */
    @Volatile private var untidy = false

    /** An account is in use here: what an earlier run left on the server goes, before anything new is made. */
    fun sweep() {
        val login = login ?: return
        sweeping = graph.scope.launch {
            val api = graph.client.strictFor(login)
            val blank = runCatching { ShareBox.sweep(api, login.username, connect.deviceId) { id -> share.moved.any { it.list == id } } }.onFailure { untidy = true }.getOrNull()
            // Not part of [sweeping]: nothing waits for this.
            if (!blank.isNullOrEmpty()) graph.scope.launch {
                delay(ShareBox.JUST_MADE_MS)
                if (this@ShareSession.login == login) runCatching { ShareBox.sweepBlank(api, login.username, blank) }
            }
        }
    }

    /** The service is going, or another account's coming in. */
    fun close() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(leaving)
        knocks.clear()
        near.close()
        leave()
        stopAsking()
        requests(emptyList())
        graph.live.keep(this, false)
        share.session = null
        follow(null)
        scope.cancel()
        announcer.close()
    }

    /** As [close], but for the next account. */
    fun leaveAccount() {
        knocks.clear()
        near.close()
        leave()
        stopAsking()
        spots.clear()
        share._near.value = emptyList()
        tag = null
        cleaned = false
        requests(emptyList())
        missing.clear()
        graph.live.keep(this, false)
    }

    // --- The server ------------------------------------------------------------------

    private val news = Channel<Unit>(Channel.CONFLATED)
    private val dirty = Channel<Unit>(Channel.CONFLATED)
    private val unwritten = Channel<Unit>(Channel.CONFLATED)
    private var box: ShareBox? = null
    private var sent: ShareNote? = null
    private var sentAt = 0L
    private var fetchedAt = 0L

    private val hosting get() = members.isNotEmpty()
    private val playing get() = player().let { it.playWhenReady && it.mediaItemCount > 0 }
    /** Whether anyone could ask to join: they'd have to see it's playing. */
    private val findable get() = runsHere && graph.listening.sharing.value && player().mediaItemCount > 0 &&
        (playing || SystemClock.elapsedRealtime() - playedAt < ListeningRules.PAUSED_MS)
    private var playedAt = -ListeningRules.PAUSED_MS

    /** News matters here, as of the last [tick] (the player can only be asked on the main thread). */
    @Volatile private var wanted = false

    /** From any thread. False if a shared queue isn't what it could be about. */
    fun nudged(): Boolean = wanted.also { if (it) news.trySend(Unit) }

    private suspend fun refresh() {
        if (!graph.status.online.value || graph.login == null) return
        fetchedAt = SystemClock.elapsedRealtime()
        try {
            val g = guest
            if (g == null) withContext(Dispatchers.IO) { graph.library.fetchAllPlaylists() }
            else {
                val id = g.room
                if (id != null) {
                    val note = withContext(Dispatchers.IO) { ShareBox.read(g.api, id) }
                    if (guest === g) heard(g, note?.room)
                } else {
                    // Let in by Bluetooth, or the music's changed devices: their list turns up once they have a signal.
                    val found = ShareRules.posts(withContext(Dispatchers.IO) { graph.library.fetchAllPlaylists() }).find { p ->
                        ShareRules.same(p.owner, g.user) && p.note.room?.movedTo == null && p.note.room?.members?.any { it.session == g.ask.session } == true
                    }
                    if (guest === g && found != null) { g.room = found.id; heard(g, found.note.room) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "couldn't look: $e")
        }
    }

    private fun changed() { if (box != null || hosting || guest != null || asking != null) dirty.trySend(Unit) }

    private suspend fun write() {
        val note = note() ?: return
        val was = sent
        if (was != null && same(was, note)) return
        val login = login ?: return
        // It's told once it can be.
        if (!graph.status.online.value) return
        sweeping?.join()
        val b = box ?: ShareBox(graph.client.strictFor(login)).also { box = it }
        try {
            // Only a sign of life is no news, nor what everyone's been told.
            val news = was == null || (!same(was.still(), note.still()) && !everyoneHeard())
            withContext(Dispatchers.IO) { b.put(note.numbered(), news) }
            if (box !== b) return
            sent = note
            sentAt = SystemClock.elapsedRealtime()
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

    private var rev = 0L
    private fun ShareNote.numbered() = if (room == null) this else copy(room = room.copy(rev = ++rev))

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

    // --- Direct lines (the same notes, over the Wi-Fi or Bluetooth) --------------------

    private class Line(val ch: ConnectChannel) {
        /** The latest is all that matters: a note is always whole. */
        val out = Channel<ShareNote>(Channel.CONFLATED)
        var told: ShareNote? = null
        @Volatile var leaving = false
        fun close() { out.close(); ch.close() }
        /** Closes once what's waiting has gone, and a goodbye after it. */
        fun leave() { leaving = true; out.close() }
    }
    /** By session: the host has one for each guest it can reach, a guest just its own. */
    private val lines = mutableMapOf<String, Line>()
    private var dialledAt = 0L
    private var dialling = false
    /** Times in a row Bluetooth has found nobody: they're probably not near at all. */
    private var misses = 0
    /** When each guest was last heard from directly. */
    private val heardFrom = mutableMapOf<String, Long>()

    /** Everyone this device's notes are for has a line, and has all they say. */
    private fun everyoneHeard(): Boolean {
        val g = guest
        val who = if (g != null) listOf(g.ask.session) else members.map { it.session }
        // Who's in is for the server too: it's what says so to anyone who loses their line.
        if (g == null && sent?.room?.members?.map { it.session to it.ok } != members.map { it.session to it.ok }) return false
        return sent != null && who.isNotEmpty() && who.all { lines[it]?.told != null }
    }

    private fun sayDirectly() {
        if (lines.isEmpty()) return
        val note = note() ?: return
        val numbered = note.numbered()
        for (l in lines.values) if (l.told?.let { same(it, note) } != true) { l.told = note; l.out.trySend(numbered) }
    }

    /** The key of whoever was let in as [session]. Any thread. */
    fun keyOf(session: String): ByteArray? = keys[session]?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
    private val keys = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Host: a guest has got through. Returns when they've gone. [shown]: it's really them. */
    suspend fun serve(session: String, ch: ConnectChannel, shown: () -> Unit = {}) = carry(session, ch, hosted = true, onShown = shown)

    /**
     * Runs a line until it drops; [session]'s notes go out on it and theirs come in. Host: anyone on
     * the server can read a session's name and call as it, so until something they've sent can be read,
     * which takes their key ([shown]), it isn't their line, and one they have already stays.
     */
    private suspend fun carry(session: String, ch: ConnectChannel, hosted: Boolean, shown: Boolean = !hosted, onShown: () -> Unit = {}) {
        val line = Line(ch)
        fun wanted() = if (hosted) members.any { it.session == session && it.ok } || session in knocks
            else guest?.ask?.session == session || asking?.ask?.session == session
        fun open() {
            lines.put(session, line)?.close()
            if (hosted) heardFrom[session] = SystemClock.elapsedRealtime()
            dirty.trySend(Unit)
            Log.i(TAG, "direct line open")
        }
        if (!withContext(Dispatchers.Main) { wanted().also { if (it && shown) open() } }) { ch.close(); return }
        val writer = scope.launch(Dispatchers.IO) {
            try {
                for (n in line.out) ch.send(ConnectMessage.Shared(n))
                // Closing Bluetooth at once can lose what was just sent: they hang up when they've read it.
                if (line.leaving) { ch.send(ConnectMessage.Ended("left")); delay(GOODBYE_MS) }
            } catch (_: IOException) {} finally { ch.close() }
        }
        try {
            withContext(Dispatchers.IO) {
                var known = shown
                while (true) {
                    val said = ch.receive()
                    if (!known) {
                        if (!withContext(Dispatchers.Main) { wanted().also { if (it) open() } }) break
                        known = true
                        onShown()
                    }
                    if (said is ConnectMessage.Ended) {
                        if (hosted) withContext(Dispatchers.Main) { left += session; gone(session) }
                        break
                    }
                    val note = (said as? ConnectMessage.Shared)?.note ?: continue
                    withContext(Dispatchers.Main) {
                        if (hosted) {
                            heardFrom[session] = SystemClock.elapsedRealtime()
                            members.find { it.session == session && it.ok }?.let { m -> note.ask?.let { carryOut(m, it) } }
                        } else {
                            val a = asking?.takeIf { it.ask.session == session }
                            if (a != null) note.room?.let { answered(a, a.someone.user, null, it) }
                            else guest?.takeIf { it.ask.session == session }?.let { g -> note.room?.let { heard(g, it) } }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "direct line closed: $e")
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                writer.cancel()
                ch.close()
                if (lines[session] !== line) return@withContext
                lines -= session
                // Worth trying again at once.
                dialledAt = 0
                misses = 0
                // Back to the server, which may have more to say (that they left, say).
                changed()
                news.trySend(Unit)
            }
        }
    }

    /** Guest: a line to the host, if it's on the same Wi-Fi, or else near. */
    private fun reach(g: Guest, room: Room) {
        val key = room.key ?: return
        val every = if (misses < MANY_MISSES || !graph.status.online.value) REDIAL_MS else REDIAL_FAR_MS
        if (dialling || lines.isNotEmpty() || SystemClock.elapsedRealtime() - dialledAt < every) return
        dialledAt = SystemClock.elapsedRealtime()
        dialling = true
        scope.launch {
            val ch = try {
                connect.dialShare(room.device, g.ask.session, key) ?: room.tag?.takeIf { near.ready }?.let { tag ->
                    val spot = near.find(tag)
                    if (spot == null) misses++
                    spot?.let { s -> near.dial(s) { ConnectChannel.dialShare(it, it.inputStream, it.outputStream, g.ask.session, connect.identity, decode(key)) } }
                }
            } finally {
                dialling = false
            }
            if (ch != null) carry(g.ask.session, ch, hosted = false)
        }
    }

    private fun decode(key: String) = Base64.getDecoder().decode(key)

    // --- Near (Bluetooth) --------------------------------------------------------------

    /** What this device is advertised as: a new one for each time it's findable. */
    private var tag: String? = null

    /** Host: whoever's near can find this queue while it could be joined, signal or not. */
    private fun beNear() {
        // Paused, for as long as it can be joined on Wi-Fi: they may pause it to ask who's coming.
        val on = login != null && runsHere && guest == null && asking == null && (hosting || findable)
        if (!on || !near.ready) tag = null else if (tag == null) { tag = ShareRules.newTag(); changed() }
        near.host(tag, eager = inCar() || hosting) { line -> met(line) }
    }

    /** Someone's come by Bluetooth: already in, looking, or asking to be let in. */
    private suspend fun met(line: BluetoothSocket) {
        try {
            val ch = Nearby.inTime(line) { ConnectChannel.acceptNear(line, line.inputStream, line.outputStream, connect.identity, ::keyOf) }
            ch.share?.let { serve(it, ch); return }
            val m = ch.met ?: return
            val ask = Nearby.inTime(line) {
                val knock = ch.receive() as? ConnectMessage.Knock ?: return@inTime null
                val me = login?.username ?: return@inTime null
                val lists = graph.library.allPlaylists.value.orEmpty()
                val places = ShareRules.places(lists, m.salt)
                // Someone else's server, or not who they say; or another of this user's own devices: not theirs to join.
                if (!ShareRules.isWho(lists, knock.user, knock.ask?.device, m.key, knock.places, m.salt, System.currentTimeMillis()) || ShareRules.same(knock.user, me)) {
                    Log.i(TAG, "someone near isn't known on this server")
                    return@inTime null
                }
                ch.trust()
                ch.send(ConnectMessage.Here(me, connect.deviceId, connect.name, connect.kind, places))
                // Only looking: they hang up, once they've read it.
                if (knock.ask == null) runCatching { ch.receive() }
                knock.ask?.let { knock.user to it }
            } ?: return
            val (user, a) = ask
            if (!withContext(Dispatchers.Main) { knocked(user, a, Base64.getEncoder().encodeToString(m.key)) }) { ch.close(); return }
            try {
                carry(a.session, ch, hosted = true, shown = true)
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    // Gave up before anyone answered, or has read that the answer's no.
                    if (knocks.remove(a.session) != null) requests(share._requests.value.filter { it.session != a.session })
                    members.find { it.session == a.session && !it.ok }?.let { gone(it.session) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "someone near went: ${e.message}")
        }
    }

    /** Asked over Bluetooth, and not answered yet. By session. */
    private val knocks = mutableMapOf<String, Ask>()

    /** False: it isn't who that session is, or nobody's to come in. */
    private fun knocked(user: String, a: Ask, key: String): Boolean {
        val here = members.any { it.session == a.session }
        if (!ShareRules.mayKnock(keys[a.session], here || a.session in knocks, key)) return false
        if (here) return true
        if (private || guest != null) return false
        knocks[a.session] = a
        keys[a.session] = key
        val mine = ownKid(user)
        val r = Sharing.Request(a.session, user, mine || a.kidOf != null)
        // In the car, as [heard] does.
        if (unasked) { admit(r, a.device, a.kidOf); return true }
        if (share._requests.value.any { it.session == r.session }) return true
        requests(share._requests.value + r)
        if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) Notifications.joinRequest(context, r)
        return true
    }

    /** In the car the driver can't answer; and some queues are anyone's (Home Assistant's). */
    private val unasked get() = inCar() || graph.guest.value?.open == true

    /** A kid this grown-up looks after. */
    private fun ownKid(user: String) = settings.server.value != null && settings.kidLogins.value.any { !it.guest && ShareRules.same(it.username, user) }

    /** Guest: queues near enough to join, by what they're advertised as. */
    private class Found(var spot: Nearby.Spot, val someone: Sharing.Someone?, var at: Long) { val met = at }
    private val spots = mutableMapOf<String, Found>()
    private val meeting = mutableSetOf<String>()

    private suspend fun look(hard: Boolean) = coroutineScope {
        launch {
            while (true) {
                val now = SystemClock.elapsedRealtime()
                spots.values.removeAll { now - it.at > LOST_MS }
                share._near.value = spots.values.mapNotNull { it.someone }.distinctBy { it.deviceId }
                delay(1_000)
            }
        }
        while (true) {
            // It ends if Bluetooth goes off, or isn't allowed yet.
            if (near.ready && guest == null && graph.library.allPlaylists.value != null) near.look(hard = hard).collect { spot ->
                val now = SystemClock.elapsedRealtime()
                val known = spots[spot.tag]
                if (known != null) { known.spot = spot; known.at = now }
                // Nobody this one knows, the last time: their playlists may not have loaded yet.
                val again = known == null || (known.someone == null && now - known.met > AGAIN_MS)
                if (again && asking == null && meeting.add(spot.tag)) launch { try { meet(spot) } finally { meeting -= spot.tag } }
            }
            delay(2_000)
        }
    }

    /** Whose is [spot]? Someone on another server is remembered as nobody, and left alone for a while. */
    private suspend fun meet(spot: Nearby.Spot) {
        val ch = near.dial(spot) { ConnectChannel.meet(it, it.inputStream, it.outputStream, connect.identity) } ?: return
        try {
            val who = knock(ch, null)
            spots[spot.tag] = Found(spot, who, SystemClock.elapsedRealtime())
            Log.i(TAG, if (who != null) "someone near has a queue" else "someone near is on another server")
        } finally {
            ch.close()
        }
    }

    /** Says who's here, with [ask] to be let in. Whose queue it is; null if it isn't someone on this server. */
    private suspend fun knock(ch: ConnectChannel, ask: Ask?): Sharing.Someone? = withContext(Dispatchers.IO) {
        val me = settings.server.value?.username ?: return@withContext null
        val lists = graph.library.allPlaylists.value.orEmpty()
        val met = ch.met!!
        val places = ShareRules.places(lists, met.salt)
        try {
            val here = Nearby.inTime(ch) {
                ch.send(ConnectMessage.Knock(me, places, ask))
                ch.receive() as? ConnectMessage.Here
            }
            here?.takeIf { h -> ShareRules.isWho(lists, h.user, h.id, met.key, h.places, met.salt, System.currentTimeMillis()) }?.let { Sharing.Someone(it.user, it.id, it.name, it.kind, null, "") }
        } catch (e: IOException) {
            null
        }
    }

    /** Asks over Bluetooth, on a line that then stays for as long as they're in. */
    private fun askNear(a: Asking, found: Found) = scope.launch {
        val ch = near.dial(found.spot) { ConnectChannel.meet(it, it.inputStream, it.outputStream, connect.identity) }
        val who = ch?.let { knock(it, a.ask) }
        if (ch != null && who?.deviceId == a.someone.deviceId && asking === a) carry(a.ask.session, ch, hosted = false) else ch?.close()
        // Nothing came of it, and the server isn't asking them too.
        if (asking === a && !graph.status.online.value) { stopAsking(); refused(a.someone, R.string.share_no_answer, a.someone.user) }
    }

    private fun hangUp(session: String) { lines.remove(session)?.close() }

    private fun closeBox() {
        // Except whoever's still waiting to be let in.
        for ((session, line) in lines.toMap()) if (session !in knocks) { lines -= session; line.close() }
        keys.keys.retainAll(knocks.keys)
        heardFrom.keys.retainAll(knocks.keys)
        val b = box ?: return
        box = null
        sent = null
        if (!graph.status.online.value) untidy = true
        // Not this scope: it may be going.
        graph.scope.launch { b.close() }
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val busy = hosting || asking != null || guest != null
        if (playing) playedAt = now
        wanted = busy || findable
        graph.live.keep(this, busy || (findable && cheap()))
        val every = when {
            busy -> if (graph.live.connected) CALM_MS else BUSY_MS
            findable && !graph.live.connected -> IDLE_MS
            else -> Long.MAX_VALUE
        }
        if (now - fetchedAt >= every) news.trySend(Unit)
        if (busy && System.currentTimeMillis() - beat > BEAT_MS) { beat = System.currentTimeMillis(); changed() }
        if (hosting) {
            for ((session, since) in missing.toMap()) if (now - since > GONE_MS) { missing -= session; gone(session) }
            // Came by Bluetooth, and the server's never heard of them.
            for (m in members) if (m.session !in lines && m.session !in listed && now - (heardFrom[m.session] ?: now) > ShareRules.MEMBER_QUIET_MS) gone(m.session)
            if (box != null && volume().level != sent?.room?.state?.volume) changed()
        }
        asking?.let { if (now - it.since > ASK_MS) { stopAsking(); refused(it.someone, R.string.share_no_answer, it.someone.user) } }
        beNear()
        // The kids have gone, and not just from the queue: in the car they're still listening.
        if (!fromElsewhere && graph.kids.cleanForKids && !inCar() && share._members.value.none { it.kid } && (cleaned || now - startedAt > SETTLE_MS)) graph.kids.cleanOff()
        guest?.let { g -> g.last?.let { reach(g, it) } }
        guest?.let { if (SystemClock.uptimeMillis() - it.heardAt > ShareRules.QUIET_MS) { leave(); say(R.string.connect_lost_connection, it.user) } }
    }

    /** Listening costs little: on Wi-Fi, or plugged in (as in most cars). Otherwise it looks now and then. */
    internal fun cheap() = inCar() || context.getSystemService(BatteryManager::class.java).isCharging ||
        !context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    private fun say(id: Int, vararg args: Any) = connect.tell(connect.str(id, *args))

    private fun heard(lists: List<Playlist>) {
        val login = login ?: return
        if (guest != null) return
        val posts = ShareRules.posts(lists)
        asking?.let { answered(it, posts) }
        if (guest == null && runsHere) host(login.username, posts)
    }

    // --- Host --------------------------------------------------------------------------

    private var members: List<Member> = emptyList()
        set(value) {
            field = value
            share._members.value = value.filter { it.ok }
        }
    /** Members whose list has gone from the server, and since when: one listing could be an old one. */
    private val missing = mutableMapOf<String, Long>()
    /** Members the server has had a list from. One who came by Bluetooth may never have had a signal. */
    private val listed = mutableSetOf<String>()
    /** Visits that are over here: they said goodbye, or the music stopped or went elsewhere. Their list may take a moment to go (or go on saying who they asked), and isn't a new request. */
    private val left = mutableSetOf<String>()

    private fun host(me: String, posts: List<ShareRules.Post>) {
        val now = System.currentTimeMillis()
        val owners = share._requests.value.associate { it.session to it.user } + members.associate { it.session to it.user }
        val asks = ShareRules.asks(posts, me, owners)
            .filter { (_, a) -> a.session !in left &&
                abs(now - a.beat) < if (members.any { it.session == a.session }) ShareRules.MEMBER_QUIET_MS else ShareRules.QUIET_MS }
        for (m in members) {
            val a = asks.find { (user, a) -> a.session == m.session && ShareRules.same(user, m.user) }?.second
            if (a == null) {
                if (m.session in listed && m.session !in lines) missing.getOrPut(m.session) { SystemClock.elapsedRealtime() } else missing -= m.session
                continue
            }
            missing -= m.session
            listed += m.session
            a.key?.let { keys[m.session] = it }
            if (m.kid && m.session !in ours && ShareRules.same(a.kidOf, me)) own(m.session)
            if (m.ok) carryOut(m, a)
        }
        // Another of this user's devices may have answered already (see below).
        val answered = posts.filter { ShareRules.same(it.owner, me) }.mapNotNull { it.note.room }.filter { it.device != connect.deviceId }
            .flatMap { it.members }.map { it.session } + members.map { it.session }
        // Listening privately: nobody's asked about, and they hear nothing back.
        val open = if (private) emptyList() else asks.filter { (_, a) -> a.session !in answered && a.toDevice == connect.deviceId }
        val waiting = share._requests.value.filter { r -> r.session in knocks || open.any { it.second.session == r.session } }.toMutableList()
        for ((user, a) in open) {
            if (waiting.any { it.session == a.session }) continue
            val mine = ownKid(user)
            val kid = mine || a.kidOf != null
            val r = Sharing.Request(a.session, user, kid)
            // In the car the driver can't say yes, and whoever's asking is probably in it too.
            if (unasked) { admit(r, a.device, a.kidOf); continue }
            waiting += r
            if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) Notifications.joinRequest(context, r)
        }
        askers = open.associate { it.second.session to it.second }
        // Ready for when they're let in: they may be quick.
        for ((_, a) in open) { a.key?.let { keys[a.session] = it }; listed += a.session }
        requests(waiting)
    }

    /** What each request from the server says (for one by Bluetooth: [knocks]). */
    private var askers: Map<String, Ask> = emptyMap()

    private fun requests(now: List<Sharing.Request>) {
        for (r in share._requests.value) if (now.none { it.session == r.session }) Notifications.clearJoinRequest(context, r.session)
        share._requests.value = now
    }

    fun answer(session: String, letIn: Boolean) {
        val r = share._requests.value.find { it.session == session } ?: return
        requests(share._requests.value - r)
        if (!runsHere) { connectSession.tellHost(RemoteOp.Answer(session, letIn)); return }
        val a = knocks[session] ?: askers[session]
        if (letIn) admit(r, a?.device.orEmpty(), a?.kidOf)
        else { members = members + Member(session, r.user, a?.device.orEmpty(), r.kid, ok = false); knocks -= session; startHosting() }
    }

    private fun admit(r: Sharing.Request, device: String, kidOf: String?) {
        stopAsking()
        knocks -= r.session
        // It may have come by the server as well.
        requests(share._requests.value.filter { it.session != r.session })
        heardFrom[r.session] = SystemClock.elapsedRealtime()
        if (ownKid(r.user) || ShareRules.same(kidOf, login?.username)) own(r.session)
        // Again from the same device: their last visit ended badly.
        members = members.filterNot { it.device == device && ShareRules.same(it.user, r.user) } + Member(r.session, r.user, device, r.kid, since = System.currentTimeMillis())
        startHosting()
        if (inCar()) announcer.say(connect.str(R.string.share_joined, r.user))
        say(R.string.share_joined, r.user)
        if (r.kid) cleanUp()
        Log.i(TAG, "${if (r.kid) "a kid" else "someone"} joined")
    }

    private fun startHosting() { tick(); dirty.trySend(Unit) }

    /** Kids who are this grown-up's, by session: what they add is checked against the grown-up's list. */
    private val ours = mutableSetOf<String>()

    private fun own(session: String) {
        ours += session
        // Anywhere else, every sync keeps it.
        if (graph.receiving) graph.scope.launch(Dispatchers.IO) { runCatching { graph.kids.keepOwn() }.onFailure { Log.i(TAG, "approved songs: $it") } }
    }

    /** What's playing came from another device, which keeps it clean itself. */
    private val fromElsewhere get() = graph.receiving || connectSession.sentHere

    /** Clean mode went on for a kid since this started: they needn't be given time to come back. */
    private var cleaned = false

    /** A kid's listening now, so clean mode goes on, until they've gone. Not with nothing approved: that would be silence. */
    private fun cleanUp() = scope.launch {
        val kids = graph.kids
        // Whoever sent the music keeps it clean, from their own device.
        if (fromElsewhere || kids.isKid || kids.clean.value) return@launch
        val known = withContext(Dispatchers.IO) { kids.own() ?: runCatching { kids.keepOwn(); kids.own() }.getOrNull() }
        if (known?.lists?.approved.isNullOrEmpty() || !kids.setClean(true, forKids = true)) { Log.i(TAG, "no songs approved here, so no clean mode"); return@launch }
        cleaned = true
        say(R.string.clean_on_title)
    }

    /** They've left, or the answer they were told (no) has been read. */
    private fun gone(session: String) {
        val m = members.find { it.session == session } ?: return
        members = members - m
        listed -= session
        ours -= session
        heardFrom -= session
        hangUp(session)
        if (m.ok) say(R.string.share_left, m.user)
        afterRemoval()
    }

    /** Private listening: nobody can see this queue, so everyone in it is let go, and nobody waits. */
    private val private get() = !graph.listening.sharing.value

    private fun goPrivate() {
        for (session in knocks.keys.toList()) hangUp(session)
        knocks.clear()
        requests(emptyList())
        if (members.none { it.ok }) return
        Log.i(TAG, "private listening: everyone's let go")
        members = members.map { it.copy(ok = false) }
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
        left += members.map { it.session }
        members = emptyList()
        missing.clear()
        listed.clear()
        ours.clear()
        plays.clear()
        closeBox()
    }

    // --- The queue changing devices ------------------------------------------------------

    /** This queue's music is on its way to [device], and everyone in it with it. Null: it's over, for them too. */
    fun moveTo(device: String?) {
        if (device == null || members.none { it.ok }) { stopHosting(); return }
        val last = ShareNote(room = room().copy(movedTo = device)).numbered()
        for ((session, line) in lines.toMap()) if (session !in knocks) { lines -= session; line.out.trySend(last); line.leave() }
        val b = box
        box = null
        sent = null
        stopHosting()
        // Not this scope: it may be going. The list stays until everyone's had time to read it.
        if (b != null) {
            share.moved += b
            graph.scope.launch { runCatching { b.put(last, news = true) }; delay(MOVING_MS); b.close(); share.moved -= b }
        }
    }

    /** They were in the queue where it last played ([moveTo]). */
    fun adopt(from: List<Member>) {
        val them = from.filter { it.ok }
        if (them.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        for (m in them) { heardFrom[m.session] = now; left -= m.session }
        members = members.filterNot { m -> them.any { it.session == m.session } } + them
        startHosting()
    }

    /** This device's queue plays on another, which says who's in it and who's asking. */
    fun mirror(of: List<Member>, asking: List<Sharing.Request>) {
        val fresh = asking.filter { r -> share._requests.value.none { it.session == r.session } }
        if (asking != share._requests.value) requests(asking)
        if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) fresh.forEach { Notifications.joinRequest(context, it) }
        val now = of.filter { it.ok }
        val kid = now.any { m -> m.kid && share._members.value.none { it.session == m.session } }
        share._members.value = now
        if (kid) cleanUp()
    }

    fun removeByHand(session: String) = if (runsHere) remove(session) else connectSession.tellHost(RemoteOp.LetGo(session))

    fun leaveByHand() = if (runsHere || guest != null) leave() else connectSession.tellHost(RemoteOp.LetGo())

    // --- What's been played ---------------------------------------------------------------

    private val plays = ArrayDeque<Played>()

    /** The queue entry [key], which began at [started], has played for long enough to count. */
    fun counted(key: String, started: Long) {
        if (!hosting) return
        plays += Played(key, started, System.currentTimeMillis())
        while (plays.size > ShareRules.PLAYS) plays.removeFirst()
        changed()
    }

    /** Guest: what's been played counts for this one too. */
    private fun logPlays(g: Guest, room: Room) {
        for (p in ShareRules.owed(room, g.ask.session, g.logged)) {
            g.logged += p.id
            graph.scope.launch(Dispatchers.IO) { NowPlaying.scrobble(graph, songIdOf(p.key), p.started) }
        }
    }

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
    internal fun volume(): VolumeRules.Shown = player().let { p ->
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
        return Room(connect.deviceId, members, state, beat, connect.publicKey, tag = tag, played = plays.toList())
    }

    private fun carryOut(m: Member, a: Ask) {
        val todo = a.ops.filter { it.n > m.ack }.sortedBy { it.n }
        if (todo.isEmpty()) return
        var no = m.no
        for (o in todo) {
            try {
                apply(o.op, m, a.turns)?.let { no = Refusal(o.n, it) }
            } catch (e: RuntimeException) {
                Log.w(TAG, "${o.op::class.simpleName} failed", e)
            }
        }
        members = members.map { if (it.session == m.session) it.copy(ack = todo.last().n, no = no) else it }
        changed()
    }

    /** Whether [songId] would play here: with no signal, only what's downloaded. */
    private fun playsHere(songId: String) = graph.status.online.value || graph.downloads.localFile(songId) != null

    /** Does it; why not, if some of what it adds had to be left out (`ShareRules.NO_…`). */
    private fun apply(asked: ShareOp, m: Member, turns: Boolean): String? {
        if (m.kid) return applyKids(asked, m, turns)
        val rules = graph.kids.visiting
        fun ok(e: QueueEntry) = rules?.playable(e.songId) != false && playsHere(e.songId)
        val (op, all) = when (asked) {
            is ShareOp.Set -> asked.copy(entries = asked.entries.filter(::ok)) to asked.entries
            is ShareOp.Add -> asked.copy(entries = asked.entries.filter(::ok)) to asked.entries
            else -> asked to emptyList()
        }
        carryOut(op, m)
        return when {
            op == asked -> null
            all.any { rules?.playable(it.songId) == false } -> ShareRules.NO_APPROVAL
            else -> ShareRules.NO_SIGNAL
        }
    }

    /** For another of this person's own devices (`OwnSession`), which last saw the volume at [told]. */
    internal fun carryOutOwn(op: ShareOp, told: Int?) = carryOut(op, null, OwnRules.MAX_SET, told)

    /** [m]: who asked; null for whoever's queue it is. */
    private fun carryOut(op: ShareOp, m: Member?, most: Int = ShareRules.MAX_SET, told: Int? = sent?.room?.state?.volume) {
        val p = player()
        val current = p.currentMediaItemIndex
        fun find(key: String) = (0 until p.mediaItemCount).firstOrNull { p.getMediaItemAt(it).mediaId == key }
        fun mark(e: QueueEntry) = if (e.user && m != null) e.copy(by = m.user) else e
        when (op) {
            is ShareOp.Set -> {
                if (op.entries.isEmpty()) return
                op.shuffle?.let(::shuffleFlag)
                // What they'd left in "Next in queue" keeps the name of whoever put it there.
                val names = queueOf(p).associate { it.key to it.by }
                val items = op.entries.take(most).apart().map { e -> (if (e.key in names) e.copy(by = names[e.key]) else mark(e)).toMediaItem(graph) }
                if (items.first().mediaId == p.currentMediaItem?.mediaId && p.playbackState != Player.STATE_ENDED) {
                    // It's another queue around the same song, which plays on.
                    p.removeMediaItems(current + 1, p.mediaItemCount)
                    p.removeMediaItems(0, current)
                    p.addMediaItems(items.drop(1))
                } else p.setMediaItems(items, 0, op.positionMs.coerceAtLeast(0))
                p.prepare()
            }
            is ShareOp.Add -> {
                val queue = queueOf(p)
                val fresh = op.entries.filter { e -> queue.none { it.key == e.key } }.distinctBy { it.key }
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
            is ShareOp.Go -> if (op.key == null) p.seekTo(current, op.positionMs.coerceAtLeast(0)) else find(op.key)?.let { p.seekTo(it, op.positionMs.coerceAtLeast(0)) }
            is ShareOp.Skip -> if (op.from == p.currentMediaItem?.mediaId) { if (op.next) p.seekToNext() else p.seekToPrevious() }
            is ShareOp.Play -> if (!op.play) p.pause() else {
                if (p.playbackState == Player.STATE_IDLE) p.prepare()
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(current, 0)
                p.play()
            }
            is ShareOp.Repeat -> p.repeatMode = repeatMode(op.mode)
            is ShareOp.Shuffle -> if (op.on != PlayerPrefs.shuffle(context)) graph.player.toggleShuffle()
            is ShareOp.Volume -> {
                val v = volume()
                when {
                    p === home -> connectSession.volume.set(op.volume, op.step, told = told ?: v.level)
                    !v.stepsOnly -> p.setDeviceVolume(op.volume.coerceIn(0, v.max), 0)
                    op.step > 0 -> p.increaseDeviceVolume(0)
                    op.step < 0 -> p.decreaseDeviceVolume(0)
                }
            }
        }
    }

    /** On the list a kid in this queue goes by. This grown-up's own kids: theirs. Anyone else's: their own phone's, and this one's while clean mode is on. */
    private fun approved(songId: String, m: Member): Boolean =
        (m.session !in ours || graph.kids.own()?.playable(songId) == true) &&
            graph.kids.playing?.playable(songId) != false && graph.kids.visiting?.playable(songId) != false

    /** A kid may only add approved songs, a few at a time and in turns, and take back their own. */
    private fun applyKids(op: ShareOp, m: Member, turns: Boolean): String? {
        val p = player()
        var no: String? = null
        when (op) {
            is ShareOp.Add -> for (e in op.entries) {
                val queue = queueOf(p)
                val at = p.currentMediaItemIndex
                if (queue.any { it.key == e.key }) continue
                val may = ShareRules.kidMayAdd(queue, at, m.user, e.songId)
                if (may != ShareRules.KidAnswer.OK) { no = ShareRules.kidRefusal(may, turns) ?: no; continue }
                if (!approved(e.songId, m)) { no = ShareRules.NO_APPROVAL; continue }
                if (!playsHere(e.songId)) { no = ShareRules.NO_SIGNAL; continue }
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
        return no
    }

    private fun shuffleFlag(on: Boolean) {
        if (PlayerPrefs.shuffle(context) == on) return
        PlayerPrefs.setShuffle(context, on)
        graph.player.syncShuffle(on)
        connectSession.shuffleChanged(on)
    }

    // --- Guest -------------------------------------------------------------------------

    private class Asking(val someone: Sharing.Someone, val ask: Ask) { val since = SystemClock.elapsedRealtime() }
    private val seat = Seat<Asking, Guest>(carConnected) { share._asking.value = it?.someone }
    private val asking get() = seat.asking
    private val guest get() = seat.guest

    fun ask(to: Sharing.Someone) {
        val login = settings.server.value?.takeIf { !it.guest } ?: return
        if (!seat.free) return
        // Before anything's let go of: whoever's in this device's queue stays.
        if (seat.closed) return refused(to, R.string.share_in_car)
        val found = spots.values.find { it.someone?.deviceId == to.deviceId }
        if (found == null && !graph.status.online.value) return refused(to, R.string.common_cant_reach_server)
        share._refused.value = null
        val a = Asking(to, Ask(UUID.randomUUID().toString(), connect.deviceId, to.user, to.deviceId, login.kidOf, key = connect.publicKey, turns = true))
        if (!seat.ask(a)) return
        stopHosting()
        closeBox()
        beat = System.currentTimeMillis()
        if (found != null) askNear(a, found)
        tick()
        dirty.trySend(Unit)
    }

    /** Asking [who] came to nothing. */
    private fun refused(who: Sharing.Someone, id: Int, vararg args: Any) {
        if (share.shown > 0) share._refused.value = who.deviceId to connect.str(id, *args) else say(id, *args)
    }

    fun stopAsking() {
        if (seat.withdraw() != null) closeBox()
    }

    private fun answered(a: Asking, posts: List<ShareRules.Post>) {
        for (p in posts) {
            val room = p.note.room?.takeIf { ShareRules.same(p.owner, a.someone.user) } ?: continue
            if (answered(a, p.owner, p.id, room)) return
        }
    }

    /** [list]: where [room] is on the server, if it came from there. False: it doesn't say yet. */
    private fun answered(a: Asking, owner: String, list: String?, room: Room): Boolean {
        val m = room.members.find { it.session == a.ask.session } ?: return false
        if (m.ok) enter(a, owner, list, room) else { stopAsking(); refused(a.someone, R.string.share_declined, owner) }
        return true
    }

    private inner class Guest(val user: String, /** Their list, once it's known. */ var room: String?, val ask: Ask, val limited: Boolean, val player: RemotePlayer) {
        val api = graph.client.strictFor(settings.server.value!!)
        val ops = mutableListOf<NumberedOp>()
        var seq = 0L
        var last: Room? = null
        /** Not counting while this phone's asleep. */
        var heardAt = SystemClock.uptimeMillis()
        /** Plays this one has logged. */
        val logged = mutableSetOf<String>()
        /** Their list wasn't there, last time. */
        var gone = false
        /** The last [Refusal] this one's been told of. */
        var toldNo = 0L
        /** This device's own shuffle, put back on leaving. */
        val shuffle = PlayerPrefs.shuffle(context)
    }

    private fun enter(a: Asking, owner: String, list: String?, room: Room) {
        val limited = settings.server.value?.isKid == true || room.members.find { it.session == a.ask.session }?.kid == true
        val g = seat.take(a) {
            graph.own.session?.step(aside = true)
            Guest(owner, list, a.ask, limited, RemotePlayer(graph, ::send, if (limited) RemotePlayer.LOOKING else null, ACK_MS))
        } ?: return arrivedInCar()
        scope.launch {
            connectSession.putAway()
            if (guest !== g) return@launch
            setPlayer(g.player)
            heard(g, room)
            say(R.string.share_you_joined, g.user)
        }
    }

    private fun heard(g: Guest, room: Room?) {
        // The server's copy of what came straight over, or of something since.
        if (room != null && room.rev < (g.last?.rev ?: 0)) return
        val m = room?.members?.find { it.session == g.ask.session }
        if (room == null || m == null) {
            // They're right here: the server's behind.
            if (room == null && lines.isNotEmpty()) return
            // Twice, in case that was a slip of the server's.
            if (!g.gone) { g.gone = true; scope.launch { delay(1_500); news.trySend(Unit) }; return }
            leave(); say(R.string.share_ended, g.user); return
        }
        g.gone = false
        if (!m.ok) { leave(); say(R.string.share_removed, g.user); return }
        logPlays(g, room)
        if (room.movedTo != null) { moved(g); return }
        if (room == g.last) return
        reach(g, room)
        if (room.beat != g.last?.beat || room.state != g.last?.state) g.heardAt = SystemClock.uptimeMillis()
        g.last = room
        g.ops.removeAll { it.n <= m.ack }
        m.no?.takeIf { it.n > g.toldNo }?.let { no ->
            g.toldNo = no.n
            when (no.why) {
                ShareRules.NO_APPROVAL -> say(R.string.common_not_approved_yet)
                ShareRules.NO_TURNS -> say(R.string.share_kid_too_many)
                else -> say(R.string.share_no_signal, g.user)
            }
        }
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
        share._joined.value = Sharing.Joined(g.user, room.people.filterNot { ShareRules.same(it, m.user) }, g.limited)
    }

    /** The music's on its way to another device: there as soon as its room is. */
    private fun moved(g: Guest) {
        g.room = null
        g.last = null
        g.heardAt = SystemClock.uptimeMillis()
        scope.launch {
            repeat(MOVE_TRIES) { if (guest !== g || g.last != null) return@launch; news.trySend(Unit); delay(1_000) }
            if (guest === g && g.last == null) { leave(); say(R.string.share_ended, g.user) }
        }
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
        val g = seat.leave()
        if (g == null) { stopHosting(); return }
        share._joined.value = null
        lines.remove(g.ask.session)?.leave()
        closeBox()
        g.player.detach()
        setPlayer(home)
        if (PlayerPrefs.shuffle(context) != g.shuffle) { PlayerPrefs.setShuffle(context, g.shuffle); graph.player.syncShuffle(g.shuffle) }
    }

    /**
     * Android Auto has just connected: whatever's pressed there is for the car, so this device goes back to its own
     * queue, as Leave does, and stops waiting to be let into another. Others in this device's queue stay.
     */
    fun arrivedInCar() {
        asking?.let { stopAsking(); refused(it.someone, R.string.share_in_car) }
        if (guest != null) { Log.i(TAG, "in the car now: leaving their queue"); leave() }
    }

    /** Music is about to play on this device for another reason: it isn't anyone's guest any more. */
    fun playsHere() { if (guest != null) leave() }

    companion object {
        const val TAG = "SeidrShare"
        /** Several changes often come together. */
        private const val GATHER_MS = 250L
        private const val SOON_MS = 40L
        /** The server's copy, while everyone has a line: in case one drops. */
        private const val LAZY_MS = 10_000L
        private const val REDIAL_MS = 20_000L
        private const val GOODBYE_MS = 2_000L
        /** Looking costs battery, and someone who's joined from another town won't turn up. */
        private const val REDIAL_FAR_MS = 5 * 60_000L
        private const val MANY_MISSES = 6
        /** An advert not heard for this long: they've gone, or stopped. */
        private const val LOST_MS = 12_000L
        private const val AGAIN_MS = 60_000L
        /** After a restart, how long the car and the kids have to come back. */
        private const val SETTLE_MS = 2 * 60_000L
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
        private const val MOVING_MS = 10_000L
        private const val MOVE_TRIES = 15
        private const val MAX_AGE_MS = 10 * 60_000L
    }
}
