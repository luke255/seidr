package eu.bradshaw.seidr.connect

import eu.bradshaw.seidr.playback.QueueEntry
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Seiðr Connect: one device plays, others on the same Wi-Fi control it.
 *
 * Every device that's signed in runs a small server (ConnectSession) and
 * advertises it over mDNS. Only devices signed in as the same user can talk:
 * the account key is derived from the username and password, each connection
 * derives its own session key from it and two fresh nonces, and every frame is
 * AES-GCM sealed with direction and sequence in the AAD. A device on another
 * account (or a stale password) fails on its first frame.
 *
 *   controller → host   nonce, then Hello
 *   host → controller   nonce, then Hello and its State
 *   controller → host   Op(seq, …)            player commands, in order
 *   host → controller   State(ack = seq, …)   after every change, and every few seconds
 *   host → controller   Moved(to)             playback went to another device; follow it
 *   host → controller   Ended(reason)         this link is over (taken over, disconnected); don't retry
 *
 * A device that's signed out advertises too, as a guest, so anyone signed in
 * can play on it or sign it in; so does one asking who's listening, or that anyone may
 * play on (`Settings.anyonePlays`; `u=1` while someone's using it, so it can't be signed in),
 * which its own account's devices still reach as theirs (both tags, `a` and `g`). With no account key in common, the channel's
 * key comes from an ECDH exchange instead ([ConnectChannel.dialGuest]): the
 * host's key is long-term. To play there, a controller takes it on trust the first time
 * and remembers it; both screens show a six-digit code to compare only if it
 * has changed since, and always for a sign-in, which leaves the password there.
 * The controller then sends either Guest (play here, with this login, held in
 * memory only) or SignIn (save this login; SignedIn says how it went).
 *
 * An open device ([Peer.open], `o=1`: the retro PC's bridge) is like a Cast
 * speaker: anyone signed in can play on it, no code, and no login is sent (it
 * streams with its own). Its channel uses [ConnectKeys.OPEN], which is public:
 * framing, not secrecy. The Hello says who's playing and whether it's a kid's
 * login, so the device keeps to their rules.
 *
 * Two things that go through the server also go straight over while both ends are
 * on the same Wi-Fi, which is quicker; the server's copy is still what counts if not.
 *
 * - Settings: a device of the same account calls ([ConnectMessage.Hello.visit]), leaves [ConnectMessage.Synced] and goes.
 * - A shared queue (`share`): the two are different people's, so the key comes from both
 *   devices' long-term ones, which each has put in its own list on the server; that
 *   says whose they are, so there's no code ([ConnectChannel.dialShare]). Then each
 *   sends the note it would write there.
 * - **Near** (`share/Nearby`, over Bluetooth rather than the network): two devices that may never
 *   have met swap long-term keys, then [ConnectMessage.Knock] and [ConnectMessage.Here]. Once
 *   someone's in, the line carries notes as above.
 */

/** A device on the network, as discovery found it (or as a [ConnectMessage.Moved] names it). */
@Serializable
data class Peer(
    val id: String,
    val name: String,
    val hosts: List<String>,
    val port: Int,
    /** "phone", "tv", "headset", "speaker", "group" or "computer", for the icon; anything else shows as a phone. */
    val kind: String = KIND_PHONE,
    /** Signed out: anyone can play on it, or sign it in. */
    val guest: Boolean = false,
    /** A Cast device, not a Seiðr: [eu.bradshaw.seidr.cast.CastPlayer] plays there. Never sent to other devices. */
    val cast: Boolean = false,
    /** Open to anyone signed in, with no login sent (see the top of this file). */
    val open: Boolean = false,
    /** A [guest] that someone's signed in on and using: it can be played on, but not signed in. */
    val inUse: Boolean = false,
) {
    /**
     * Tells others what it plays (Listening now), as it plays under this account's login.
     * Anything else can't, so whoever controls it does, and is who to ask to join.
     */
    val reports: Boolean get() = !cast && !guest && !open

    companion object {
        const val KIND_PHONE = "phone"
        const val KIND_TV = "tv"
        const val KIND_HEADSET = "headset"
        const val KIND_SPEAKER = "speaker"
        const val KIND_SPEAKER_GROUP = "group"
        const val KIND_COMPUTER = "computer"
    }
}

/** What a controller asks the playing device to do. Indexes are into the host's timeline. */
@Serializable
sealed interface RemoteOp {
    /**
     * Replaces the queue. Also how playback moves to a device: whoever receives
     * it becomes the playing device. [play], [shuffle] and [repeat] are set too
     * when given.
     */
    @Serializable @SerialName("set")
    data class SetQueue(
        val entries: List<QueueEntry>,
        val index: Int,
        val positionMs: Long,
        val play: Boolean? = null,
        val shuffle: Boolean? = null,
        val repeat: Int? = null,
    ) : RemoteOp

    @Serializable @SerialName("add")
    data class Add(val index: Int, val entries: List<QueueEntry>) : RemoteOp

    @Serializable @SerialName("move")
    data class Move(val from: Int, val to: Int, val newIndex: Int) : RemoteOp

    @Serializable @SerialName("remove")
    data class Remove(val from: Int, val to: Int) : RemoteOp

    /** [command] is the Player.COMMAND_SEEK_* that asked, so next/previous keep their own rules (and fades). */
    @Serializable @SerialName("seek")
    data class Seek(val index: Int, val positionMs: Long, val command: Int) : RemoteOp

    @Serializable @SerialName("play")
    data class Play(val play: Boolean) : RemoteOp

    @Serializable @SerialName("prepare")
    data object Prepare : RemoteOp

    @Serializable @SerialName("stop")
    data object Stop : RemoteOp

    @Serializable @SerialName("repeat")
    data class Repeat(val mode: Int) : RemoteOp

    /** Seiðr's shuffle flag (the reordering itself arrives as queue ops). */
    @Serializable @SerialName("shuffle")
    data class Shuffle(val on: Boolean) : RemoteOp

    /**
     * The host's media volume, in its own steps (0..[ConnectMessage.State.maxVolume]).
     * For a press of a volume key, [step] is which way (1 or -1; 0 for a level, or
     * from 1.16 and earlier): all that counts with [ConnectMessage.State.volumeSteps].
     */
    @Serializable @SerialName("volume")
    data class Volume(val volume: Int, val step: Int = 0) : RemoteOp

    /**
     * The host's own clean mode (see `Kids.clean`), with its own login's lists.
     * Sent only to a host whose state has [ConnectMessage.State.clean].
     */
    @Serializable @SerialName("clean")
    data class Clean(val on: Boolean) : RemoteOp

    /**
     * Become the playing device, keeping your own state. Sent to a device that
     * is itself controlling another: it takes that device's playback over.
     */
    @Serializable @SerialName("takeover")
    data object TakeOver : RemoteOp

    /**
     * Playback is leaving you for [to]: pause, and send your other controllers
     * there. The ack's State is the final one, which the sender carries over.
     */
    @Serializable @SerialName("release")
    data class Release(val to: Peer?) : RemoteOp
}

@Serializable
sealed interface ConnectMessage {
    /**
     * [verify]: (controller → guest host) show the code: it's a sign-in, or this host's key isn't the one it had.
     * Senders always state [version]; one that's missing came from a peer that never did ([UNSTATED_VERSION]).
     * [user] and [kidOf]: (controller → open host only) whose music it is, and whether that's a kid's login.
     */
    @Serializable @SerialName("hello")
    data class Hello(
        val id: String,
        val name: String,
        val version: Int = UNSTATED_VERSION,
        val verify: Boolean = false,
        val user: String? = null,
        val kidOf: String? = null,
        /** Not here to control anything: only to say something to another of the same person's devices. */
        val visit: Boolean = false,
    ) : ConnectMessage

    /** On a [Hello.visit]: this person's settings, as `SettingsSync` has them, by list. */
    @Serializable @SerialName("synced")
    data class Synced(val lists: Map<String, String>) : ConnectMessage

    /** Between a shared queue's devices: what the sender's list on the server says, or will. */
    @Serializable @SerialName("shared")
    data class Shared(val note: eu.bradshaw.seidr.share.ShareNote) : ConnectMessage

    /**
     * Over Bluetooth, guest → host: who's here, and [ask] once they want in. [places] shows they're
     * on the same server (`ShareRules.places`): nobody else is told anything.
     */
    @Serializable @SerialName("knock")
    data class Knock(val user: String, val places: List<String>, val ask: eu.bradshaw.seidr.share.Ask? = null) : ConnectMessage

    /** Over Bluetooth, host → guest: whose queue this is. */
    @Serializable @SerialName("here")
    data class Here(val user: String, val id: String, val name: String, val kind: String, val places: List<String>) : ConnectMessage

    /**
     * Controller → guest host: play here for this login. Kept in memory only; [theme] is the sender's colour.
     * [kidOf]: it's a kid's login (see `ServerConfig.kidOf`); only sent to hosts of [KIDS_VERSION] or later.
     */
    @Serializable @SerialName("guest")
    data class Guest(val url: String, val username: String, val password: String, val theme: String? = null, val kidOf: String? = null) : ConnectMessage

    /** Controller → guest host: sign in with this login ([kidOf] as for [Guest]; [guestAccount]: it's the shared, read-only one). */
    @Serializable @SerialName("signin")
    data class SignIn(val url: String, val username: String, val password: String, val kidOf: String? = null, val guestAccount: Boolean = false) : ConnectMessage

    /** Guest host → controller: how a [SignIn] went (null: signed in). */
    @Serializable @SerialName("signedin")
    data class SignedIn(val error: String? = null) : ConnectMessage

    /** Host → controller: this link is over and isn't worth retrying; [reason] is for the user. */
    @Serializable @SerialName("ended")
    data class Ended(val reason: String) : ConnectMessage

    @Serializable @SerialName("op")
    data class Op(val seq: Long, val op: RemoteOp) : ConnectMessage

    /**
     * The playing device's state. [queue] comes only when it changed since the
     * last one this controller got ([version] says which it is).
     */
    @Serializable @SerialName("state")
    data class State(
        /** The last op from this controller that's been applied. */
        val ack: Long,
        val version: Int,
        val queue: List<QueueEntry>? = null,
        val index: Int,
        val positionMs: Long,
        val bufferedMs: Long = 0,
        val durationMs: Long = 0,
        val playWhenReady: Boolean,
        val playbackState: Int,
        val repeat: Int,
        val shuffle: Boolean,
        val volume: Int = 0,
        val maxVolume: Int = 0,
        /**
         * The volume can only be nudged a step at a time (a TV playing through a
         * receiver), and [volume] may be a stand-in for a level it can't read ([HostVolume]).
         */
        val volumeSteps: Boolean = false,
        /** Set when the host is itself only a remote for another device (by id). */
        val remoteOf: String? = null,
        /**
         * The host's clean mode; null when it can't take [RemoteOp.Clean] (older,
         * playing with a kid's login or none, or not the one playing).
         */
        val clean: Boolean? = null,
        /** While [clean]: how many songs its Approved list has (null: not known yet). */
        val cleanApproved: Int? = null,
    ) : ConnectMessage

    @Serializable @SerialName("moved")
    data class Moved(val to: Peer?) : ConnectMessage
}

const val PROTOCOL_VERSION = 4

/**
 * A hello without a version. Up to 1.9.3 the version was left out whenever it
 * was the sender's own default, so it read as the reader's version and the
 * checks below never failed. Read as the oldest that can still connect (2), so
 * they fail safe: a kid's login isn't sent to a host that might not filter.
 */
const val UNSTATED_VERSION = 2

/** The first version whose host asks before accepting a sign-in, so its controller waits longer. */
const val SIGN_IN_PROMPT_VERSION = 4

/** The first version that knows kids' logins; an older host would drop [ConnectMessage.SignIn.kidOf] and not filter. */
const val KIDS_VERSION = 3

/** Keys for Connect. Pure, so the tests can check that accounts match or don't. */
object ConnectKeys {
    /**
     * The same on every device signed in as this user. Not the server URL: one
     * device may reach the server over the LAN and another over Tailscale.
     */
    fun account(username: String, password: String): ByteArray {
        val user = username.trim().lowercase()
        val memoKey = loginId(user, password).joinToString("") { "%02x".format(it) }
        synchronized(memo) { memo[memoKey]?.let { return it.copyOf() } }
        // PBKDF2 makes each guess slow: the tag below is public on the LAN and a
        // captured handshake is a second check, so a fast hash would let anyone
        // try passwords offline. The password goes in as hex of its SHA-256, so
        // no provider's choice of character encoding can change the key.
        val spec = PBEKeySpec(
            sha256(password.toByteArray()).joinToString("") { "%02x".format(it) }.toCharArray(),
            "seidr-connect/2\u0000$user".toByteArray(), ACCOUNT_ITERATIONS, 256,
        )
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        synchronized(memo) { memo[memoKey] = key.copyOf() }
        return key
    }

    /**
     * Tells logins apart in memory (a guest's, say) without the cost of
     * [account]. Never sent or advertised: it's a fast hash of the password.
     */
    fun loginId(username: String, password: String): ByteArray =
        sha256("seidr-login\u0000${username.trim().lowercase()}\u0000$password".toByteArray())

    /** The channel key for open devices ([Peer.open]). Public: it keeps the framing, not secrets. */
    val OPEN: ByteArray get() = sha256("seidr-connect/open".toByteArray())

    /** ~0.3 s on a phone, ~5 s on a slow TV: callers derive once per login and keep it. */
    private const val ACCOUNT_ITERATIONS = 600_000
    private val memo = object : LinkedHashMap<String, ByteArray>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 4
    }

    /**
     * Advertised over mDNS so discovery can skip other accounts. Anyone on the
     * network sees it, so it is a password check for whoever has the username:
     * a slow one, thanks to [account], but not nothing.
     */
    fun tag(account: ByteArray): String = hmac(account, "tag".toByteArray()).take(6).joinToString("") { "%02x".format(it) }

    internal fun session(account: ByteArray, controllerNonce: ByteArray, hostNonce: ByteArray): ByteArray =
        hmac(account, "session".toByteArray() + controllerNonce + hostNonce)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    // --- Guests (signed-out devices) -----------------------------------------------

    /** A device's long-term key, or a controller's key for one connection: ECDH on P-256. */
    fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    /** A shared queue's: only these two devices can work out [shared], and [session] is the one visit. */
    internal fun shareSession(shared: ByteArray, session: String, cNonce: ByteArray, hNonce: ByteArray): ByteArray =
        hmac(shared, join("seidr-share/session".toByteArray(), session.toByteArray(), cNonce, hNonce))

    /** Short, stable id for a public key, for pinning. */
    fun fingerprint(publicKey: ByteArray): String = sha256(publicKey).take(16).joinToString("") { "%02x".format(it) }

    /** ECDH with a peer's key; a key that isn't a valid P-256 point fails as an IOException. */
    internal fun agreeOrFail(private: PrivateKey, publicKey: ByteArray): ByteArray = try {
        val theirs = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey))
        KeyAgreement.getInstance("ECDH").run { init(private); doPhase(theirs, true); generateSecret() }
    } catch (e: GeneralSecurityException) {
        throw IOException("Bad key", e)
    } catch (e: IllegalArgumentException) {
        throw IOException("Bad key", e)
    }

    /** The host's commitment to its nonce, sent before it sees the controller's. */
    internal fun commit(hostNonce: ByteArray, controllerKey: ByteArray, hostKey: ByteArray): ByteArray =
        sha256(join("seidr-guest/commit".toByteArray(), hostNonce, controllerKey, hostKey))

    internal fun guestSession(shared: ByteArray, controllerKey: ByteArray, hostKey: ByteArray, cNonce: ByteArray, hNonce: ByteArray): ByteArray =
        hmac(shared, join("seidr-guest/session".toByteArray(), controllerKey, hostKey, cNonce, hNonce))

    /**
     * The six digits both screens show. From public values only: a device in
     * the middle has different keys on each side, and the commitment stops it
     * choosing nonces to make the two codes agree.
     */
    fun code(controllerKey: ByteArray, hostKey: ByteArray, cNonce: ByteArray, hNonce: ByteArray): String {
        val h = sha256(join("seidr-guest/code".toByteArray(), controllerKey, hostKey, cNonce, hNonce))
        val n = ((h[0].toLong() and 0xff) shl 24) or ((h[1].toLong() and 0xff) shl 16) or ((h[2].toLong() and 0xff) shl 8) or (h[3].toLong() and 0xff)
        return "%06d".format(n % 1_000_000)
    }

    private fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    /** Length-prefixed, so no two different lists of parts join the same. */
    private fun join(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        parts.forEach { d.writeInt(it.size); d.write(it) }
        return out.toByteArray()
    }
}

/** What a guest handshake settled: the host's long-term key and the code to compare. */
class GuestHandshake(val hostKey: ByteArray, val code: String)

/** Two devices that met over Bluetooth: the other's long-term key, and a [salt] only these two have, new each time. */
class MetHandshake(val key: ByteArray, val salt: ByteArray)

/** Thrown when a peer's first frame doesn't decrypt: it's signed in as someone else. */
class WrongAccountException : IOException("not the same account")

/** The peer wanted the other handshake: it signed in or out since it was found. */
class SignedInOrOutException : IOException("signed in or out since it was found")

/**
 * Length-prefixed, deflated, AES-GCM frames. [open] runs the nonce exchange;
 * [send] is safe from any thread, [receive] is for one reader.
 */
class ConnectChannel private constructor(
    private val socket: Closeable, rawIn: java.io.InputStream, rawOut: java.io.OutputStream, private val isHost: Boolean,
) : Closeable {
    private constructor(socket: Socket, isHost: Boolean) : this(socket, socket.getInputStream(), socket.getOutputStream(), isHost)

    /** Set by a guest handshake. */
    var guest: GuestHandshake? = null
        private set
    /** Set by a shared queue's handshake: which visit it's for. */
    var share: String? = null
        private set
    /** Set by the handshake of two devices that met over Bluetooth. */
    var met: MetHandshake? = null
        private set
    private val input = DataInputStream(BufferedInputStream(rawIn))
    private val output = DataOutputStream(BufferedOutputStream(rawOut))
    private lateinit var key: SecretKeySpec
    private var sent = 0L
    private var received = 0L
    private var greeted = false

    /** The controller speaks first, so a host can read which handshake it wants ([accept]). */
    private fun exchangeNonces(account: ByteArray, magicRead: Boolean = false) {
        if (isHost && !magicRead) readMagic(MAGIC)
        val mine = ByteArray(NONCE_BYTES).also(random::nextBytes)
        output.write(MAGIC)
        output.write(mine)
        output.flush()
        if (!isHost) readMagic(MAGIC)
        val theirs = ByteArray(NONCE_BYTES).also(input::readFully)
        key = SecretKeySpec(
            if (isHost) ConnectKeys.session(account, theirs, mine) else ConnectKeys.session(account, mine, theirs), "AES",
        )
    }

    private fun readMagic(expected: ByteArray) {
        val magic = ByteArray(expected.size).also(input::readFully)
        if (magic.contentEquals(expected)) return
        throw if (magic.contentEquals(MAGIC) || magic.contentEquals(GUEST_MAGIC)) SignedInOrOutException() else IOException("Not a Seiðr device")
    }

    private fun writeBlob(b: ByteArray) { output.writeShort(b.size); output.write(b) }

    private fun readBlob(): ByteArray {
        val n = input.readUnsignedShort()
        if (n > MAX_BLOB) throw IOException("Bad handshake")
        return ByteArray(n).also(input::readFully)
    }

    /** Controller side of the guest handshake: a fresh key of ours, the host's long-term one. */
    private fun guestAsController() {
        val mine = ConnectKeys.newKeyPair()
        val cKey = mine.public.encoded
        output.write(GUEST_MAGIC); writeBlob(cKey); output.flush()
        readMagic(GUEST_MAGIC)
        val hKey = readBlob()
        val commitment = readBlob()
        val cNonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        writeBlob(cNonce); output.flush()
        val hNonce = readBlob()
        if (!MessageDigest.isEqual(commitment, ConnectKeys.commit(hNonce, cKey, hKey))) throw IOException("Handshake didn't verify")
        finishGuest(ConnectKeys.agreeOrFail(mine.private, hKey), cKey, hKey, cNonce, hNonce)
    }

    /** Host side, after the magic: commit to a nonce, take theirs, then reveal ours. */
    private fun guestAsHost(identity: KeyPair) {
        val cKey = readBlob()
        val hKey = identity.public.encoded
        val hNonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        output.write(GUEST_MAGIC); writeBlob(hKey); writeBlob(ConnectKeys.commit(hNonce, cKey, hKey)); output.flush()
        val cNonce = readBlob()
        writeBlob(hNonce); output.flush()
        finishGuest(ConnectKeys.agreeOrFail(identity.private, cKey), cKey, hKey, cNonce, hNonce)
    }

    private fun shareAsController(session: String, mine: PrivateKey, hostKey: ByteArray) {
        val cNonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        output.write(SHARE_MAGIC); writeBlob(session.toByteArray()); writeBlob(cNonce); output.flush()
        readMagic(SHARE_MAGIC)
        finishShare(ConnectKeys.agreeOrFail(mine, hostKey), session, cNonce, readBlob())
    }

    /** After the magic. [keyOf]: the public key of whoever was let in for a session, if anyone was. */
    private fun shareAsHost(identity: KeyPair, keyOf: (String) -> ByteArray?) {
        val session = readBlob().decodeToString()
        val cNonce = readBlob()
        val theirs = keyOf(session) ?: throw IOException("nobody's here as that")
        val hNonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        output.write(SHARE_MAGIC); writeBlob(hNonce); output.flush()
        finishShare(ConnectKeys.agreeOrFail(identity.private, theirs), session, cNonce, hNonce)
    }

    private fun finishShare(shared: ByteArray, session: String, cNonce: ByteArray, hNonce: ByteArray) {
        key = SecretKeySpec(ConnectKeys.shareSession(shared, session, cNonce, hNonce), "AES")
        share = session
    }

    /** Nobody to vouch for either: they swap keys, and what they say next shows whether they share a server. */
    private fun meetAsController(identity: KeyPair) {
        val cNonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        output.write(MEET_MAGIC); writeBlob(identity.public.encoded); writeBlob(cNonce); output.flush()
        readMagic(MEET_MAGIC)
        val theirs = readBlob()
        finishMeeting(ConnectKeys.agreeOrFail(identity.private, theirs), theirs, cNonce, readBlob())
    }

    private fun meetAsHost(identity: KeyPair) {
        val theirs = readBlob()
        val cNonce = readBlob()
        val hNonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        output.write(MEET_MAGIC); writeBlob(identity.public.encoded); writeBlob(hNonce); output.flush()
        finishMeeting(ConnectKeys.agreeOrFail(identity.private, theirs), theirs, cNonce, hNonce)
    }

    private fun finishMeeting(shared: ByteArray, theirs: ByteArray, cNonce: ByteArray, hNonce: ByteArray) {
        key = SecretKeySpec(ConnectKeys.shareSession(shared, "met", cNonce, hNonce), "AES")
        met = MetHandshake(theirs, ConnectKeys.shareSession(shared, "places", cNonce, hNonce))
    }

    private fun finishGuest(shared: ByteArray, cKey: ByteArray, hKey: ByteArray, cNonce: ByteArray, hNonce: ByteArray) {
        key = SecretKeySpec(ConnectKeys.guestSession(shared, cKey, hKey, cNonce, hNonce), "AES")
        guest = GuestHandshake(hKey, ConnectKeys.code(cKey, hKey, cNonce, hNonce))
    }

    @Synchronized
    fun send(message: ConnectMessage) {
        val plain = deflate(json.encodeToString(ConnectMessage.serializer(), message).toByteArray())
        val nonce = ByteArray(GCM_NONCE).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad(fromHost = isHost, seq = sent++))
        val sealed = cipher.doFinal(plain)
        output.writeInt(GCM_NONCE + sealed.size)
        output.write(nonce)
        output.write(sealed)
        output.flush()
    }

    fun receive(): ConnectMessage {
        val len = input.readInt()
        if (len !in GCM_NONCE + 16..MAX_FRAME) throw if (greeted) IOException("Bad frame") else WrongAccountException()
        val frame = ByteArray(len).also(input::readFully)
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, frame, 0, GCM_NONCE))
            cipher.updateAAD(aad(fromHost = !isHost, seq = received++))
            cipher.doFinal(frame, GCM_NONCE, len - GCM_NONCE)
        } catch (e: GeneralSecurityException) {
            throw if (greeted) IOException("Frame didn't verify", e) else WrongAccountException()
        }
        greeted = true
        return try {
            json.decodeFromString(ConnectMessage.serializer(), inflate(plain).decodeToString())
        } catch (e: IllegalArgumentException) {
            throw IOException("Unreadable message", e)
        }
    }

    override fun close() = runCatching { socket.close() }.let { }

    private fun aad(fromHost: Boolean, seq: Long) = "seidr-connect/1/${if (fromHost) "h" else "c"}/$seq".toByteArray()

    companion object {
        /** Exchanges nonces over [socket] and derives this connection's key from [account]. */
        fun open(socket: Socket, account: ByteArray, isHost: Boolean): ConnectChannel =
            ConnectChannel(socket, isHost).also { it.exchangeNonces(account) }

        /** Controller: the guest handshake with a signed-out device. Its [guest] holds the key and code. */
        fun dialGuest(socket: Socket): ConnectChannel = ConnectChannel(socket, isHost = false).also { it.guestAsController() }

        /** Joined someone's queue as [session]: their device's long-term key is [hostKey], from their list on the server. */
        fun dialShare(socket: Socket, session: String, identity: KeyPair, hostKey: ByteArray): ConnectChannel =
            ConnectChannel(socket, isHost = false).also { it.shareAsController(session, identity.private, hostKey) }

        /** [dialShare] over something other than the network. */
        fun dialShare(line: Closeable, input: java.io.InputStream, output: java.io.OutputStream, session: String, identity: KeyPair, hostKey: ByteArray): ConnectChannel =
            ConnectChannel(line, input, output, isHost = false).also { it.shareAsController(session, identity.private, hostKey) }

        /** Found someone near, who may or may not be on the same server ([met]). */
        fun meet(line: Closeable, input: java.io.InputStream, output: java.io.OutputStream, identity: KeyPair): ConnectChannel =
            ConnectChannel(line, input, output, isHost = false).also { it.meetAsController(identity) }

        /** Host, over Bluetooth: someone in its queue already ([share]), or someone new ([met]). */
        fun acceptNear(line: Closeable, input: java.io.InputStream, output: java.io.OutputStream, identity: KeyPair, sharer: (String) -> ByteArray?): ConnectChannel {
            val ch = ConnectChannel(line, input, output, isHost = true)
            val magic = ByteArray(MAGIC.size).also(ch.input::readFully)
            when {
                magic.contentEquals(SHARE_MAGIC) -> ch.shareAsHost(identity, sharer)
                magic.contentEquals(MEET_MAGIC) -> ch.meetAsHost(identity)
                else -> throw IOException("Not a Seiðr device")
            }
            return ch
        }

        /**
         * Host: takes whichever handshake the controller started. Signed in
         * ([account] set), only the same account, and [guests] while the account
         * picker is up; signed out, only guests. And people in its queue ([sharer]: their key, by session).
         */
        fun accept(
            socket: Socket, account: ByteArray?, guests: Boolean = account == null, sharer: (String) -> ByteArray? = { null }, identity: () -> KeyPair,
        ): ConnectChannel {
            val ch = ConnectChannel(socket, isHost = true)
            val magic = ByteArray(MAGIC.size).also(ch.input::readFully)
            when {
                magic.contentEquals(MAGIC) && account != null -> ch.exchangeNonces(account, magicRead = true)
                magic.contentEquals(GUEST_MAGIC) && (guests || account == null) -> ch.guestAsHost(identity())
                magic.contentEquals(SHARE_MAGIC) -> ch.shareAsHost(identity(), sharer)
                magic.contentEquals(MAGIC) || magic.contentEquals(GUEST_MAGIC) -> throw SignedInOrOutException()
                else -> throw IOException("Not a Seiðr device")
            }
            return ch
        }

        private val MAGIC = "SLC2".toByteArray() // SLC1 was the fast-hash account key (protocol 3)
        private val GUEST_MAGIC = "SLG1".toByteArray()
        private val SHARE_MAGIC = "SLS1".toByteArray()
        private val MEET_MAGIC = "SLB1".toByteArray()
        private const val MAX_BLOB = 1024
        private const val NONCE_BYTES = 16
        private const val GCM_NONCE = 12
        /** A queue of tens of thousands of tracks still fits, deflated. */
        private const val MAX_FRAME = 32 * 1024 * 1024
        private val random = SecureRandom()
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        private fun deflate(data: ByteArray): ByteArray {
            val d = Deflater(Deflater.BEST_SPEED)
            d.setInput(data); d.finish()
            val out = ByteArrayOutputStream(data.size / 4 + 64)
            val buf = ByteArray(16 * 1024)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            d.end()
            return out.toByteArray()
        }

        private fun inflate(data: ByteArray): ByteArray {
            val i = Inflater()
            i.setInput(data)
            val out = ByteArrayOutputStream(data.size * 4)
            val buf = ByteArray(16 * 1024)
            while (!i.finished()) {
                val n = i.inflate(buf)
                if (n == 0 && (i.needsInput() || i.needsDictionary())) throw IOException("Truncated message")
                out.write(buf, 0, n)
                if (out.size() > MAX_FRAME * 8) throw IOException("Message too large")
            }
            i.end()
            return out.toByteArray()
        }
    }
}
