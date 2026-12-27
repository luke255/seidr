package eu.bradshaw.seidr.share

import eu.bradshaw.seidr.data.DeviceKeys
import eu.bradshaw.seidr.data.upTo
import eu.bradshaw.seidr.connect.RemoteOp
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.playback.QueueEntry
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/*
 * Shared queues: other people on the server join someone's queue and control it with
 * them, when they're near: on the same Wi-Fi, or in Bluetooth range. Only the host's
 * device plays (the one making the sound, whoever sent the music there); everyone
 * else's is a remote.
 *
 * Nobody compares codes: each side writes only in a playlist of its own, [ShareRules.NAME],
 * and the server says whose that is. The two devices also find each other as Connect's do,
 * and then the same notes go straight over ([Ask.key], [Room.key]): at once, with the
 * server's copy following at its leisure. Near each other, with or without a signal, they go
 * by Bluetooth (`Nearby`), where someone can also ask to join. The message is the playlist's
 * comment, always whole: a reader may miss any number of them and still be right.
 *
 *   guest  Ask(to, session, ops)     asks to join, and once in, what they want done
 *   host   Room(members, state)      who's in, up to which op is done, what's playing
 *
 * Each write is followed by `HiddenLists.ring`, which reaches every open app at once.
 * Entries are named by their key, never their place: two people changing a queue at
 * the same moment would otherwise move or remove each other's songs.
 *
 * Everyone in the queue gets the play: their own device logs what [Room.played] says has
 * been, so one that slept through it catches up.
 */

/** What a guest wants done to the queue. Full control, except a kid's: [Add], and [Remove] of their own. */
@Serializable
sealed interface ShareOp {
    /** Plays something else. At most [ShareRules.MAX_SET] songs, from the one to start with. */
    @Serializable @SerialName("set")
    data class Set(val entries: List<QueueEntry>, val positionMs: Long = 0, val shuffle: Boolean? = null) : ShareOp

    /** After the entry [after]; null: at the very start. */
    @Serializable @SerialName("add")
    data class Add(val after: String?, val entries: List<QueueEntry>) : ShareOp

    @Serializable @SerialName("move")
    data class Move(val keys: List<String>, val after: String?) : ShareOp

    @Serializable @SerialName("rm")
    data class Remove(val keys: List<String>) : ShareOp

    /** To a song in the queue; null: within the current one. */
    @Serializable @SerialName("go")
    data class Go(val key: String?, val positionMs: Long) : ShareOp

    /** Next (or previous), by the player's own rules. [from]: what was playing, so two people skipping one song skip it once. */
    @Serializable @SerialName("skip")
    data class Skip(val next: Boolean, val from: String?) : ShareOp

    @Serializable @SerialName("play")
    data class Play(val play: Boolean) : ShareOp

    @Serializable @SerialName("repeat")
    data class Repeat(val mode: Int) : ShareOp

    /** The host does the reordering: a guest sees only part of a long queue. */
    @Serializable @SerialName("shuffle")
    data class Shuffle(val on: Boolean) : ShareOp

    /** [step]: which way, for a press of a volume key (as in [RemoteOp.Volume]). */
    @Serializable @SerialName("vol")
    data class Volume(val volume: Int, val step: Int = 0) : ShareOp
}

@Serializable
data class NumberedOp(@SerialName("n") val n: Long, @SerialName("o") val op: ShareOp)

/** A guest's side. Who they are is whoever owns the playlist it's in. */
@Serializable
data class Ask(
    /** One visit: asking again is a new one. */
    val session: String,
    val device: String,
    val toUser: String,
    /** The host device's Connect id. */
    val toDevice: String,
    /** A kid's login (and the grown-up it answers to), with a kid's limits. The host also knows its own kids by name. */
    val kidOf: String? = null,
    /** Not done yet, as far as they know, oldest first. */
    val ops: List<NumberedOp> = emptyList(),
    /** Changes now and then, so the host can tell they're still there. */
    val beat: Long = 0,
    /** This device's long-term public key (`Connect.publicKey`), for a direct line. */
    val key: String? = null,
    /** This device knows [ShareRules.NO_TURNS]. */
    val turns: Boolean = false,
)

@Serializable
data class Member(
    val session: String,
    val user: String,
    val device: String,
    val kid: Boolean = false,
    /** False: turned away (or removed). */
    val ok: Boolean = true,
    /** The last of their ops that's been done. */
    val ack: Long = 0,
    /** The last one that couldn't be, or not all of it. */
    val no: Refusal? = null,
    /** When they were let in, by the host's clock: plays from then on are theirs too. */
    val since: Long = 0,
)

/** A song played for long enough to count: the queue entry [key], which began at [started] and counted at [counted] (the host's clock). */
@Serializable
data class Played(@SerialName("k") val key: String, @SerialName("s") val started: Long, @SerialName("c") val counted: Long) {
    val id: String get() = "$key@$started"
}

/** Op [n] added less than was asked: [why] is one of [ShareRules]' `NO_…`. */
@Serializable
data class Refusal(val n: Long, val why: String)

/** What's playing at the host's. [entries] is the part of the queue around the current song. */
@Serializable
data class SharedState(
    val entries: List<QueueEntry> = emptyList(),
    val index: Int = 0,
    val positionMs: Long = 0,
    /** The host's clock when [positionMs] was right. */
    val at: Long = 0,
    val durationMs: Long = 0,
    val play: Boolean = false,
    /** A Player.STATE_…. */
    val playback: Int = 1,
    val repeat: Int = 0,
    val shuffle: Boolean = false,
    val volume: Int = 0,
    val maxVolume: Int = 0,
    /** As in Connect's state: the volume only goes a step at a time. */
    val volumeSteps: Boolean = false,
)

@Serializable
data class Room(
    val device: String,
    val members: List<Member> = emptyList(),
    val state: SharedState = SharedState(),
    val beat: Long = 0,
    /** As [Ask.key]. */
    val key: String? = null,
    /** Goes up with every note: one that went straight over may be ahead of the server's. */
    val rev: Long = 0,
    /** What it's advertised as over Bluetooth, if it is. */
    val tag: String? = null,
    /** Lately, oldest first. */
    val played: List<Played> = emptyList(),
    /** The music's gone to another device, and everyone here with it: that one has a room of its own. */
    val movedTo: String? = null,
) {
    val people: List<String> get() = members.filter { it.ok }.map { it.user }.distinctBy { it.trim().lowercase() }
}

@Serializable
data class ShareNote(val v: Int = ShareRules.VERSION, val ask: Ask? = null, val room: Room? = null)

object ShareRules {
    /** Public, empty, hidden, and only there while a queue is shared. One for each device taking part. */
    const val NAME = "Seidr: Queue"
    const val VERSION = 1
    private const val PREFIX = "seidr1:"

    const val MAX_SET = 200
    /** What a guest sees of the queue: enough to scroll, small enough for a comment. */
    const val BEFORE = 10
    const val AFTER = 80
    /** Songs a kid can have waiting at once. */
    const val KID_WAITING = 3

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun isShareList(name: String) = name.trim() == NAME

    fun encode(note: ShareNote): String {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(json.encodeToString(ShareNote.serializer(), note).toByteArray()) }
        return PREFIX + Base64.getEncoder().encodeToString(out.toByteArray())
    }

    /** Null for anything else, or from a version that can't be followed. Others write these: never more than [MAX_BYTES] comes out. */
    fun decode(comment: String?): ShareNote? {
        val body = comment?.trim()?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX) ?: return null
        return runCatching {
            val bytes = GZIPInputStream(Base64.getDecoder().decode(body).inputStream()).use { it.upTo(MAX_BYTES + 1) }
            if (bytes.size > MAX_BYTES) null else json.decodeFromString(ShareNote.serializer(), bytes.decodeToString()).takeIf { it.v == VERSION }
        }.getOrNull()
    }
    private const val MAX_BYTES = 2_000_000

    /** One of these lists, read: whose it is, and what it says. */
    data class Post(val id: String, val owner: String, val note: ShareNote)

    fun posts(lists: List<Playlist>): List<Post> = lists.filter { isShareList(it.name) && it.owner != null }
        .mapNotNull { p -> decode(p.comment)?.let { Post(p.id, p.owner!!.trim(), it) } }

    /** Queues being shared now, by host. One that's gone quiet (their phone died) isn't. */
    fun rooms(lists: List<Playlist>, now: Long): List<Pair<String, Room>> =
        posts(lists).mapNotNull { p -> p.note.room?.takeIf { it.movedTo == null && now - it.beat < QUIET_MS }?.let { p.owner to it } }

    /**
     * Whether someone with [key] may knock as a session: the one it's known by ([known]), or any if
     * nobody's come as it yet ([taken]: someone's in or waiting as that). A name alone is easily copied.
     */
    fun mayKnock(known: String?, taken: Boolean, key: String): Boolean = if (known != null) known == key else !taken

    /**
     * Everyone on the server asking to be in [me]'s queue, or in it: who, and what they say. [owners]: whose each session here
     * is already. Anyone on the server can read an [Ask] and put a copy of it in a list of their own, so a session is only ever
     * one person's; one that two people come as before anybody's in is nobody's.
     */
    fun asks(posts: List<Post>, me: String, owners: Map<String, String>): List<Pair<String, Ask>> =
        posts.mapNotNull { p -> p.note.ask?.let { p.owner to it } }.let { all ->
            all.filter { (user, a) ->
                same(a.toUser, me) && !same(user, me) &&
                    (owners[a.session]?.let { same(it, user) } ?: all.none { (other, b) -> b.session == a.session && !same(other, user) })
            }
        }

    /** Nothing from the other side for this long: they're gone. Longer than a tunnel. */
    const val QUIET_MS = 8 * 60_000L
    /** As [QUIET_MS], for someone in the queue: they're listening to it, and their phone may well be asleep. */
    const val MEMBER_QUIET_MS = 60 * 60_000L
    /** How many plays a [Room] tells of: more than fit in [MEMBER_QUIET_MS]. */
    const val PLAYS = 60

    /** The plays in [room] that are for [session] to log, and not [logged] yet ([Played.id]). Once a person: their first device in does it. */
    fun owed(room: Room, session: String, logged: Set<String>): List<Played> {
        val ok = room.members.filter { it.ok }
        val me = ok.find { it.session == session } ?: return emptyList()
        if (ok.first { same(it.user, me.user) } !== me) return emptyList()
        return room.played.filter { it.counted >= me.since && it.id !in logged }
    }

    /** The part of [queue] guests see, and where [index] is in it. */
    fun window(queue: List<QueueEntry>, index: Int, before: Int = BEFORE, after: Int = AFTER): Pair<List<QueueEntry>, Int> {
        if (queue.isEmpty()) return queue to 0
        val i = index.coerceIn(queue.indices)
        val from = (i - before).coerceAtLeast(0)
        return queue.subList(from, (i + after + 1).coerceAtMost(queue.size)) to i - from
    }

    /**
     * What a remote player asked for ([RemoteOp], by place in [queue], the one it
     * shows), by key. Null: nothing to send. [current] is the index playing, [most] how many songs go at once.
     */
    fun byKey(op: RemoteOp, queue: List<QueueEntry>, current: Int, most: Int = MAX_SET): ShareOp? {
        fun key(i: Int) = queue.getOrNull(i)?.key
        return when (op) {
            is RemoteOp.SetQueue -> op.entries.drop(op.index).take(most).takeIf { it.isNotEmpty() }?.let { ShareOp.Set(it, op.positionMs, op.shuffle) }
            is RemoteOp.Add -> ShareOp.Add(key(op.index.coerceAtMost(queue.size) - 1), op.entries.take(most))
            is RemoteOp.Move -> {
                val keys = (op.from until op.to).mapNotNull(::key)
                val rest = queue.filter { it.key !in keys }
                if (keys.isEmpty()) null else ShareOp.Move(keys, rest.getOrNull(op.newIndex - 1)?.key)
            }
            is RemoteOp.Remove -> (op.from until op.to).mapNotNull(::key).takeIf { it.isNotEmpty() }?.let { ShareOp.Remove(it) }
            is RemoteOp.Seek -> when (op.command) {
                SEEK_NEXT, SEEK_NEXT_ITEM -> ShareOp.Skip(true, key(current))
                SEEK_PREVIOUS, SEEK_PREVIOUS_ITEM -> ShareOp.Skip(false, key(current))
                else -> ShareOp.Go(key(op.index).takeIf { op.index != current }, op.positionMs)
            }
            is RemoteOp.Play -> ShareOp.Play(op.play)
            is RemoteOp.Repeat -> ShareOp.Repeat(op.mode)
            is RemoteOp.Shuffle -> ShareOp.Shuffle(op.on)
            is RemoteOp.Volume -> ShareOp.Volume(op.volume, op.step)
            // The host's player looks after itself, and where it plays is the host's to say.
            RemoteOp.Prepare, RemoteOp.Stop, is RemoteOp.Release, is RemoteOp.Private, is RemoteOp.Answer, is RemoteOp.LetGo -> null
        }
    }
    // Player.COMMAND_SEEK_TO_…: plain numbers, to keep this free of Android.
    private const val SEEK_PREVIOUS_ITEM = 6
    private const val SEEK_PREVIOUS = 7
    private const val SEEK_NEXT_ITEM = 8
    private const val SEEK_NEXT = 9

    /** Where in [queue] something goes to be after [after]: never into what's been played. Null: that song's gone, so next. */
    fun placeAfter(queue: List<QueueEntry>, current: Int, after: String?): Int {
        val i = if (after == null) -1 else queue.indexOfFirst { it.key == after }
        return (if (after != null && i < 0) current + 1 else i + 1).coerceIn(minOf(current + 1, queue.size), queue.size)
    }

    // --- Near: over Bluetooth ------------------------------------------------------------

    /** It has no signal, and the song isn't downloaded there. */
    const val NO_SIGNAL = "signal"
    /** Not on the kids' list of whoever's queue it is. */
    const val NO_APPROVAL = "approval"
    /** A kid who has as many waiting as they may ([KidAnswer.TOO_MANY]). Only for a guest whose [Ask.turns] says it knows this one: older ones take any they don't know for [NO_SIGNAL]. */
    const val NO_TURNS = "turns"

    private const val TAG_BYTES = 8
    private val random = java.security.SecureRandom()
    fun newTag(): String = hex(ByteArray(TAG_BYTES).also(random::nextBytes))

    /** What a host advertises: the version, the socket to connect to, its [tag]. All that fits: an advert holds 31 bytes, 18 of them the service's id. */
    fun advert(psm: Int, tag: String): ByteArray = byteArrayOf(VERSION.toByte(), psm.toByte()) + unhex(tag)

    /** The socket and tag in an advert; null if it isn't one this version can follow. */
    fun readAdvert(data: ByteArray?): Pair<Int, String>? =
        data?.takeIf { it.size >= 2 + TAG_BYTES && it[0].toInt() == VERSION }?.let { (it[1].toInt() and 0xff) to hex(it.copyOfRange(2, 2 + TAG_BYTES)) }

    /** What to look for, and which bits of it matter: any host, or the one that's [tag]. */
    fun advertFilter(tag: String?): Pair<ByteArray, ByteArray> =
        if (tag == null) byteArrayOf(VERSION.toByte()) to byteArrayOf(-1)
        else advert(0, tag) to ByteArray(2 + TAG_BYTES) { if (it == 1) 0 else -1 }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /**
     * Shows which server this device is on to one that's on it too, and nothing to anyone else:
     * ids of playlists everyone there can see, hashed with [salt] (only these two devices have it).
     * With more than fit, both sides pick the same ones.
     */
    fun places(lists: List<Playlist>, salt: ByteArray): List<String> {
        fun sha(vararg parts: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").run { parts.forEach(::update); digest() }
        val (ours, others) = lists.filter { it.public && !isShareList(it.name) }.partition { it.name.trim().startsWith("Seidr: ") }
        fun pick(from: List<Playlist>, n: Int) = from.map { it.id }.sortedBy { hex(sha(it.toByteArray())) }.take(n)
        return (pick(ours, PLACES) + pick(others, PLACES)).map { hex(sha(salt, it.toByteArray()).copyOf(8)) }
    }
    private const val PLACES = 40

    /**
     * Whether whoever's at the other end of a Bluetooth line, with [key], is [user], on this server, going by [lists] as the
     * server last said them: so it works with no signal, but somebody who has only just signed in isn't known until both have
     * had one. [device]: which of theirs, if they've said. [theirs]: their [places], made with [salt].
     */
    fun isWho(lists: List<Playlist>, user: String, device: String?, key: ByteArray, theirs: List<String>, salt: ByteArray, now: Long): Boolean =
        places(lists, salt).let { ours -> theirs.any { it in ours } } && DeviceKeys.isTheirs(lists, user, device, key, now)

    // --- Kids ---------------------------------------------------------------------

    enum class KidAnswer { OK, TOO_MANY, ALREADY_THERE }

    /** What to tell a kid's device whose song was left out for [answer], if anything: one that's there already isn't missed. [turns]: their [Ask.turns]. */
    fun kidRefusal(answer: KidAnswer, turns: Boolean): String? = NO_TURNS.takeIf { answer == KidAnswer.TOO_MANY && turns }

    /** The songs queued by hand, after the current one ("Next in queue"). */
    private fun waiting(queue: List<QueueEntry>, current: Int) = queue.drop(current + 1).takeWhile { it.user }

    /** Whether [user], a kid, may add [songId] now. */
    fun kidMayAdd(queue: List<QueueEntry>, current: Int, user: String, songId: String): KidAnswer {
        val waiting = waiting(queue, current)
        return when {
            waiting.any { it.songId == songId } -> KidAnswer.ALREADY_THERE
            waiting.count { same(it.by, user) } >= KID_WAITING -> KidAnswer.TOO_MANY
            else -> KidAnswer.OK
        }
    }

    /**
     * Where [user]'s next song goes in "Next in queue": after everyone has had as many
     * turns as they have, so a kid who adds three doesn't hold up one who adds one later.
     * Songs a grown-up queued keep their place.
     */
    fun kidPlace(queue: List<QueueEntry>, current: Int, user: String, kids: Set<String>): Int {
        val waiting = waiting(queue, current)
        val mine = waiting.count { same(it.by, user) }
        val turns = mutableMapOf<String, Int>()
        waiting.forEachIndexed { i, e ->
            val who = e.by?.trim()?.lowercase()?.takeIf { it in kids } ?: return@forEachIndexed
            val turn = turns.getOrDefault(who, 0)
            if (turn > mine) return current + 1 + i
            turns[who] = turn + 1
        }
        return (current + 1 + waiting.size).coerceAtMost(queue.size)
    }

    fun same(a: String?, b: String?) = a != null && b != null && a.trim().equals(b.trim(), ignoreCase = true)
}
