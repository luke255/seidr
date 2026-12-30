package eu.bradshaw.seidr.connect

import android.app.Application
import eu.bradshaw.seidr.data.addresses
import eu.bradshaw.seidr.data.apart
import eu.bradshaw.seidr.data.isNumericAddress
import eu.bradshaw.seidr.data.nameOrder
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import androidx.annotation.StringRes
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.KidLogin
import eu.bradshaw.seidr.data.OwnSecret
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.data.Secrets
import eu.bradshaw.seidr.data.ServerConfig
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.Settings
import eu.bradshaw.seidr.ui.isTv
import eu.bradshaw.seidr.ui.pair.deviceName
import eu.bradshaw.seidr.vis.xr.XrVisualiserActivity
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.util.UUID

/**
 * Who this device is playing for: the login another device sent with its music. In
 * memory only: gone when the session is, or on restart. [from] names the sending
 * device; [theme] is its colour.
 */
data class GuestLogin(
    val config: ServerConfig, val from: String, val theme: String?,
    /** See [ConnectMessage.Guest]. */
    val session: String, val private: Boolean = false, val once: Boolean = false, val open: Boolean = false,
)

/**
 * Seiðr Connect, app side: who this device is, which other devices are on
 * the network (mDNS: same account, plus signed-out ones), and which one is
 * playing. The work of playing on or controlling another device is
 * [ConnectSession]'s, which lives in PlaybackService and registers itself here.
 */
class Connect(
    private val app: Application,
    private val settings: Settings,
    /** The key of a device of whoever's using this one, by id, as their list has it (`DeviceKeys`). */
    private val listedKey: (id: String) -> String?,
    /** What someone's devices share besides the password (`ConnectSecret`), and when that may have changed. */
    private val secretOf: (Profile) -> OwnSecret,
    secretChanges: Flow<Int>,
    private val startService: () -> Unit,
) {
    private val prefs = app.getSharedPreferences("connect", Context.MODE_PRIVATE)
    private val secrets = Secrets(app, legacy = prefs)
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Stable per install. */
    val deviceId: String = prefs.getString("id", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("id", it).apply() }

    val name: String get() = deviceName(app).trim()

    val kind: String = when {
        isTv(app) -> Peer.KIND_TV
        XrVisualiserActivity.available(app) -> Peer.KIND_HEADSET
        else -> Peer.KIND_PHONE
    }

    /** The account key: signed out, being derived (slow on purpose), or ready. */
    private sealed interface AccountKey {
        data object SignedOut : AccountKey
        data object Deriving : AccountKey
        /** [own] is null until the server's been asked for the rest of it: meanwhile it's nobody's own device, but plays on others and takes guests. */
        class Ready(val own: OwnKeys?, val oldTag: String) : AccountKey
    }
    private fun ready(key: ByteArray, secret: OwnSecret) = AccountKey.Ready(
        when (secret) {
            OwnSecret.Unknown -> null
            OwnSecret.None -> ConnectKeys.own(key, null)
            is OwnSecret.Kept -> ConnectKeys.own(key, secret.bytes)
        },
        ConnectKeys.oldTag(key),
    )
    private val keyState = MutableStateFlow(
        settings.active.value?.let { p -> storedKey(p.config)?.let { ready(it, secretOf(p)) } ?: AccountKey.Deriving } ?: AccountKey.SignedOut,
    )

    /**
     * The key derived for this login before, kept encrypted ([Secrets]) with
     * the login's id: deriving takes ~5 s on a slow TV, so it's done once per
     * sign-in, not on every start.
     */
    private fun storedKey(s: ServerConfig): ByteArray? {
        val (id, key) = (secrets.read(keyName(s)) ?: secrets.read("account_key"))?.split(':')?.takeIf { it.size == 2 } ?: return null
        if (id != b64(ConnectKeys.loginId(s.username, s.password))) return null
        return runCatching { Base64.decode(key, Base64.NO_WRAP) }.getOrNull()?.takeIf { it.size == 32 }
    }

    /** Each account signed in here has its own, so switching back doesn't derive it again. */
    private fun keyName(s: ServerConfig) = "account_key:" + eu.bradshaw.seidr.data.api.SubsonicClient.md5(b64(ConnectKeys.loginId(s.username, s.password)))

    /** [s] signed out of this device: its key goes too. */
    fun forget(s: ServerConfig) {
        secrets.write(keyName(s), null)
        if (storedKey(s) != null) secrets.write("account_key", null)
        if (lent?.first == s) main.launch { handBack() }
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    private var deriving: Pair<ServerConfig, Deferred<ByteArray>>? = null

    /** Someone's signed in, and their key's been derived. */
    private val account: AccountKey.Ready? get() = keyState.value as? AccountKey.Ready

    /** What shows this is one of the account's own, waiting out a derivation in progress. Null when signed out, and until the server's been asked. */
    internal suspend fun awaitOwn(): OwnKeys? =
        when (val k = keyState.first { it != AccountKey.Deriving }) {
            is AccountKey.Ready -> k.own
            else -> lent?.second
        }

    /** While this plays for somebody else: the account that was in use, whose own devices can still find it and take it back. */
    @Volatile private var lent: Pair<ServerConfig, OwnKeys>? = null

    /** Whoever's using this is about to be put away for somebody's music. Main thread. */
    internal fun lend() {
        val config = settings.server.value ?: return
        lent = account?.own?.let { config to it }
    }

    /** That's over. Main thread. */
    internal fun handBack() {
        if (lent == null) return
        lent = null
        if (wantedPort > 0) advertise(wantedPort)
    }

    init {
        // PBKDF2 takes up to a second on a slow TV: never on the main thread, once per login.
        // Dispatched (not immediate), so it starts after the rest of this class is set up.
        main.launch(Dispatchers.Main) {
            combine(settings.active, secretChanges) { p, _ -> p?.let { it.config to secretOf(it) } }.distinctUntilChanged().collectLatest { who ->
                val (s, secret) = who ?: (null to OwnSecret.Unknown)
                if (s == null) {
                    keyState.value = AccountKey.SignedOut
                } else {
                    val stored = storedKey(s)
                    if (stored != null) {
                        keyState.value = ready(stored, secret)
                    } else {
                        keyState.value = AccountKey.Deriving
                        // The secret may come meanwhile, and that shouldn't start it again.
                        val work = deriving?.takeIf { it.first == s } ?: (s to main.async(Dispatchers.Default) {
                            val started = android.os.SystemClock.elapsedRealtime()
                            ConnectKeys.account(s.username, s.password)
                                .also { Log.i(TAG, "account key derived in ${android.os.SystemClock.elapsedRealtime() - started} ms") }
                        }).also { deriving = it }
                        val key = work.second.await()
                        deriving = null
                        secrets.write(keyName(s), b64(ConnectKeys.loginId(s.username, s.password)) + ":" + b64(key))
                        keyState.value = ready(key, secret)
                    }
                }
                if (s != null) lent = null
                // Advertising and discovery wait for the key; catch them up.
                if (wantedPort > 0) advertise(wantedPort)
                if (discoveryWanted) startDiscovery()
                // Whose each device is depends on who's asking.
                for ((name, info) in infos.toMap()) resolved(name, info)
            }
        }
    }

    init {
        main.launch(Dispatchers.Main) {
            settings.anyonePlays.drop(1).collect { if (wantedPort > 0) advertise(wantedPort) }
        }
    }

    /** This install's long-term key, which devices that play here remember ([changed]). */
    val identity: KeyPair by lazy {
        val f = KeyFactory.getInstance("EC")
        runCatching {
            val pub = Base64.decode(prefs.getString("identity_pub", null)!!, Base64.NO_WRAP)
            val priv = Base64.decode(secrets.read("identity_priv")!!, Base64.NO_WRAP)
            KeyPair(f.generatePublic(X509EncodedKeySpec(pub)), f.generatePrivate(PKCS8EncodedKeySpec(priv)))
        }.getOrElse {
            ConnectKeys.newKeyPair().also {
                prefs.edit().putString("identity_pub", Base64.encodeToString(it.public.encoded, Base64.NO_WRAP)).apply()
                secrets.write("identity_priv", Base64.encodeToString(it.private.encoded, Base64.NO_WRAP))
            }
        }
    }

    private val keys = HostKeys({ prefs.getString("host:$it", null) }, { id, key -> prefs.edit().putString("host:$id", key).apply() }, listedKey)

    private val _devices = MutableStateFlow<List<Peer>>(emptyList())
    /** Other devices on the same network: signed in as this user, or signed out ([Peer.guest]). */
    val devices: StateFlow<List<Peer>> = _devices.asStateFlow()

    internal val _active = MutableStateFlow<Peer?>(null)
    /** The device this one is controlling; null while playback is here. */
    val active: StateFlow<Peer?> = _active.asStateFlow()

    internal val _connecting = MutableStateFlow<String?>(null)
    /** Id of a device being switched to. */
    val connecting: StateFlow<String?> = _connecting.asStateFlow()

    /** A code to compare before signing a device in, or trusting one that's changed; the UI shows it and answers. */
    /** [signingInAs]: the account a sign-in hands over (a kid's, or null for this device's own). */
    class Check(val peer: Peer, val code: String, val signingIn: Boolean, val signingInAs: String? = null) {
        internal val answer = CompletableDeferred<Boolean>()
        fun confirm() { answer.complete(true) }
        fun cancel() { answer.complete(false) }
    }

    private val _check = MutableStateFlow<Check?>(null)
    /** Controller side: a code waiting for the user to compare it with the other screen. */
    val check: StateFlow<Check?> = _check.asStateFlow()

    /** The code this (signed-out) device is showing, and who to compare it with. */
    data class ShownCode(val code: String, val from: String, internal val token: Any = Any())

    internal val _shown = MutableStateFlow<ShownCode?>(null)
    /** Host side: a code to show while a controller checks it. */
    val shown: StateFlow<ShownCode?> = _shown.asStateFlow()

    /**
     * Host side, signed out: another device wants to sign this one in. Nothing
     * is saved (or even tried) until someone here says yes.
     */
    class SignInRequest(val from: String, val username: String, val server: String, val kid: Boolean) {
        internal val answer = CompletableDeferred<Boolean>()
        fun allow() { answer.complete(true) }
        fun deny() { answer.complete(false) }
    }

    internal val _signInRequest = MutableStateFlow<SignInRequest?>(null)
    /** A sign-in waiting for this device's answer. */
    val signInRequest: StateFlow<SignInRequest?> = _signInRequest.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Things to tell the user ("Lost connection to …"). */
    val messages: SharedFlow<String> = _messages.asSharedFlow()
    internal fun tell(message: String) { _messages.tryEmit(message) }

    /** User-facing text in this device's language (these go to the UI, or over the wire to another device). */
    internal fun str(@StringRes id: Int, vararg args: Any): String = app.getString(id, *args)

    @Volatile internal var session: ConnectSession? = null
        set(value) { field = value; sessionUp.value = value != null }
    private val sessionUp = MutableStateFlow(false)

    /** Signed-out side: stops playing for whoever sent music here, and forgets their login. */
    fun disconnectGuest() {
        main.launch { session?.endGuest(str(R.string.connect_peer_disconnected, name)) }
    }

    sealed interface SignInResult {
        data object Done : SignInResult
        data object Cancelled : SignInResult
        data class Failed(val message: String) : SignInResult
    }

    /**
     * Signs a signed-out [peer] in, once its code checks out: with this
     * device's login, or [kid]'s (a kid's login stays a kid's either way).
     */
    suspend fun signIn(peer: Peer, kid: KidLogin? = null): SignInResult {
        val own = settings.server.value ?: return SignInResult.Failed(str(R.string.connect_not_signed_in))
        val config = if (kid == null) own else ServerConfig(own.url, kid.username, kid.password, kidOf = own.username, guest = kid.guest)
        val d = try {
            dial(peer, ask = true, signingIn = true, signingInAs = kid?.username) ?: return SignInResult.Cancelled
        } catch (e: IOException) {
            return SignInResult.Failed(dialError(peer, e))
        }
        if (config.isKid && d.hello.version < KIDS_VERSION) {
            d.ch.close()
            return SignInResult.Failed(str(R.string.connect_update_for_kids, peer.name))
        }
        return withContext(Dispatchers.IO) {
            try {
                d.ch.send(ConnectMessage.SignIn(config.url, config.username, config.password, config.kidOf, config.guest))
                // Someone there allows it, then it pings the server, then it answers.
                d.socket.soTimeout = SIGN_IN_TIMEOUT_MS
                when (val r = d.ch.receive()) {
                    is ConnectMessage.SignedIn -> r.error?.let { SignInResult.Failed(it) } ?: SignInResult.Done
                    else -> SignInResult.Failed(str(R.string.connect_no_answer, peer.name))
                }
            } catch (e: IOException) {
                SignInResult.Failed(str(R.string.connect_lost_why, peer.name, e.message.toString()))
            } finally {
                d.ch.close()
            }
        }
    }

    sealed interface LockResult {
        /** [account]'s lock is off on [device]. */
        data class Off(val account: String, val device: String) : LockResult
        data object Cancelled : LockResult
        data class Failed(val message: String) : LockResult
    }

    /**
     * Takes the lock off on [peer], where a code's been forgotten, as [me], who's using this device
     * (and may: `LockReset.mayAllow`). [lists]: the server's. [confirm]: whether they want to, once it's known whose lock it is and where.
     */
    suspend fun takeLockOff(peer: Peer, me: Profile, lists: suspend () -> List<Playlist>, confirm: suspend (account: String, device: String) -> Boolean): LockResult = withContext(Dispatchers.IO) {
        val known = lists()
        val socket = try {
            connectTo(peer) ?: throw IOException("unreachable")
        } catch (e: IOException) {
            return@withContext LockResult.Failed(dialError(peer, e))
        }
        try {
            // It may have to ask the server first.
            socket.soTimeout = LOCK_ANSWER_TIMEOUT_MS
            socket.tcpNoDelay = true
            val outcome = LockCall.ask(ConnectChannel.meet(socket, identity), peer.id, me.username.trim(), known, System::currentTimeMillis) { account, device ->
                withTimeoutOrNull(LOCK_ASK_TIMEOUT_MS) { confirm(account, device.ifBlank { peer.name }) } ?: false
            }
            when (outcome) {
                is LockCall.Outcome.Off -> LockResult.Off(outcome.account, outcome.device.ifBlank { peer.name })
                is LockCall.Outcome.Refused -> LockResult.Failed(outcome.why)
                LockCall.Outcome.Cancelled -> LockResult.Cancelled
                LockCall.Outcome.Unknown -> LockResult.Failed(str(R.string.connect_lock_unknown, peer.name))
            }
        } catch (e: IOException) {
            Log.i(TAG, "couldn't take the lock off on ${peer.name}: $e")
            LockResult.Failed(str(R.string.connect_lost_connection, peer.name))
        } finally {
            runCatching { socket.close() }
        }
    }

    /** A channel to another device, greeted. */
    internal class Dialled(val socket: Socket, val ch: ConnectChannel, val hello: ConnectMessage.Hello)

    /**
     * Connects to [peer] and says hello. A code is compared (with [ask]) if a
     * guest host's key has [changed][HostKeys.changed], and always when [signingIn]; null if the user cancels.
     * Without [ask], a guest host has to have the key it's known by.
     * Throws IOException when it can't get through.
     */
    internal suspend fun dial(peer: Peer, ask: Boolean, signingIn: Boolean = false, signingInAs: String? = null, visit: Boolean = false): Dialled? {
        if (settings.server.value == null) throw IOException("not signed in")
        if (peer.old && !peer.guest) throw OldDeviceException()
        val own = if (peer.guest) null else awaitOwn() ?: throw IOException("the server hasn't been asked for the account's secret yet")
        val (socket, ch, hello) = withContext(Dispatchers.IO) {
            val socket = connectTo(peer) ?: throw IOException("unreachable")
            try {
                socket.soTimeout = READ_TIMEOUT_MS
                socket.tcpNoDelay = true
                val ch = if (own == null) ConnectChannel.dialGuest(socket) else ConnectChannel.open(socket, own, isHost = false)
                // Signing in always shows the code: it leaves the password there for good.
                val check = ch.guest?.let { signingIn || keys.changed(peer.id, it.hostKey) } ?: false
                if (!ask && ch.guest?.let { keys.isIt(peer.id, it.hostKey) } == false) throw IOException("its key isn't the one it's known by")
                ch.send(ConnectMessage.Hello(deviceId, name, version = PROTOCOL_VERSION, verify = check, visit = visit, key = publicKey.takeIf { ch.guest == null }))
                val hello = ch.hello()
                // While it plays for this one it's called as a guest ([whereabouts]), and then only its key tells it from anything else near.
                if (ch.guest == null && !keys.heard(peer.id, hello)) throw IOException("it isn't the device its advert said")
                Triple(socket, ch, hello)
            } catch (e: IOException) {
                runCatching { socket.close() }
                throw e
            }
        }
        val g = ch.guest
        if (g != null && (signingIn || keys.changed(peer.id, g.hostKey))) {
            val c = Check(peer, g.code, signingIn, signingInAs)
            _check.value = c
            val ok = try {
                withTimeoutOrNull(CHECK_TIMEOUT_MS) { c.answer.await() } ?: false
            } finally {
                if (_check.value === c) _check.value = null
            }
            if (!ok) { ch.close(); return null }
        }
        if (g != null) keys.remember(peer.id, g.hostKey)
        return Dialled(socket, ch, hello)
    }

    /**
     * Says [message] to this person's other devices on the Wi-Fi, as far as they're
     * known (only while the app's on screen) and listening. Whatever it's about has
     * another way to get there. [to]: only that one, by id.
     */
    internal fun tellMine(message: ConnectMessage, to: String? = null) {
        for (peer in devices.value.filter { !it.guest && !it.cast && !it.old && (to == null || it.id == to) }) main.launch(Dispatchers.IO) {
            try {
                val d = dial(peer, ask = false, visit = true) ?: return@launch
                try { d.ch.send(message) } finally { d.ch.close() }
            } catch (e: IOException) {
                Log.i(TAG, "couldn't tell ${peer.name}: $e")
            }
        }
    }

    /**
     * A line straight to the device whose queue this one has joined, if it's on the
     * same Wi-Fi. Null if it isn't, or won't have it: the server carries on.
     */
    internal suspend fun dialShare(deviceId: String, session: String, hostKey: String): ConnectChannel? {
        val peer = nearby[deviceId] ?: return null
        return withContext(Dispatchers.IO) {
            val socket = runCatching { connectTo(peer) }.getOrNull() ?: return@withContext null
            try {
                socket.soTimeout = READ_TIMEOUT_MS
                socket.tcpNoDelay = true
                ConnectChannel.dialShare(socket, session, identity, Base64.decode(hostKey, Base64.NO_WRAP)).also { socket.soTimeout = 0; socket.keepAlive = true }
            } catch (e: Exception) {
                runCatching { socket.close() }
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.i(TAG, "no direct line to ${peer.name}: $e")
                null
            }
        }
    }

    /**
     * Where [peer] is now. With a session on it, nobody's signed in there, whoever's it is, so it's
     * called as a guest. With no key to know it by, it has to show it knows the account instead.
     */
    internal fun whereabouts(peer: Peer): Peer = (nearby[peer.id]?.copy(name = peer.name) ?: peer).copy(guest = keys.knows(peer.id))

    /** What this device was last playing on, and the session: to pick up again after a restart. */
    @kotlinx.serialization.Serializable
    internal data class Casting(val peer: Peer, val session: String, val account: String, val callsBack: Boolean = false)
    internal var casting: Casting?
        get() = prefs.getString("casting", null)?.let { runCatching { kotlinx.serialization.json.Json.decodeFromString(Casting.serializer(), it) }.getOrNull() }
        set(value) { prefs.edit().putString("casting", value?.let { kotlinx.serialization.json.Json.encodeToString(Casting.serializer(), it) }).apply() }

    /** This device's long-term public key, as others' lists and [dialShare] have it. */
    internal val publicKey: String by lazy { b64(identity.public.encoded) }

    /** [publicKey], as `DeviceKeys` has it. */
    internal val fingerprint: String by lazy { ConnectKeys.fingerprint(identity.public.encoded) }

    /**
     * Nothing says [peer] is what its name says: it's never been played on from here, and isn't one of this person's own
     * ([HostKeys.knows]). Playing there hands it a login, so the list marks it: a TV used for years that says so is worth a second look.
     */
    fun isNew(peer: Peer): Boolean = peer.guest && !keys.knows(peer.id)

    /** What to tell the user when [dial] fails. */
    internal fun dialError(peer: Peer, e: IOException): String = when (e) {
        is WrongAccountException -> str(R.string.connect_peer_other_account, peer.name)
        is OldDeviceException -> str(R.string.connect_update_first, peer.name)
        is SignedInOrOutException, is RefusedException -> str(R.string.connect_peer_changed, peer.name)
        is KeptOutException -> str(R.string.connect_firewalled, peer.name)
        else -> str(R.string.connect_peer_unreachable, peer.name)
    }

    /** By the first of its addresses that answers, or by a call back from it, if a firewall is in the way ([CallBack]). */
    private fun connectTo(peer: Peer): Socket? = CallBack.connect(peer.hosts, peer.port, peer.id in callsBack) { request, port -> askBack(peer, request, port) }

    /** Asks [peer] to call [port] here, until it's closed. */
    private fun askBack(peer: Peer, request: String, port: Int): java.io.Closeable? {
        if (!lanAllowed()) return null
        Log.i(TAG, "${peer.name} can't be called: asking it to call back")
        val info = NsdServiceInfo().apply {
            serviceName = request
            serviceType = CallBack.SERVICE_TYPE
            this.port = port
            setAttribute("to", peer.id)
            setAttribute("c", request)
        }
        val listener = Registration(CallBack.SERVICE_TYPE)
        // On its own, as the account's advert is.
        val asks = runCatching { app.apart().getSystemService(NsdManager::class.java).also { it.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) } }
            .onFailure { Log.w(TAG, "can't ask to be called back", it) }.getOrNull() ?: return null
        return java.io.Closeable { runCatching { asks.unregisterService(listener) } }
    }

    /**
     * Moves playback to [peer], or back here when it's null (or this device).
     * A failure goes to [onError] if it returns true (it showed it), else to a toast.
     */
    fun playOn(peer: Peer?, onError: ((String) -> Boolean)? = null) {
        main.launch {
            val s = session ?: run {
                startService()
                withTimeoutOrNull(5_000) { sessionUp.first { it } }
                session
            } ?: return@launch str(R.string.connect_playback_not_ready).let { if (onError?.invoke(it) != true) tell(it) }
            s.playOn(peer?.takeIf { it.id != deviceId }, onError)
        }
    }

    // --- Advertising ----------------------------------------------------------------

    private val nsd = app.getSystemService(NsdManager::class.java)
    /**
     * Advertising has its own [NsdManager] (one per context), so its own place in
     * the queue: Android 14 refuses to register a service for a client that already
     * has ten requests open, and discovery holds one for every device and speaker it
     * finds. Sharing one, a switch of account in a house full of speakers took the
     * old advert down and couldn't put the new one up.
     */
    private val advertiser = app.apart().getSystemService(NsdManager::class.java)
    private var registration: NsdManager.RegistrationListener? = null

    /**
     * Android 17 shows a system device picker to apps that use mDNS without
     * "Nearby devices" (ACCESS_LOCAL_NETWORK). Connect waits for the
     * permission instead (`PermissionAsk.NEARBY`), and for a sign-in.
     */
    private fun lanAllowed(): Boolean = android.os.Build.VERSION.SDK_INT < 37 ||
        app.checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** The port last asked to be advertised, for [onLanGranted]. */
    private var wantedPort = 0

    /** "Nearby devices" was just granted: start what [lanAllowed] held back. */
    fun onLanGranted() {
        if (wantedPort > 0) advertise(wantedPort)
        startDiscovery()
    }

    /** The account picker is up: anyone may play here, whoever was last in use. */
    @Volatile internal var welcoming = false
        private set

    /** Anyone may play here: it's nobody's, the picker's up, or the setting says so. */
    internal val open: Boolean get() = welcoming || settings.anyonePlays.value || settings.profiles.value.isEmpty()

    internal fun welcome(anyone: Boolean) {
        if (welcoming == anyone) return
        welcoming = anyone
        if (wantedPort > 0) advertise(wantedPort)
    }

    /** Others on this Wi-Fi can find this device at all (Android 17 asks for a permission first). */
    val findable: Boolean get() = lanAllowed()

    /** "Forgot your code?" is open here: another device may take the lock off meanwhile ([LockCall]). */
    @Volatile internal var forgotten: Forgotten? = null
        private set

    /** [p]'s "Forgot your code?" has opened; [forgetNoMore] when it closes. Main thread. */
    fun forgot(p: Profile): Forgotten = Forgotten(p).also {
        forgotten = it
        if (wantedPort > 0) advertise(wantedPort)
    }

    fun forgetNoMore(f: Forgotten) {
        if (forgotten !== f) return
        forgotten = null
        if (wantedPort > 0) advertise(wantedPort)
    }

    /**
     * Announces this device's server on [port]: tagged with the account, and
     * signed out (or [open]) as a guest anyone can use. Again after a sign-in or out.
     */
    fun advertise(port: Int) {
        unregister()
        wantedPort = port
        if (!lanAllowed()) return
        // Not as a guest while a sign-in's key is still being derived: init advertises once it's ready.
        if (keyState.value == AccountKey.Deriving) return
        val whose = Advert.of(account?.own, lent?.second, signedIn = account != null, open = open, welcoming = welcoming, forgot = forgotten != null)
        val info = NsdServiceInfo().apply {
            serviceName = "Seiðr ${deviceId.take(8)}"
            serviceType = SERVICE_TYPE
            this.port = port
            setAttribute("id", deviceId)
            setAttribute("n", name.trim().take(60))
            setAttribute("k", kind)
            for ((k, v) in whose) setAttribute(k, v)
            emulatorLanHost?.let { setAttribute("h", it) }
        }
        val listener = Registration("port $port")
        registration = listener
        runCatching { advertiser.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { Log.w(TAG, "advertising failed", it); registration = null }
    }

    /** Only says how it went. */
    private class Registration(private val what: String) : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) { Log.i(TAG, "advertised as ${info.serviceName}: $what") }
        override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) { Log.w(TAG, "advertising failed: $error ($what)") }
        override fun onServiceUnregistered(info: NsdServiceInfo) {}
        override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
    }

    /** Stops advertising for good (the service is going). */
    fun unadvertise() {
        wantedPort = 0
        unregister()
    }

    private fun unregister() {
        registration?.let { runCatching { advertiser.unregisterService(it) } }
        registration = null
    }

    // --- Discovery (while the app is on screen) ------------------------------------

    private var discovery: NsdManager.DiscoveryListener? = null
    private var castFound = emptyList<Peer>()
    private val watcher = ServiceWatcher(app, nsd)
    private val casts = eu.bradshaw.seidr.cast.CastDiscovery(nsd, watcher, app.mainExecutor) { castFound = it; publish() }
    /** Per service name: the resolver watching it, and the device it resolved to. */
    private val watching = mutableMapOf<String, ServiceWatcher.Watch>()
    private val found = mutableMapOf<String, Peer>()
    /** What each last said, to go over again when the account changes. */
    private val infos = mutableMapOf<String, NsdServiceInfo>()
    /** Every Seiðr on the network, whoever is signed in, by its id: for [dialShare]. */
    private val nearby = java.util.concurrent.ConcurrentHashMap<String, Peer>()

    /** The ids of those that call back when they're asked to ([CallBack]). */
    internal val callsBack: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Ids by service name, of those there now. */
    private val ids = mutableMapOf<String, String>()
    private val _around = MutableStateFlow<Set<String>>(emptySet())
    /** The Seiðr devices on this Wi-Fi, anyone's, while the app's on screen: only their queues can be joined (or those Bluetooth finds). */
    val around: StateFlow<Set<String>> = _around.asStateFlow()

    /** Discovery was asked for and not stopped: start it once the account key is ready. */
    private var discoveryWanted = false

    fun startDiscovery() = main.launch {
        discoveryWanted = true
        session?.comeBack()
        if (discovery != null || account == null || !lanAllowed()) return@launch
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "discovery failed: $errorCode")
                main.launch { discovery = null }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) { main.launch { watch(info) } }
            override fun onServiceLost(info: NsdServiceInfo) { main.launch { forget(info.serviceName) } }
        }
        discovery = listener
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { Log.w(TAG, "discovery failed", it); discovery = null }
        // Kids too: speakers fetch through CastRelay, which keeps to their rules.
        casts.start()
    }

    fun stopDiscovery() = main.launch {
        discoveryWanted = false
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
        watching.keys.toList().forEach(::forget)
        casts.stop()
    }

    private fun watch(info: NsdServiceInfo) {
        val name = info.serviceName
        if (name in watching) return
        watcher.watch(info, updated = { resolved(name, it) }, lost = { infos.remove(name); found.remove(name); gone(name); publish() },
            failed = { watching.remove(name) })
            ?.let { watching[name] = it }
    }

    private fun resolved(name: String, info: NsdServiceInfo) {
        if (name !in watching) return
        infos[name] = info
        val attrs = info.attributes
        fun attr(k: String) = attrs[k]?.decodeToString()
        val id = attr("id")
        val who = account
        val hosts = (listOfNotNull(attr("h")?.takeIf(::isNumericAddress)) +
            info.addresses.sortedBy { if (it is Inet4Address) 0 else 1 }.mapNotNull { it.hostAddress?.substringBefore('%') }).distinct()
        if (id != null && id != deviceId && hosts.isNotEmpty() && info.port > 0)
            nearby[id] = Peer(id, attr("n").orEmpty(), hosts, info.port, attr("k") ?: Peer.KIND_PHONE).also { ids[name] = id; _around.value = ids.values.toSet() }
        if (id != null) { if (attr("b") == "1") callsBack += id else callsBack -= id }
        val whose = who?.let { Advert.whose(attr("a"), attr("g"), it.own, it.oldTag) }
        if (id == null || id == deviceId || whose == null || hosts.isEmpty() || info.port <= 0) {
            found.remove(name)
        } else {
            found[name] = Peer(
                id, attr("n").orEmpty().ifBlank { str(R.string.connect_device_fallback) }, hosts, info.port,
                attr("k") ?: Peer.KIND_PHONE, guest = whose == Advert.Whose.GUEST, inUse = attr("u") == "1", old = whose == Advert.Whose.OLD, forgot = attr("f") == "1",
            )
        }
        publish()
    }

    private fun forget(name: String) {
        watching.remove(name)?.stop()
        infos.remove(name)
        found.remove(name)
        gone(name)
        publish()
    }

    private fun gone(name: String) { if (ids.remove(name) != null) _around.value = ids.values.toSet() }

    /**
     * Seiðr devices, then Cast ones. A Cast TV that runs Seiðr is listed once,
     * as Seiðr, and not at all on itself (its groups, on their own ports, stay).
     */
    private fun publish() {
        val seidr = found.values.distinctBy { it.id }.sortedWith(nameOrder { it.name })
        val hosts = seidr.flatMap { it.hosts }.toSet() + (if (castFound.isEmpty()) emptySet() else ownAddresses())
        val cast = castFound
            .filterNot { it.port == eu.bradshaw.seidr.cast.CastDiscovery.DEFAULT_PORT && it.hosts.any(hosts::contains) }
            .sortedWith(nameOrder { it.name })
        _devices.value = seidr + cast
    }

    companion object {
        const val SERVICE_TYPE = "_seidr._tcp"
        internal const val TAG = "Connect"
        internal const val CONNECT_TIMEOUT_MS = 3_000
        /** Three missed heartbeats. */
        internal const val READ_TIMEOUT_MS = 15_000
        /** Long enough for the other device to ping the server (8 s connect, a slow reply). */
        /** How long a signed-out device waits for someone to allow a sign-in. */
        internal const val ASK_TIMEOUT_MS = 90_000L
        /** A controller from before the prompt gives up after 30 s; answer it sooner. */
        internal const val OLD_ASK_TIMEOUT_MS = 20_000L
        /** The host's prompt, then its server ping. */
        private const val SIGN_IN_TIMEOUT_MS = (ASK_TIMEOUT_MS + 30_000).toInt()
        /** How long somebody has to say a lock may come off, their password typed with a remote and all. */
        internal const val LOCK_ASK_TIMEOUT_MS = 300_000L
        /** For what a locked device has to say ([takeLockOff]). */
        private const val LOCK_ANSWER_TIMEOUT_MS = 20_000
        /** How long the code waits for someone to compare it. */
        internal const val CHECK_TIMEOUT_MS = 120_000L
        /** Connect's port on an emulator, which the laptop forwards to (`android-emu`). */
        const val EMULATOR_PORT = 47317
        /** [eu.bradshaw.seidr.cast.CastRelay]'s port on an emulator, likewise. */
        const val EMULATOR_RELAY_PORT = 47318
    }
}

/** Running on the Android emulator (its virtual board is "ranchu"). */
val isEmulator: Boolean = android.os.Build.HARDWARE == "ranchu"

/**
 * For testing: an emulator sits behind the computer's NAT, so other devices
 * can't reach the address it advertises. The emulator's launcher can forward
 * [Connect.EMULATOR_PORT] from the computer and set `debug.emu.lan_host` to
 * the computer's LAN address, which the advert then carries as `h`; discovery
 * tries `h` first. Null on real devices, and on an emulator nothing forwards to.
 */
internal val emulatorLanHost: String? by lazy {
    if (!isEmulator) return@lazy null
    runCatching {
        Runtime.getRuntime().exec(arrayOf("getprop", "debug.emu.lan_host")).inputStream.bufferedReader().use { it.readText() }.trim()
    }.getOrNull()?.takeIf { it.isNotEmpty() && isNumericAddress(it) }
}

/**
 * IPv4 addresses another device could reach: private LAN ranges plus
 * 100.64/10 (Tailscale). Wi-Fi and Ethernet first; cellular interfaces skipped.
 */
fun localAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !CELLULAR.any(it.name::startsWith) }
        .flatMap { nif -> nif.inetAddresses.toList().filterIsInstance<Inet4Address>().map { nif.name to it } }
        .filter { (_, a) -> a.isSiteLocalAddress || isCgnat(a) }
        .sortedBy { (name, _) -> if (name.startsWith("wlan") || name.startsWith("eth")) 0 else 1 }
        .mapNotNull { it.second.hostAddress }
        .distinct()
}.getOrDefault(emptyList())

/** Every address this device has, of either kind. */
private fun ownAddresses(): Set<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress?.substringBefore('%') }.toSet()
}.getOrDefault(emptySet())

private fun isCgnat(a: Inet4Address): Boolean {
    val b = a.address
    return (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64
}

private val CELLULAR = listOf("rmnet", "ccmni", "clat", "v4-", "dummy")
