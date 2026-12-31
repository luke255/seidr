package eu.bradshaw.seidr.connect

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.Account
import eu.bradshaw.seidr.data.ServerConfig
import eu.bradshaw.seidr.data.Settings
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.playback.PlayerPrefs
import eu.bradshaw.seidr.playback.QueueEntry
import eu.bradshaw.seidr.playback.apart
import eu.bradshaw.seidr.playback.repeatMode
import eu.bradshaw.seidr.playback.toEntry
import eu.bradshaw.seidr.playback.toMediaItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

/**
 * Seiðr Connect inside PlaybackService (the rules: `ConnectProtocol.kt`). A device is
 * one of two things at a time:
 *
 * - **Receiver**: plays for whoever sent music here ([GuestLogin], in `Graph.guest`),
 *   on [local], the session's own player. Whoever was using this device is put away
 *   meanwhile. It applies the sender's ops and sends it State.
 * - **Sender**: while [link] is set, this device's music plays on another. Its
 *   [RemotePlayer] is in the media session in place of [local], which stays paused.
 *   The connection may come and go; the session doesn't depend on it.
 *
 * Everything here runs on the main thread except socket reads and writes.
 */
@OptIn(UnstableApi::class)
class ConnectSession(
    private val context: Context,
    private val graph: Graph,
    private val local: Player,
    private val setSessionPlayer: (Player) -> Unit,
    /** Songs this device may not send (kids' rules, clean mode, Bad: Songs). */
    private val blocked: (String) -> Boolean,
) {
    private val connect = graph.connect
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** This device's own. Queue sharing asks the same one, as it learns what the output can do. */
    internal val volume = HostVolume(context)
    private var server: ServerSocket? = null
    private var port = 0
    private val clients = mutableListOf<Client>()
    private val door = Door(CoroutineScope(scope.coroutineContext + Dispatchers.Default))
    private var link: Link? = null
    /** The Cast device playing, while one is (never at the same time as [link]). */
    private var cast: eu.bradshaw.seidr.cast.CastPlayer? = null
    private var busy = false

    /** The music's on its way from one device to another. */
    internal val moving get() = busy || expecting
    /** Its queue came from another of the account's own devices, which still controls it. */
    internal val sentHere get() = mine != null
    /** It plays on another device, which tells this person's others so itself. */
    internal val sentOn get() = link?.let { it.version >= OWN_VERSION } == true

    /**
     * Stops controlling the device the music was sent to, which carries on (see `share/OwnSession`).
     * Its queue's here too then, paused. False while it's still being moved.
     */
    internal fun letGoQuietly(): Boolean {
        val l = link ?: return true
        if (busy) return false
        val state = l.player.state
        val queue = l.player.queue
        val at = l.player.positionNow()
        dropLink(l)
        if (state != null && queue.isNotEmpty()) adopt(state.copy(positionMs = at), queue, play = false)
        return true
    }

    fun start() {
        local.addListener(hostListener)
        volume.listen(::scheduleBroadcast)
        connect.session = this
        scope.launch(Dispatchers.IO) {
            // A fixed port on an emulator, so the laptop can forward it (see [emulatorLanHost]).
            val s = (if (isEmulator) runCatching { ServerSocket(Connect.EMULATOR_PORT) }.getOrNull() else null)
                ?: runCatching { ServerSocket(0) }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) { server = s; port = s.localPort; connect.advertise(port) }
            while (true) {
                val socket = try { s.accept() } catch (_: IOException) { return@launch }
                launch(door.threads) { serve(socket) }
            }
        }
        // Asking who's listening, this device is anyone's, as when nobody's signed in.
        scope.launch { graph.accounts.asking.collect { connect.welcome(it != null) } }
        // It was playing on another device when this app last stopped.
        scope.launch { pickUp() }
        scope.launch { graph.listening.sharing.drop(1).collect { link?.send(RemoteOp.Private(!it)) } }
        // The sender sees who's in the queue, and who's asking.
        scope.launch { graph.share.members.collect { scheduleBroadcast() } }
        scope.launch { graph.share.requests.collect { scheduleBroadcast() } }
        // Controllers extrapolate the position; this keeps them honest, and catches volume changes.
        scope.launch {
            var lastVolume: VolumeRules.Shown? = null
            var lastSent = 0L
            while (isActive) {
                delay(1_000)
                if (clients.isEmpty()) continue
                val v = volume.shown()
                if (v != lastVolume || SystemClock.elapsedRealtime() - lastSent > HEARTBEAT_MS) {
                    lastVolume = v; lastSent = SystemClock.elapsedRealtime()
                    broadcast()
                }
            }
        }
    }

    /**
     * The account in use is about to change ([Accounts][eu.bradshaw.seidr.data.Accounts]):
     * every connection was made under its key, or for a guest while there was none.
     * Music playing elsewhere stops, and comes back to this device's queue, paused, so it's
     * saved with the rest. (Connect re-advertises itself, once the new key is ready.)
     */
    fun leaveAccount() {
        link?.let { l ->
            val state = l.player.state
            val queue = l.player.queue
            l.send(RemoteOp.Release())
            dropLink(l)
            if (state != null && queue.isNotEmpty()) adopt(state, queue, play = false)
        }
        cast?.let { c -> endCast(c)?.let { adopt(it.copy(play = false)) } }
        endMine(connect.str(R.string.connect_peer_signed_in, connect.name))
        endGuest(connect.str(R.string.connect_peer_signed_in, connect.name), leaving = true)
        clients.toList().forEach { it.close() }
    }

    fun close() {
        connect.unadvertise()
        connect._shown.value = null
        if (graph.settings.server.value == null) { graph.guest.value = null; connect.handBack() }
        if (connect.session === this) connect.session = null
        connect._active.value = null
        local.removeListener(hostListener)
        link?.close()
        link = null
        cast?.let { c -> cast = null; c.leave() }
        clients.toList().forEach { it.close() }
        runCatching { server?.close() }
        scope.cancel()
    }

    /** A kid's login names the grown-up who signed them in; blank means it isn't one. */
    private fun kidOf(s: String?) = s?.trim()?.takeIf { it.isNotEmpty() }

    // --- Moving playback -----------------------------------------------------------

    /** Plays on [target], or here when it's null. [onError]: see [openLink]. */
    suspend fun playOn(target: Peer?, onError: ((String) -> Boolean)? = null) {
        if (busy) return
        graph.share.session?.playsHere()
        // Another of this person's devices has the queue, and this one shows it: it comes from there.
        val own = graph.own.session?.takeIf { it.isFollowing }
        if (own != null && target?.id == connect.active.value?.id) return
        busy = true
        try {
            val cur = link
            val curCast = cast
            if (target == null) {
                if (cur != null) bringBack(cur)
                if (curCast != null) endCast(curCast)?.let { adopt(it) }
                if (own?.take() == true) playLocal()
                graph.own.session?.chose()
                return
            }
            if ((cur?.peer ?: curCast?.peer)?.id == target.id) return
            // Nothing to send: the screens don't offer it.
            if (cur == null && curCast == null && own == null && local.mediaItemCount == 0) return
            connect._connecting.value = target.id
            if (target.cast) { castOn(target, own, onError); return }
            val sharing = graph.share.session
            val company = own?.members ?: graph.share.members.value
            val next = (openLink(target, UUID.randomUUID().toString(), members = company, onError = onError) as? Opened.Yes)?.link ?: return
            // Nobody's sent to a device that can't be joined: they'd wait for a queue that never comes.
            val to = target.id.takeIf { next.player.state?.members != null }
            // Whether it was playing is read first: letting go pauses it.
            val from = when {
                curCast != null -> { sharing?.moveTo(to); endCast(curCast, back = false) }
                cur != null -> letGo(cur, to)
                own != null -> { val on = own.take(company = false) == true; localState(play = on) }
                else -> { sharing?.moveTo(to); localState(play = local.playWhenReady && local.playbackState != Player.STATE_ENDED) }
            }
            // Its queue's empty until it has this one. Shown before then, there'd be nothing playing for a
            // moment, and whatever was focused in Now Playing would go.
            if (local.playWhenReady) local.pause()
            from?.let { next.request(it) }
            use(next)
            endMine(null)
        } finally {
            busy = false
            connect._connecting.value = null
        }
    }

    /** Ends the session [l] is for, which carries on at the device [to]; what it was playing, as it should carry on there. */
    private suspend fun letGo(l: Link, to: String?): RemoteOp.SetQueue? {
        val live = if (!l.gone) l else (openLink(connect.whereabouts(l.peer), l.session, resume = true) as? Opened.Yes)?.link ?: l
        val state = live.player.state
        val final = live.request(RemoteOp.Release(to)) ?: state?.copy(positionMs = live.player.positionNow())
        val queue = live.player.queue
        if (live !== l) live.close()
        return final?.takeIf { queue.isNotEmpty() }?.toSetQueue(queue)?.copy(play = state?.playWhenReady == true)
    }

    /** Playback comes back to this device, where the other had got to, and everyone in the queue with it. */
    private suspend fun bringBack(cur: Link, play: Boolean = true, company: Boolean = true) {
        val members = graph.share.members.value.takeIf { company }.orEmpty()
        val h = letGo(cur, connect.deviceId.takeIf { members.isNotEmpty() })
        dropLink(cur)
        h?.let { adopt(if (play) it else it.copy(play = false)) }
        // It may have been paused there, and that device takes a moment to forget it.
        if (play) graph.own.session?.chose()
        graph.share.session?.adopt(members)
    }

    /** This device is joining someone's queue (`share`): its own music stops, wherever it is, and waits here. */
    suspend fun putAway() {
        link?.let { bringBack(it, play = false, company = false) }
        cast?.let { c -> endCast(c)?.let { adopt(it.copy(play = false)) } }
        local.pause()
    }

    private fun localState(play: Boolean) = RemoteOp.SetQueue(
        entries = (0 until local.mediaItemCount).map { local.getMediaItemAt(it).toEntry() },
        index = local.currentMediaItemIndex,
        positionMs = local.currentPosition.coerceAtLeast(0),
        play = play,
        shuffle = PlayerPrefs.shuffle(context),
        repeat = local.repeatMode,
    )

    private fun ConnectMessage.State.toSetQueue(queue: List<QueueEntry>) =
        RemoteOp.SetQueue(queue, index, positionMs, playWhenReady, shuffle, repeat)

    // --- Cast devices ---------------------------------------------------------------

    /** Moves playback to a Cast device, from wherever it is now. */
    private suspend fun castOn(target: Peer, own: eu.bradshaw.seidr.share.OwnSession?, onError: ((String) -> Boolean)?) {
        val next = eu.bradshaw.seidr.cast.CastPlayer(graph, target, ::castGone)
        next.connect()?.let { message ->
            if (onError?.invoke(message) != true) connect.tell(message)
            return
        }
        val l = link
        val c = cast
        val members = if (l != null) graph.share.members.value else own?.members.orEmpty()
        val from: RemoteOp.SetQueue? = when {
            c != null -> endCast(c, back = false)
            l != null -> letGo(l, connect.deviceId.takeIf { members.isNotEmpty() }).also { link = null; connect.casting = null; l.close(); graph.share.session?.mirror(emptyList(), emptyList()) }
            own != null -> { val on = own.take(company = false) == true; localState(play = on) }
            local.mediaItemCount > 0 -> localState(play = local.playWhenReady && local.playbackState != Player.STATE_ENDED)
            else -> null
        }
        if (local.playWhenReady) local.pause()
        cast = next
        setSessionPlayer(next)
        connect._active.value = target
        next.start(from)
        endMine(null)
        graph.own.session?.chose()
        graph.share.session?.adopt(members)
    }

    /**
     * Stops the Cast device (it goes quiet) and returns where it had got to.
     * With [back], the session gets this device's own player again.
     */
    private fun endCast(c: eu.bradshaw.seidr.cast.CastPlayer, back: Boolean = true): RemoteOp.SetQueue? {
        val h = c.handoff()
        // First: the session releasing it would otherwise hang up before the speaker is told to stop.
        c.leave()
        if (cast === c) {
            cast = null
            if (back) { setSessionPlayer(local); connect._active.value = null }
        }
        return h
    }

    /** The speaker dropped out or someone else took it: the music comes back here, paused. */
    private fun castGone(c: eu.bradshaw.seidr.cast.CastPlayer, reason: String) {
        if (cast !== c) return
        val h = c.handoff()
        cast = null
        setSessionPlayer(local)
        connect._active.value = null
        h?.let { adopt(it.copy(play = false)) }
        connect.tell(reason)
    }

    private fun adopt(h: RemoteOp.SetQueue) {
        if (h.entries.isEmpty()) return
        local.setMediaItems(h.entries.map { it.toMediaItem(graph) }, h.index.coerceIn(0, h.entries.lastIndex), h.positionMs.coerceAtLeast(0))
        h.repeat?.let { local.repeatMode = repeatMode(it) }
        h.shuffle?.let(::setShuffleFlag)
        local.prepare()
        if (h.play == true) local.play()
    }

    /** Makes [next] the device this one controls. */
    private fun use(next: Link) {
        val old = link
        link = next
        cast = null
        if (local.playWhenReady) local.pause()
        setSessionPlayer(next.player)
        connect._active.value = next.peer
        connect.casting = Connect.Casting(next.peer, next.session, graph.settings.active.value?.id.orEmpty(), next.peer.id in connect.callsBack)
        next.player.state?.let { graph.share.session?.mirror(it.members.orEmpty(), it.requests) }
        if (old?.session == next.session) old.unsent.forEach(next::send)
        old?.takeIf { it !== next }?.close()
    }

    /** Stops controlling [l]; the session gets this device's own player back. */
    private fun dropLink(l: Link) {
        if (link === l) {
            link = null
            setSessionPlayer(local)
            connect._active.value = null
            connect.casting = null
            graph.share.session?.mirror(emptyList(), emptyList())
        }
        l.close()
    }

    private fun adopt(state: ConnectMessage.State, queue: List<QueueEntry>, play: Boolean) {
        local.setMediaItems(queue.map { it.toMediaItem(graph) }, state.index.coerceIn(0, queue.lastIndex), state.positionMs.coerceAtLeast(0))
        local.repeatMode = repeatMode(state.repeat)
        setShuffleFlag(state.shuffle)
        local.prepare()
        if (play) local.play()
    }

    private fun setShuffleFlag(on: Boolean) {
        if (PlayerPrefs.shuffle(context) == on) return
        PlayerPrefs.setShuffle(context, on)
        graph.player.syncShuffle(on)
    }

    /** PlayerConnection toggled shuffle; a remote device needs the flag too. */
    fun shuffleChanged(on: Boolean) {
        link?.let { it.shuffleSeq = it.send(RemoteOp.Shuffle(on)) ?: 0 }
    }

    // --- Host: serving controllers --------------------------------------------------

    private var version = 0
    private var queueCache: List<QueueEntry>? = null
    private var broadcastQueued = false

    private val hostListener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) { version++; queueCache = null }
        override fun onEvents(player: Player, events: Player.Events) { scheduleBroadcast(); watchEnd() }
    }

    /** On a thread of the [door]'s until they're let in. */
    private suspend fun serve(socket: Socket) {
        var client: Client? = null
        val caller = door.come(socket.inetAddress, socket, DOOR_MS)
        try {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            socket.tcpNoDelay = true
            val ch = connect.awaitOwn().let { own ->
                ConnectChannel.accept(socket, own, guests = graph.settings.server.value == null || connect.open, sharer = { graph.share.session?.keyOf(it) }, meets = connect.forgotten != null,
                    refusal = { connect.str(R.string.connect_peer_signed_in, connect.name) }) { connect.identity }
            }
            ch.share?.let { session ->
                socket.soTimeout = 0
                socket.keepAlive = true
                graph.share.session?.serve(session, ch, shown = caller::letIn)
                return
            }
            if (ch.met != null) {
                val f = connect.forgotten ?: return
                val off = LockCall.answer(ch, f, connect.deviceId, connect.name, { graph.accounts.listing(f.profile) }, System::currentTimeMillis,
                    notTheirs = connect.str(R.string.connect_lock_not_theirs, connect.name), tooLate = connect.str(R.string.connect_lock_closed, connect.name),
                    answered = { caller.within(Connect.LOCK_ASK_TIMEOUT_MS + 10_000); socket.soTimeout = (Connect.LOCK_ASK_TIMEOUT_MS + 10_000).toInt() }) { withContext(Dispatchers.Main) { graph.accounts.takeLockOff(f) } }
                Log.i(Connect.TAG, "a forgotten code: ${if (off) "the lock's off" else "not theirs to take off"}")
                return
            }
            val hello = ch.receive() as? ConnectMessage.Hello ?: throw IOException("Expected hello")
            ch.send(ConnectMessage.Hello(connect.deviceId, connect.name, version = PROTOCOL_VERSION, key = connect.publicKey.takeIf { ch.guest == null }))
            if (hello.visit && ch.guest == null) {
                val said = ch.receive()
                // Nobody's in use while it plays for a guest, so there's no one to take it in for.
                if (graph.settings.server.value != null) when (said) {
                    is ConnectMessage.Synced -> graph.settingsSync.heardDirectly(said.lists)
                    is ConnectMessage.Own -> withContext(Dispatchers.Main) { graph.own.session?.heardDirectly(said.note) }
                    else -> {}
                }
                return
            }
            // Not one of this account's devices: show the code if they're to compare it, then they say what they want.
            val handshake = ch.guest
            val session: String
            run {
                val shown = handshake?.let { Connect.ShownCode(it.code, hello.name) }
                if (hello.verify && shown != null) withContext(Dispatchers.Main) { connect._shown.value = shown }
                // Somebody's comparing the code. (A sender from before SESSION_VERSION always has them do it, and doesn't say.)
                val patience = if (hello.verify || hello.version < SESSION_VERSION) Connect.CHECK_TIMEOUT_MS + 10_000 else DOOR_MS
                caller.within(patience)
                socket.soTimeout = patience.toInt()
                val wants = try {
                    ch.receive()
                } finally {
                    withContext(NonCancellable + Dispatchers.Main) { if (connect._shown.value === shown) connect._shown.value = null }
                }
                when (wants) {
                    is ConnectMessage.SignIn -> {
                        if (handshake == null) throw IOException("it's one of the account's already")
                        // Open to play on, but someone's using it.
                        if (graph.settings.server.value != null && !connect.welcoming) {
                            ch.send(ConnectMessage.SignedIn(connect.str(R.string.connect_peer_signed_in, connect.name)))
                            ch.close()
                            return
                        }
                        val config = ServerConfig(Settings.normaliseUrl(wants.url), wants.username.trim(), wants.password, kidOf(wants.kidOf), guest = wants.guestAccount)
                        if (!Settings.isAddress(config.url)) throw IOException("not an address")
                        // The code protects the sender, not this device: ask here before anything is tried.
                        val host = runCatching { java.net.URI(config.url).host }.getOrNull() ?: config.url
                        val req = Connect.SignInRequest(hello.name, config.username, host, config.isKid)
                        withContext(Dispatchers.Main) { connect._signInRequest.value = req }
                        val wait = if (hello.version >= SIGN_IN_PROMPT_VERSION) Connect.ASK_TIMEOUT_MS else Connect.OLD_ASK_TIMEOUT_MS
                        caller.within(wait + SIGN_IN_CHECK_MS)
                        val allowed = try {
                            withTimeoutOrNull(wait) { req.answer.await() }
                        } finally {
                            withContext(NonCancellable + Dispatchers.Main) {
                                if (connect._signInRequest.value === req) connect._signInRequest.value = null
                            }
                        }
                        val error = when (allowed) {
                            null -> connect.str(R.string.connect_nobody_answered, connect.name)
                            false -> connect.str(R.string.connect_not_allowed, connect.name)
                            true -> Account.probe(graph, context, config)
                        }
                        if (error == null) graph.accounts.signIn(config)
                        ch.send(ConnectMessage.SignedIn(error))
                        Log.i(Connect.TAG, "${hello.name} signed this device in: ${error ?: "ok"}")
                        ch.close()
                        return
                    }
                    is ConnectMessage.Guest -> {
                        val config = ServerConfig(Settings.normaliseUrl(wants.url), wants.username.trim(), wants.password, kidOf(wants.kidOf))
                        // Coming back, it doesn't say one.
                        if (!wants.resume && !Settings.isAddress(config.url)) throw IOException("not an address")
                        val login = GuestLogin(config, hello.name, wants.theme, wants.session, wants.private, wants.once, wants.open)
                        // Before anyone's music stops for it.
                        val fresh = withContext(Dispatchers.Main) { !wants.resume && playingFor?.session != wants.session && (handshake == null || connect.open) }
                        val wrong = if (fresh) turnedDown(config) else null
                        val refusal = wrong ?: withContext(Dispatchers.Main) {
                            val now = playingFor
                            when {
                                now?.session == wants.session -> { bePrivate(wants.private); null }
                                // It's over, or someone else's: theirs to carry on with.
                                wants.resume -> now?.let { connect.str(R.string.connect_taken_over, it.from, connect.name) }.orEmpty()
                                // Playing for someone, nobody's signed in, so it takes more than that to be anyone's.
                                handshake != null && !connect.open -> connect.str(R.string.connect_peer_signed_in, connect.name)
                                else -> {
                                    if (handshake == null && staysInUse(login)) startMine(login, wants.members, from = hello.id) else startSession(login, wants.members)
                                    null
                                }
                            }
                        }
                        if (refusal != null) { ch.send(ConnectMessage.Ended(refusal)); ch.close(); return }
                        session = wants.session
                        ch.trust()
                    }
                    else -> throw IOException("Expected guest or sign-in")
                }
            }
            caller.letIn()
            // A quiet controller is fine; a dead one fails our next write.
            socket.soTimeout = 0
            socket.keepAlive = true
            val c = Client(ch, hello, session)
            client = c
            withContext(Dispatchers.Main) {
                // Coming back, a sender's last line may not have been missed yet; but nobody needs many.
                clients.filter { it.session == session }.dropLast(LINES - 1).forEach { it.drop() }
                clients += c; c.start(); sendState(c)
            }
            Log.i(Connect.TAG, "${hello.name} connected")
            withContext(Dispatchers.IO) {
                while (true) {
                    val msg = ch.receive()
                    withContext(Dispatchers.Main) { onClientMessage(c, msg) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not only a line that's gone: anyone near can call and say anything, and this scope has nobody else to catch it.
            Log.i(Connect.TAG, "controller ${client?.hello?.name ?: socket.inetAddress} gone: $e")
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { client?.let { clients -= it; it.close() } }
            caller.letIn()
            runCatching { socket.close() }
        }
    }

    /** Why [config]'s server won't have that login, or null if it will. One that can't be reached (or is slow to say) gets the benefit of the doubt. */
    private suspend fun turnedDown(config: ServerConfig): String? = try {
        withTimeoutOrNull(LOGIN_CHECK_MS) { graph.client.strictFor(config).ping().ok() }
        null
    } catch (e: eu.bradshaw.seidr.data.api.SubsonicException) {
        Log.i(Connect.TAG, "${config.username}'s login: $e")
        if (e.code in LOGIN_ERRORS) e.message.orEmpty() else null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun onClientMessage(c: Client, msg: ConnectMessage) {
        // What's still on its way from before someone else took over.
        if (msg !is ConnectMessage.Op || c.session != playingFor?.session) return
        try {
            apply(msg.op, c)
        } catch (e: RuntimeException) {
            Log.w(Connect.TAG, "op ${msg.op::class.simpleName} failed", e)
        }
        c.ack = msg.seq
        scheduleBroadcast()
    }

    private suspend fun apply(op: RemoteOp, from: Client) {
        val count = local.mediaItemCount
        when (op) {
            is RemoteOp.SetQueue -> {
                if (op.entries.isEmpty()) { local.clearMediaItems(); return }
                // What this account had here before is kept, as when a queue's copied from another device.
                if (mine != null) graph.own.session?.replacing(op.entries)
                local.setMediaItems(op.entries.apart().map { it.toMediaItem(graph) }, op.index.coerceIn(0, op.entries.lastIndex), op.positionMs.coerceAtLeast(0))
                op.repeat?.let { local.repeatMode = repeatMode(it) }
                op.shuffle?.let(::setShuffleFlag)
                local.prepare()
                expecting = false
                graph.own.session?.chose()
                when (op.play) { true -> playLocal(); false -> local.pause(); null -> {} }
                showOnTv()
            }
            is RemoteOp.Add -> {
                local.addMediaItems(op.index.coerceIn(0, count), op.entries.apart((0 until count).map { local.getMediaItemAt(it).mediaId }).map { it.toMediaItem(graph) })
            }
            is RemoteOp.Move -> if (op.from in 0..op.to && op.to <= count && op.newIndex in 0..count - (op.to - op.from)) {
                local.moveMediaItems(op.from, op.to, op.newIndex)
            }
            is RemoteOp.Remove -> if (op.from in 0..op.to && op.to <= count) local.removeMediaItems(op.from, op.to)
            is RemoteOp.Seek -> when (op.command) {
                Player.COMMAND_SEEK_TO_NEXT -> local.seekToNext()
                Player.COMMAND_SEEK_TO_PREVIOUS -> local.seekToPrevious()
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> local.seekToNextMediaItem()
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> local.seekToPreviousMediaItem()
                else -> if (op.index in 0 until count) local.seekTo(op.index, op.positionMs.coerceAtLeast(0))
            }
            is RemoteOp.Play -> if (op.play) { graph.share.session?.playsHere(); playLocal() } else local.pause()
            RemoteOp.Prepare -> if (local.playbackState == Player.STATE_IDLE) local.prepare()
            RemoteOp.Stop -> local.stop()
            is RemoteOp.Repeat -> local.repeatMode = repeatMode(op.mode)
            is RemoteOp.Shuffle -> setShuffleFlag(op.on)
            is RemoteOp.Volume -> volume.set(op.volume, op.step, told = from.sentVolume)
            is RemoteOp.Private -> bePrivate(op.on)
            is RemoteOp.Answer -> graph.share.session?.answer(op.session, op.letIn)
            is RemoteOp.LetGo -> graph.share.session?.let { s -> op.session?.let(s::remove) ?: s.leave() }
            is RemoteOp.Release -> {
                // While there's still a queue to tell them about.
                graph.share.session?.moveTo(op.to)
                local.pause()
                // Once the final state is on its way, forget them.
                endLater(2_000)
            }
        }
    }

    // --- Receiver: whose music plays here -----------------------------------------

    /**
     * Android TV: playback just arrived from another device, so put Now
     * Playing on screen. Android may refuse while Seiðr is in the background
     * (it doesn't let apps open themselves); then the music plays anyway, and
     * Now Playing comes up when Seiðr is next opened (which something else may be
     * doing right now: Home Assistant opens it, then plays).
     */
    private fun showOnTv() {
        if (!eu.bradshaw.seidr.ui.isTv(context)) return
        eu.bradshaw.seidr.MainActivity.nowPlayingDue = true
        val i = android.content.Intent(context, eu.bradshaw.seidr.MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            .putExtra("open", "nowplaying")
        runCatching { context.startActivity(i) }.onFailure { Log.i(Connect.TAG, "couldn't show Now Playing: $it") }
    }

    /** The session of music from one of the account's own devices: whoever's using this one stays, and it's their queue. */
    private var mine: GuestLogin? = null
    /** It's begun, and its queue is on its way: the one here isn't to win (or be shown) meanwhile. */
    private var expecting = false
    private val playingFor get() = mine ?: graph.guest.value

    /** The account's own choice goes round its devices by itself ([SyncedRules][eu.bradshaw.seidr.data.SyncedRules]). */
    private fun bePrivate(on: Boolean) { graph.guest.value = graph.guest.value?.copy(private = on) }

    /** Whether whoever's using this device is who [login]'s music is for, and has it in front of them (or would, on opening it). */
    private fun staysInUse(login: GuestLogin): Boolean {
        val p = graph.settings.active.value ?: return false
        val locked = graph.accounts.locks.of(p.id) != null && !ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        return OwnMusic.staysInUse(p, login, asking = graph.accounts.asking.value != null, locked = locked)
    }

    /**
     * This account's music, sent [from] another of its devices, plays here from now on, for them and [members]. Nobody's put
     * away: with someone else's login there's no library here, but this is theirs, and Now Playing opens over it as ever.
     */
    private fun startMine(login: GuestLogin, members: List<eu.bradshaw.seidr.share.Member>, from: String) {
        val over = connect.str(R.string.connect_taken_over, login.from, connect.name)
        endMine(over)
        mine = login
        expecting = true
        graph.own.session?.step(aside = true)
        graph.share.session?.leave()
        // What it was playing elsewhere stops there, unless that's the device taking it back.
        link?.let { l -> if (l.peer.id != from) l.send(RemoteOp.Release()); dropLink(l) }
        cast?.let { c -> endCast(c)?.let { adopt(it.copy(play = false)) } }
        local.pause()
        graph.share.session?.let { it.sweep(); it.adopt(members) }
        scope.launch { delay(EXPECT_MS); if (mine === login) expecting = false }
        idle = false
        watchEnd()
        Log.i(Connect.TAG, "playing this account's own from ${login.from}")
    }

    /** That's over, but for the queue: it's this account's, and stays. [reason] goes to the device that sent it. */
    internal fun endMine(reason: String?) {
        if (mine == null) return
        mine = null
        expecting = false
        ending?.cancel()
        ending = null
        idle = false
        tellEnded(reason)
        Log.i(Connect.TAG, "own session ended: $reason")
    }

    private fun tellEnded(reason: String?) = clients.toList().forEach { c ->
        c.post(ConnectMessage.Ended(reason.orEmpty()))
        c.close()
    }

    /** [login]'s music is about to play here, for them and [members]: whoever else's was stops, and whoever was using this device is put away. */
    private fun startSession(login: GuestLogin, members: List<eu.bradshaw.seidr.share.Member>) {
        ending?.cancel()
        endMine(connect.str(R.string.connect_taken_over, login.from, connect.name))
        endGuest(connect.str(R.string.connect_taken_over, login.from, connect.name), leaving = true)
        connect.lend()
        graph.accounts.makeWay()
        clearPlayback()
        graph.guest.value = login
        // Online or not decides whether streams are tried; check against this login.
        graph.scope.launch { runCatching { graph.client.strict.ping().ok() } }
        graph.share.session?.let { it.sweep(); it.adopt(members) }
        if (login.config.isKid) graph.scope.launch(Dispatchers.IO) { runCatching { graph.kids.fetchVisiting() }.onFailure { Log.w(Connect.TAG, "approved songs: $it") } }
        watchEnd()
        Log.i(Connect.TAG, "playing for ${login.config.username} from ${login.from}")
    }

    /** Stops playing for whoever sent this music, and forgets their login. [reason] goes to their device. [leaving]: someone's already on their way in. */
    fun endGuest(reason: String?, leaving: Boolean = false) {
        if (graph.guest.value == null) return
        ending?.cancel()
        ending = null
        graph.own.session?.guestLeaves()
        graph.share.session?.leave()
        tellEnded(reason)
        clearPlayback()
        graph.listening.leave()
        graph.live.reset()
        graph.guest.value = null
        // What their login fetched stays theirs.
        graph.client.clearCache()
        graph.library.clear()
        if (!leaving) { connect.handBack(); graph.accounts.guestGone() }
        Log.i(Connect.TAG, "session ended: $reason")
    }

    private var ending: kotlinx.coroutines.Job? = null
    private var idle = false

    private fun endLater(ms: Long) {
        ending?.cancel()
        ending = scope.launch { delay(ms); ending = null; endMine(null); endGuest(null) }
    }

    /** The queue's done (or never came): time for something else to be put on, and then the session is too. */
    private fun watchEnd() {
        val g = playingFor
        val now = g != null && (local.mediaItemCount == 0 || local.playbackState == Player.STATE_ENDED)
        if (now == idle && (ending != null || !now)) return
        idle = now
        if (g == null) return
        // Home Assistant's queue is on its way when there's none yet, so only its end counts.
        if (now) endLater(if (g.once && local.mediaItemCount > 0) ONCE_MS else IDLE_MS) else { ending?.cancel(); ending = null }
    }

    private fun clearPlayback() {
        local.stop()
        local.clearMediaItems()
    }

    private fun playLocal() {
        if (local.playbackState == Player.STATE_ENDED) local.seekTo(local.currentMediaItemIndex, 0)
        local.play()
    }

    private fun scheduleBroadcast() {
        if (broadcastQueued || clients.isEmpty()) return
        broadcastQueued = true
        // Posted, so a burst of changes (a shuffle rewrites the queue in steps) goes as one.
        scope.launch(Dispatchers.Main) { broadcastQueued = false; broadcast() }
    }

    private fun broadcast() = clients.forEach(::sendState)

    private fun sendState(c: Client) {
        val withQueue = c.sentVersion != version
        val queue = if (!withQueue) null else queueCache
            ?: (0 until local.mediaItemCount).map { local.getMediaItemAt(it).toEntry() }.also { queueCache = it }
        val v = volume.shown()
        c.post(ConnectMessage.State(
            ack = c.ack,
            version = version,
            queue = queue,
            index = local.currentMediaItemIndex,
            positionMs = local.currentPosition.coerceAtLeast(0),
            bufferedMs = local.bufferedPosition.coerceAtLeast(0),
            durationMs = local.duration.coerceAtLeast(0),
            playWhenReady = local.playWhenReady,
            playbackState = local.playbackState,
            repeat = local.repeatMode,
            shuffle = PlayerPrefs.shuffle(context),
            volume = v.level,
            maxVolume = v.max,
            volumeSteps = v.stepsOnly,
            session = c.session,
            members = graph.share.members.value,
            requests = graph.share.requests.value,
        ))
        c.sentVersion = version
        c.sentVolume = v.level
    }

    /** A controller connected to this device. */
    private inner class Client(val ch: ConnectChannel, val hello: ConnectMessage.Hello, val session: String) {
        var ack = 0L
        var sentVersion = -1
        var sentVolume = 0
        private val outbox = Channel<ConnectMessage>(Channel.UNLIMITED)

        fun start() = scope.launch(Dispatchers.IO) {
            try { for (m in outbox) ch.send(m) } catch (_: IOException) {} finally { ch.close() }
        }

        fun post(m: ConnectMessage) { outbox.trySend(m) }

        /** Sends what's queued, then hangs up. */
        fun close() { outbox.close() }

        /** Hangs up at once. */
        fun drop() { outbox.close(); scope.launch(Dispatchers.IO) { ch.close() } }
    }

    // --- Sender: links to other devices ----------------------------------------------

    private sealed interface Opened {
        class Yes(val link: Link) : Opened
        /** It answered, and it's over: what to tell the user, if anything. */
        class Over(val reason: String) : Opened
        data object No : Opened
    }

    /**
     * Connects to [peer] to play there as [session], which gets this login (a code
     * checked first if its key has changed). With [resume] it's playing it already: nothing's
     * asked of anyone, and the login isn't sent again.
     * Failures go to [onError] when it takes them, else to a toast; never with [resume].
     */
    private suspend fun openLink(peer: Peer, session: String, resume: Boolean = false, members: List<eu.bradshaw.seidr.share.Member> = emptyList(), onError: ((String) -> Boolean)? = null): Opened {
        fun fail(message: String): Opened { if (!resume && onError?.invoke(message) != true) connect.tell(message); return Opened.No }
        val config = graph.settings.server.value ?: return Opened.No
        val d = try {
            connect.dial(peer, ask = !resume) ?: return Opened.No
        } catch (e: IOException) {
            Log.i(Connect.TAG, "couldn't connect to ${peer.name}: $e")
            // Someone's signed in there since, so it's not playing this any more. Only if it's that device saying so: its key was checked,
            // and anything near can hang up, or claim to want another handshake.
            if (resume && e is RefusedException) return Opened.Over("")
            return fail(connect.dialError(peer, e))
        }
        if (d.hello.version < SESSION_VERSION) {
            d.ch.close()
            return fail(connect.str(R.string.connect_update_first, peer.name))
        }
        val sent = withContext(Dispatchers.IO) {
            val private = !graph.listening.sharing.value
            // Coming back, only the session counts: whoever's playing it has the login.
            val guest = if (resume) ConnectMessage.Guest("", "", "", session, resume = true, private = private) else ConnectMessage.Guest(
                config.url, config.username, config.password, session,
                theme = eu.bradshaw.seidr.ui.theme.portableTheme(graph.settings.theme.value, context), kidOf = config.kidOf, private = private, members = members)
            runCatching { d.ch.send(guest) }.isSuccess
        }
        if (!sent) { d.ch.close(); return fail(connect.str(R.string.connect_lost_connection, peer.name)) }
        val l = Link(peer, session, d.ch, d.socket, d.hello.version)
        l.start()
        val first = withTimeoutOrNull(FIRST_STATE_TIMEOUT_MS) { l.first.await() }
        l.over?.let { l.close(); if (!resume) fail(it); return Opened.Over(it) }
        if (first == null) { l.close(); return fail(connect.str(R.string.connect_no_answer, peer.name)) }
        return Opened.Yes(l)
    }

    /** The connection to a device this one controls. */
    private inner class Link(val peer: Peer, val session: String, private val ch: ConnectChannel, private val socket: Socket, val version: Int) {
        val player = RemotePlayer(graph, ::send, peer = peer)
        /** Null: it was [over] before it began. */
        val first = CompletableDeferred<ConnectMessage.State?>()
        var over: String? = null
        /** The last shuffle op sent: states that don't ack it yet still show the old flag. */
        var shuffleSeq = 0L
        private var seq = 0L
        private var closed = false
        val gone get() = closed
        private var heardAt = SystemClock.elapsedRealtime()
        /** Connected as far as anyone knows, but it should have said something by now: this phone was asleep. */
        val quiet get() = SystemClock.elapsedRealtime() - heardAt > 2 * HEARTBEAT_MS + 2_000
        /** Asked for while the connection was gone, for when it's back: only what still means the same by then. */
        val unsent = mutableListOf<RemoteOp>()

        private fun keep(op: RemoteOp) {
            when (op) {
                is RemoteOp.SetQueue -> unsent.clear()
                is RemoteOp.Play, is RemoteOp.Repeat, is RemoteOp.Shuffle, is RemoteOp.Private -> unsent.removeAll { it::class == op::class }
                is RemoteOp.Seek -> if (op.command !in SKIPS) return
                else -> return
            }
            unsent += op
        }

        /** No use any more, whatever the socket says. */
        fun drop() {
            if (closed) return
            closed = true
            scope.launch(Dispatchers.IO) { runCatching { socket.close() } }
        }

        private val outbox = Channel<ConnectMessage>(Channel.UNLIMITED)
        private val acks = mutableListOf<Pair<Long, CompletableDeferred<ConnectMessage.State>>>()

        fun start() {
            scope.launch(Dispatchers.IO) {
                try { for (m in outbox) ch.send(m) } catch (_: IOException) {} finally { ch.close() }
            }
            scope.launch(Dispatchers.IO) {
                try {
                    while (true) {
                        val msg = ch.receive()
                        withContext(Dispatchers.Main) { onMessage(msg) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    withContext(NonCancellable + Dispatchers.Main) {
                        if (!closed) { Log.i(Connect.TAG, "lost ${peer.name}: $e"); closed = true; first.complete(null); lost(this@Link) }
                    }
                }
            }
        }

        fun send(asked: RemoteOp): Long? {
            val op = checked(asked) ?: return null
            // Someone's using it, so it's worth another try now.
            if (closed) { if (link === this) { keep(op); comeBack() }; return null }
            val s = ++seq
            outbox.trySend(ConnectMessage.Op(s, op))
            return s
        }

        /** Sends [op] and waits for the state that acks it. */
        suspend fun request(op: RemoteOp, timeoutMs: Long = REQUEST_TIMEOUT_MS): ConnectMessage.State? {
            val s = send(op) ?: return null
            val d = CompletableDeferred<ConnectMessage.State>()
            acks += s to d
            return withTimeoutOrNull(timeoutMs) { d.await() }
        }

        private fun onMessage(msg: ConnectMessage) {
            if (closed) return
            heardAt = SystemClock.elapsedRealtime()
            when (msg) {
                is ConnectMessage.State -> {
                    if (link === this) graph.share.session?.mirror(msg.members.orEmpty(), msg.requests)
                    player.update(msg)
                    first.complete(msg)
                    if (link === this && msg.ack >= shuffleSeq) setShuffleFlag(msg.shuffle)
                    val done = acks.filter { it.first <= msg.ack }
                    acks.removeAll(done)
                    done.forEach { it.second.complete(msg) }
                }
                is ConnectMessage.Ended -> if (first.isCompleted) ended(this, msg.reason) else { over = msg.reason; first.complete(null) }
                else -> {}
            }
        }

        /** Says what's queued, then hangs up. */
        fun close() {
            if (closed && outbox.isClosedForSend) return
            closed = true
            outbox.close()
            player.detach()
            acks.forEach { it.second.cancel() }
            acks.clear()
            // In case the writer is stuck on a dead peer.
            scope.launch { delay(2_000); runCatching { socket.close() } }
        }
    }

    /** The host ended the link on purpose: no retries; the music comes back here, paused. */
    private fun ended(l: Link, reason: String) {
        if (link !== l) { l.close(); return }
        val state = l.player.state
        val queue = l.player.queue
        val meant = l.unsent.firstNotNullOfOrNull { it as? RemoteOp.SetQueue }
        dropLink(l)
        if (meant != null) adopt(meant.copy(play = false))
        else if (state != null && queue.isNotEmpty()) adopt(state.copy(positionMs = l.player.positionNow()), queue, play = false)
        if (reason.isNotBlank()) connect.tell(reason)
    }

    /** [op] without the songs that may not be sent from here; null if there's nothing left of it. */
    private fun checked(op: RemoteOp): RemoteOp? = when (op) {
        is RemoteOp.SetQueue -> if (op.entries.none { blocked(it.songId) }) op else {
            val kept = op.entries.filterNot { blocked(it.songId) }
            // The song to start with, or the next that may play.
            val start = op.entries.drop(op.index).firstOrNull { !blocked(it.songId) }
            if (kept.isEmpty()) null else op.copy(entries = kept, index = kept.indexOfFirst { it.key == start?.key }.coerceAtLeast(0),
                positionMs = if (start?.key == op.entries.getOrNull(op.index)?.key) op.positionMs else 0)
        }
        is RemoteOp.Add -> op.entries.filterNot { blocked(it.songId) }.takeIf { it.isNotEmpty() }?.let { op.copy(entries = it) }
        else -> op
    }

    private var returning: kotlinx.coroutines.Job? = null

    /**
     * The connection has gone, but not the session: this phone slept, or the Wi-Fi did.
     * It's tried again for as long as it takes while nobody's looking; with the app on
     * screen and no answer for a while, the music comes back here, paused where it was.
     */
    private fun lost(l: Link) {
        if (link !== l || returning?.isActive == true) return
        returning = scope.launch {
            var wait = RETRY_MS
            var seen = 0
            while (link === l) {
                withTimeoutOrNull(wait) { hurry.receive() }
                if (link !== l) return@launch
                when (val o = openLink(connect.whereabouts(l.peer), l.session, resume = true)) {
                    is Opened.Yes -> { if (link === l) use(o.link) else o.link.close(); return@launch }
                    is Opened.Over -> { ended(l, o.reason); return@launch }
                    Opened.No -> {}
                }
                val looking = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                seen = if (looking) seen + 1 else 0
                if (seen >= TRIES) { ended(l, connect.str(R.string.connect_lost_connection, l.peer.name)); return@launch }
                wait = if (looking) RETRY_MS else (wait * 2).coerceIn(RETRY_MS, RETRY_FAR_MS)
            }
        }
    }
    private val hurry = Channel<Unit>(Channel.CONFLATED)

    /** The app's on screen again, or in use: straight back to a session whose connection has gone. */
    fun comeBack() {
        val l = link ?: return
        if (l.quiet) l.drop()
        if (l.gone) { lost(l); hurry.trySend(Unit) }
    }

    /** Asks the device playing for something, if this one sent it there. */
    fun tellHost(op: RemoteOp) { link?.send(op) }

    /** The app stopped while its music played on another device: it's still playing there, or it isn't and this says nothing. */
    private suspend fun pickUp() {
        val c = connect.casting ?: return
        if (c.account != graph.settings.active.value?.id) { connect.casting = null; return }
        if (c.callsBack) connect.callsBack += c.peer.id
        for (attempt in 1..TRIES) {
            when (val o = openLink(connect.whereabouts(c.peer), c.session, resume = true)) {
                is Opened.Yes -> {
                    // Something else was started here, or sent elsewhere, meanwhile.
                    if (link == null && cast == null && !local.playWhenReady && connect.casting == c) use(o.link) else o.link.close()
                    return
                }
                is Opened.Over -> break
                Opened.No -> delay(RETRY_MS)
            }
        }
        if (link == null && connect.casting == c) connect.casting = null
    }

    private companion object {
        const val HEARTBEAT_MS = 5_000L
        const val HANDSHAKE_TIMEOUT_MS = 5_000
        /** For the whole of what a caller has to say before it's let in; a slow TV may still be working out its key. */
        const val DOOR_MS = 15_000L
        /** The server's answer to a sign-in, once it's allowed. */
        const val SIGN_IN_CHECK_MS = 90_000L
        /** For one session at once. */
        const val LINES = 4
        const val FIRST_STATE_TIMEOUT_MS = 5_000L
        const val REQUEST_TIMEOUT_MS = 3_000L
        val SKIPS = setOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        const val RETRY_MS = 1_500L
        const val RETRY_FAR_MS = 60_000L
        /** With the app on screen. */
        const val TRIES = 5
        /** After the last song, to put something else on. */
        const val IDLE_MS = 5 * 60_000L
        const val ONCE_MS = 1_500L
        /** For the queue to follow the session it's for. */
        const val EXPECT_MS = 10_000L

        /** How long a sender's login may take to check before it's taken on trust. */
        const val LOGIN_CHECK_MS = 3_000L

        /** Subsonic's and OpenSubsonic's ways of refusing a login. */
        val LOGIN_ERRORS = 40..44
    }
}
