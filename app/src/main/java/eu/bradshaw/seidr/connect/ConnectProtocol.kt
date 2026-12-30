package eu.bradshaw.seidr.connect

import eu.bradshaw.seidr.playback.QueueEntry
import eu.bradshaw.seidr.playback.repeatMode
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
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Seiðr Connect: music sent from one device to play on another on the same Wi-Fi.
 *
 * **The device making the sound runs the session**: it holds the queue, logs the
 * plays, says what's playing (Listening now) and takes whoever joins, all with the
 * sender's login. It only plays: **whoever sends a song checks it's allowed** (kids'
 * rules, clean mode). Its own buttons act at once, and its next State says so.
 *
 * The sender may go at any time (a phone asleep in a pocket): nothing stops, and it
 * picks the session up again when it's back ([ConnectMessage.Guest.resume]). A session
 * ends when the sender releases it, someone else's takes over, someone here ends it,
 * or a while after its queue does.
 *
 *   sender → receiver   Hello, then Guest (this login, this session), or SignIn
 *   receiver → sender   Hello, then State
 *   sender → receiver   Op(seq, …)            player commands, in order
 *   receiver → sender   State(ack = seq, …)   after every change, and every few seconds
 *   receiver → sender   Ended(reason)         this session is over; don't retry
 *
 * Every device runs a small server (ConnectSession) and advertises it over mDNS. Each
 * connection has its own key, and every frame is AES-GCM sealed with direction and
 * sequence in the AAD. The key comes from one of two handshakes:
 *
 * - Between one person's devices (`SLC3`): each makes a throwaway key, and the two are mixed with
 *   [OwnKeys], from the username, the password and a secret their devices share through the
 *   server (`ConnectSecret`); the advert's `a` is a tag of the same. It's Noise's NNpsk0 without a first message:
 *   what goes over the network is no use for guessing the password, and lines recorded
 *   can't be read later. A device on another account (or a stale password) fails on its first
 *   frame. Where there's no secret to be had (the guest account, a server that can't keep one) the password
 *   is all there is. One that hasn't been to the server yet waits: it never makes do with less.
 * - With any other that takes guests (`g=1`: signed out, asking who's listening, or one
 *   that anyone may play on, `Settings.anyonePlays`): an ECDH exchange
 *   ([ConnectChannel.dialGuest]). The receiver's key is long-term: a sender takes it on
 *   trust the first time and remembers it; both screens show a six-digit code to compare
 *   only if it has changed since, and always for a sign-in, which leaves the password
 *   there. `u=1` while someone's using it: it can be played on, but not signed in.
 *
 * Anything that speaks this is a device like any other (the retro PC's bridge, say).

 * Two things that go through the server also go straight over while both ends are
 * on the same Wi-Fi, which is quicker; the server's copy is still what counts if not.
 *
 * - Settings: a device of the same account calls ([ConnectMessage.Hello.visit]), leaves [ConnectMessage.Synced] and goes.
 * - A shared queue (`share`): the two are different people's, so the key comes from both
 *   devices' long-term ones, which each has put in its own list on the server; that
 *   says whose they are, so there's no code ([ConnectChannel.dialShare]). Then each
 *   sends the note it would write there.
 * - **Near** (`share/Nearby`, over Bluetooth rather than the network): two devices that may never
 *   have met swap long-term keys, then [ConnectMessage.Knock] and [ConnectMessage.Here]. Whose they
 *   are, the server said the last time each heard from it (`DeviceKeys`). Once someone's in, the line
 *   carries notes as above.
 *
 * The same handshake over the network is how a forgotten code's lock is taken off from another device ([LockCall]). It's
 * only taken while "Forgot your code?" is open there, which the advert says with `f=1`.
 */

/** A device on the network, as discovery found it (or as this one last knew it). */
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
    /** A Cast device, not a Seiðr: [eu.bradshaw.seidr.cast.CastPlayer] plays there, and can't do any of the rest, so this device does it. */
    val cast: Boolean = false,
    /** A [guest] that someone's signed in on and using: it can be played on, but not signed in. */
    val inUse: Boolean = false,
    /** One of this person's own, on a version from before [ConnectKeys.own]: it can't be called until it's updated. */
    val old: Boolean = false,
    /** Somebody at its lock has forgotten the code, and is asking for it to be taken off from another device ([LockCall]). */
    val forgot: Boolean = false,
) {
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

    /** [command] is the Player.COMMAND_SEEK_* that asked, so next/previous keep their own rules (and fades); none means exactly there. */
    @Serializable @SerialName("seek")
    data class Seek(val index: Int, val positionMs: Long, val command: Int = 0) : RemoteOp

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
     * The sender's done: stop, and forget the session. The ack's State is the final one, which the
     * sender carries on from. [to]: the device it carries on at, which whoever's in the queue follows.
     */
    @Serializable @SerialName("release")
    data class Release(val to: String? = null) : RemoteOp

    /** Listening privately, or not any more ([ConnectMessage.Guest.private]). */
    @Serializable @SerialName("private")
    data class Private(val on: Boolean) : RemoteOp

    /** Lets in, or turns away, someone who's asked to join ([ConnectMessage.State.requests]). */
    @Serializable @SerialName("answer")
    data class Answer(val session: String, val letIn: Boolean) : RemoteOp

    /** Takes someone who joined out of the queue; null: everyone. */
    @Serializable @SerialName("letgo")
    data class LetGo(val session: String? = null) : RemoteOp
}

@Serializable
sealed interface ConnectMessage {
    /**
     * [verify]: (controller → guest host) show the code: it's a sign-in, or this host's key isn't the one it had.
     * Senders always state [version]; one that's missing came from a peer that never did ([UNSTATED_VERSION]).
     */
    @Serializable @SerialName("hello")
    data class Hello(
        val id: String,
        val name: String,
        val version: Int = UNSTATED_VERSION,
        val verify: Boolean = false,
        /** Not here to control anything: only to say something to another of the same person's devices. */
        val visit: Boolean = false,
        /**
         * Between one person's own devices: this one's long-term public key (`Connect.publicKey`). Whoever passes the line
         * on can't change it, so it's how each learns the other's ([HostKeys.heard]).
         */
        val key: String? = null,
    ) : ConnectMessage

    /** On a [Hello.visit]: this person's settings, as `SettingsSync` has them, by list. */
    @Serializable @SerialName("synced")
    data class Synced(val lists: Map<String, String>) : ConnectMessage

    /** On a [Hello.visit]: what this person's other device is playing, or wants this one to (`share/OwnRules`). */
    @Serializable @SerialName("own")
    data class Own(val note: eu.bradshaw.seidr.share.OwnNote) : ConnectMessage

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
     * Sender → receiver: play here for this login. Kept in memory only; [theme] is the sender's colour.
     * [session] names this visit, made by the sender. With [resume] it's coming back to it: if
     * it isn't the one running, nothing's touched and the answer is [Ended].
     */
    @Serializable @SerialName("guest")
    data class Guest(
        val url: String,
        val username: String,
        val password: String,
        val session: String,
        val resume: Boolean = false,
        val theme: String? = null,
        /** It's a kid's login (see `ServerConfig.kidOf`): whose Approved list its songs keep to, for whoever joins. */
        val kidOf: String? = null,
        /** Listening privately: nobody's told what plays. It still counts as a play. */
        val private: Boolean = false,
        /** Over as soon as its queue is (Home Assistant's). */
        val once: Boolean = false,
        /** Anyone near may join without being asked about (Home Assistant's: there's nobody to ask). */
        val open: Boolean = false,
        /** Who's in the queue already, where it's coming from. */
        val members: List<eu.bradshaw.seidr.share.Member> = emptyList(),
    ) : ConnectMessage

    /** Controller → guest host: sign in with this login ([kidOf] as for [Guest]; [guestAccount]: it's the shared, read-only one). */
    @Serializable @SerialName("signin")
    data class SignIn(val url: String, val username: String, val password: String, val kidOf: String? = null, val guestAccount: Boolean = false) : ConnectMessage

    /** Guest host → controller: how a [SignIn] went (null: signed in). */
    @Serializable @SerialName("signedin")
    data class SignedIn(val error: String? = null) : ConnectMessage

    /** To a device where a code's been forgotten: who's using this one. Whether that's so, the server's lists say ([LockCall]). */
    @Serializable @SerialName("vouch")
    data class Vouch(val user: String) : ConnectMessage

    /** The answer to [Vouch], if they may take the lock off: whose it is, and on which device ([id]: `Connect.deviceId`), which its advert only claims. */
    @Serializable @SerialName("locked")
    data class Locked(val account: String, val id: String, val name: String) : ConnectMessage

    /** They've said yes. The answer's a [SignedIn]. */
    @Serializable @SerialName("unlock")
    data object Unlock : ConnectMessage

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
        /** The session this is ([Guest.session]). */
        val session: String? = null,
        /** Who's joined the queue, and who's asking to: the sender may answer too. No [members] at all: it can't be joined. */
        val members: List<eu.bradshaw.seidr.share.Member>? = null,
        val requests: List<eu.bradshaw.seidr.share.Sharing.Request> = emptyList(),
    ) : ConnectMessage
}

/** What another device says of itself, within what a player can show: a wrong number would only throw, on the main thread. */
internal fun ConnectMessage.State.sound() = copy(
    positionMs = positionMs.coerceAtLeast(0), bufferedMs = bufferedMs.coerceAtLeast(0), durationMs = durationMs.coerceAtLeast(0),
    playbackState = if (playbackState in 1..4) playbackState else 1, repeat = repeatMode(repeat),
    maxVolume = maxVolume.coerceAtLeast(0), volume = volume.coerceIn(0, maxVolume.coerceAtLeast(0)),
)

const val PROTOCOL_VERSION = 7

/** The first version that tells this person's other devices what it plays (`share/OwnRules`). What plays on an older one, its sender tells them. */
const val OWN_VERSION = 6

/** The first version whose devices run the session themselves. Nothing older can be played on. */
const val SESSION_VERSION = 5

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

    /** ~0.3 s on a phone, ~5 s on a slow TV: callers derive once per login and keep it. */
    private const val ACCOUNT_ITERATIONS = 600_000
    private val memo = object : LinkedHashMap<String, ByteArray>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 4
    }

    /**
     * What versions up to protocol 6 advertise: anyone near can check a guess at the password against it. Only to
     * tell that one of this person's devices needs updating ([Peer.old]); never advertised or answered to.
     */
    fun oldTag(account: ByteArray): String = hmac(account, "tag".toByteArray()).take(TAG_BYTES).joinToString("") { "%02x".format(it) }

    /** What the devices of one person share: [account]'s key and their [secret] (`ConnectSecret`; null: there's none to be had). */
    fun own(account: ByteArray, secret: ByteArray?): OwnKeys {
        val prk = extract(secret ?: ByteArray(32), account)
        return OwnKeys(
            expand(prk, "seidr-connect/3 tag".toByteArray(), TAG_BYTES).joinToString("") { "%02x".format(it) },
            expand(prk, "seidr-connect/3 key".toByteArray(), 32),
        )
    }

    internal fun ownSession(own: OwnKeys, shared: ByteArray, controllerKey: ByteArray, hostKey: ByteArray): ByteArray =
        expand(extract(own.key, shared), join("seidr-connect/3 session".toByteArray(), controllerKey, hostKey), 32)

    private const val TAG_BYTES = 6

    /** HKDF-SHA256 (RFC 5869), in its two halves. */
    internal fun extract(salt: ByteArray, input: ByteArray): ByteArray = hmac(salt, input)
    internal fun expand(prk: ByteArray, info: ByteArray, size: Int): ByteArray {
        var block = ByteArray(0)
        var out = ByteArray(0)
        for (i in 1..(size + 31) / 32) {
            block = hmac(prk, block + info + i.toByte())
            out += block
        }
        return out.copyOf(size)
    }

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
    } catch (e: RuntimeException) {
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
        return "%06d".format(java.util.Locale.ROOT, n % 1_000_000) // both screens in the same digits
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

/** What one person's devices know each other by ([ConnectKeys.own]): the [tag] is for everyone to see, the [key] for nobody. */
class OwnKeys internal constructor(val tag: String, internal val key: ByteArray)

/** What a guest handshake settled: the host's long-term key and the code to compare. */
class GuestHandshake(val hostKey: ByteArray, val code: String)

/** Two devices that met over Bluetooth: the other's long-term key, and a [salt] only these two have, new each time. */
class MetHandshake(val key: ByteArray, val salt: ByteArray)

/** Thrown when a peer's first frame doesn't decrypt: it's signed in as someone else. */
class WrongAccountException : IOException("not the same account")

/** The peer wanted the other handshake: it signed in or out since it was found. Anything near could have said so, so it decides nothing but what the user's told. */
class SignedInOrOutException : IOException("signed in or out since it was found")

/** The peer takes no guests now, and says so under its own long-term key: it's true if that's the key it's known by ([HostKeys.isIt]). */
class RefusedException : IOException("it takes no guests any more")

/** It's there, but can't be called and couldn't call back ([CallBack]): most likely its firewall. */
class KeptOutException : IOException("something keeps calls from it, and to it")

/** It's one of this person's own, but too old to be called ([Peer.old]). */
class OldDeviceException : IOException("it needs updating first")

/**
 * Length-prefixed, deflated, AES-GCM frames. [open] is the handshake between one person's devices;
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
    /** A host doesn't know who this is yet: anyone near can get as far as talking to it. Until [trust]. */
    private var stranger = false

    /** Host: they've shown they belong here, so they may send whole queues. */
    fun trust() { stranger = false }

    /** The controller speaks first, so a host can read which handshake it wants ([accept]). */
    private fun meetOwn(own: OwnKeys, magicRead: Boolean = false) {
        if (isHost && !magicRead) readMagic(MAGIC)
        val mine = ConnectKeys.newKeyPair()
        output.write(MAGIC); writeBlob(mine.public.encoded); output.flush()
        if (!isHost) readMagic(MAGIC)
        val theirs = readBlob()
        val shared = ConnectKeys.agreeOrFail(mine.private, theirs)
        key = SecretKeySpec(
            if (isHost) ConnectKeys.ownSession(own, shared, theirs, mine.public.encoded) else ConnectKeys.ownSession(own, shared, mine.public.encoded, theirs), "AES",
        )
    }

    private fun readMagic(expected: ByteArray) {
        val magic = ByteArray(expected.size).also(input::readFully)
        if (magic.contentEquals(expected)) return
        throw if (magic.contentEquals(MAGIC) || magic.contentEquals(GUEST_MAGIC) || magic.contentEquals(OLD_MAGIC)) SignedInOrOutException() else IOException("Not a Seiðr device")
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

    /** They swap keys, and what they say next shows whether they share a server, whose list says whose each key is (`DeviceKeys`). */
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
        stranger = isHost
        key = SecretKeySpec(ConnectKeys.shareSession(shared, "met", cNonce, hNonce), "AES")
        met = MetHandshake(theirs, ConnectKeys.shareSession(shared, "places", cNonce, hNonce))
    }

    private fun finishGuest(shared: ByteArray, cKey: ByteArray, hKey: ByteArray, cNonce: ByteArray, hNonce: ByteArray) {
        stranger = isHost
        key = SecretKeySpec(ConnectKeys.guestSession(shared, cKey, hKey, cNonce, hNonce), "AES")
        guest = GuestHandshake(hKey, ConnectKeys.code(cKey, hKey, cNonce, hNonce))
    }

    fun send(message: ConnectMessage) = seal(deflate(json.encodeToString(ConnectMessage.serializer(), message).toByteArray()))

    @Synchronized
    internal fun seal(plain: ByteArray) {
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

    /** Controller, after saying hello: the other's. */
    fun hello(): ConnectMessage.Hello = when (val m = receive()) {
        is ConnectMessage.Hello -> m
        is ConnectMessage.Ended -> throw RefusedException()
        else -> throw IOException("Expected hello")
    }

    /** Whatever's wrong with what they sent is an [IOException], as a line that's gone is: anyone near can send anything. */
    fun receive(): ConnectMessage {
        val len = input.readInt()
        // Checked before anything's set aside for it: nobody unproven gets to fill a TV's memory.
        val small = !greeted || stranger
        if (len !in GCM_NONCE + 16..(if (small) SMALL_FRAME else MAX_FRAME)) throw if (greeted) IOException("Bad frame") else WrongAccountException()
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
            json.decodeFromString(ConnectMessage.serializer(), inflate(plain, if (small) SMALL_PLAIN else MAX_PLAIN).decodeToString())
        } catch (e: RuntimeException) {
            throw IOException("Unreadable message", e)
        }
    }

    override fun close() = runCatching { socket.close() }.let { }

    private fun aad(fromHost: Boolean, seq: Long) = "seidr-connect/1/${if (fromHost) "h" else "c"}/$seq".toByteArray()

    companion object {
        /** With another device of the same person's, whose [own] keys must be the same. */
        fun open(socket: Socket, own: OwnKeys, isHost: Boolean): ConnectChannel =
            ConnectChannel(socket, isHost).also { it.meetOwn(own) }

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

        /** [meet] over the network, with a device where a code's been forgotten. */
        fun meet(socket: Socket, identity: KeyPair): ConnectChannel = ConnectChannel(socket, isHost = false).also { it.meetAsController(identity) }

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
         * Host: takes whichever handshake the controller started: the same person's devices, with
         * [own] set; anyone's, with [guests]; and people in its queue ([sharer]: their key, by session).
         * With no guests taken, theirs is finished all the same, so that it can be refused in a way
         * nobody else can ([RefusedException]). One of the account's (or from before [OwnKeys]) can only be told to call as a guest.
         * Either throws [SignedInOrOutException]. [meets]: a code's been forgotten here, so whoever can say whose their device is may call.
         */
        fun accept(
            socket: Socket, own: OwnKeys?, guests: Boolean = own == null, sharer: (String) -> ByteArray? = { null }, meets: Boolean = false,
            /** What to tell guests while there's no taking them. */
            refusal: () -> String = { "" }, identity: () -> KeyPair,
        ): ConnectChannel {
            val ch = ConnectChannel(socket, isHost = true)
            val magic = ByteArray(MAGIC.size).also(ch.input::readFully)
            when {
                magic.contentEquals(MAGIC) && own != null -> ch.meetOwn(own, magicRead = true)
                magic.contentEquals(GUEST_MAGIC) -> {
                    ch.guestAsHost(identity())
                    if (!guests) {
                        ch.receive() // their hello
                        ch.send(ConnectMessage.Ended(refusal()))
                        throw SignedInOrOutException()
                    }
                }
                magic.contentEquals(SHARE_MAGIC) -> ch.shareAsHost(identity(), sharer)
                magic.contentEquals(MEET_MAGIC) && meets -> ch.meetAsHost(identity())
                magic.contentEquals(MAGIC) || magic.contentEquals(OLD_MAGIC) -> {
                    // All they've sent, first: closing on something unread can lose the answer.
                    if (magic.contentEquals(MAGIC)) ch.readBlob() else ch.input.readFully(ByteArray(NONCE_BYTES))
                    ch.output.write(GUEST_MAGIC); ch.output.flush()
                    throw SignedInOrOutException()
                }
                else -> throw IOException("Not a Seiðr device")
            }
            return ch
        }

        private val MAGIC = "SLC3".toByteArray()
        /** Up to protocol 6: from the password alone, so never answered. (SLC1 was a fast hash of it.) */
        private val OLD_MAGIC = "SLC2".toByteArray()
        private val GUEST_MAGIC = "SLG1".toByteArray()
        private val SHARE_MAGIC = "SLS1".toByteArray()
        private val MEET_MAGIC = "SLB1".toByteArray()
        private const val MAX_BLOB = 1024
        private const val NONCE_BYTES = 16
        private const val GCM_NONCE = 12
        /** A queue of tens of thousands of tracks still fits, deflated. */
        internal const val MAX_FRAME = 8 * 1024 * 1024
        private const val MAX_PLAIN = 32 * 1024 * 1024
        /** The first message, and everything from someone unknown until they're let in: a greeting, a login, a knock. */
        internal const val SMALL_FRAME = 256 * 1024
        private const val SMALL_PLAIN = 2 * 1024 * 1024
        private val random = SecureRandom()
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        internal fun deflate(data: ByteArray): ByteArray {
            val d = Deflater(Deflater.BEST_SPEED)
            d.setInput(data); d.finish()
            val out = ByteArrayOutputStream(data.size / 4 + 64)
            val buf = ByteArray(16 * 1024)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            d.end()
            return out.toByteArray()
        }

        private fun inflate(data: ByteArray, max: Int): ByteArray {
            val i = Inflater()
            try {
                i.setInput(data)
                val out = ByteArrayOutputStream(data.size * 4)
                val buf = ByteArray(16 * 1024)
                while (!i.finished()) {
                    val n = i.inflate(buf)
                    if (n == 0 && (i.needsInput() || i.needsDictionary())) throw IOException("Truncated message")
                    out.write(buf, 0, n)
                    if (out.size() > max) throw IOException("Message too large")
                }
                return out.toByteArray()
            } catch (e: DataFormatException) {
                throw IOException("Unreadable message", e)
            } finally {
                i.end()
            }
        }
    }
}
