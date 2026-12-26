package eu.bradshaw.seidr.sync

import android.util.Log
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.sync.DeletionRules.DAY_MS
import eu.bradshaw.seidr.sync.DeletionRules.Held
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** What [DeletionRules] goes by for one account, between passes. */
interface Losses {
    fun held(): Held?
    fun setHeld(held: Held?)
    /** Songs passes took from them since then. */
    fun lostSince(since: Long): Set<String>
    fun noteLost(songs: Set<String>, now: Long)
    /** Songs they took out of [source] on this device lately. */
    fun byHand(source: String, now: Long): Set<String>
    /**
     * Those have now been let go of. If the list has been [seen], so are any it still has a while after: Navidrome works a
     * folder's songs out again only some seconds after it last did, but by then the change has arrived.
     */
    fun byHandDone(source: String, songs: Set<String>, now: Long, seen: Boolean)
}

/**
 * Every account's [Losses], a file each in [dir] (this device's own: never backed up), so a restart
 * doesn't lose a question. One that can't be read counts as none.
 */
class LossStore(private val dir: File) {
    @Serializable
    private data class Kept(
        val held: Held? = null,
        val lost: Map<String, Long> = emptyMap(),
        /** By source, then song: when. */
        val byHand: Map<String, Map<String, Long>> = emptyMap(),
    )

    private companion object {
        const val ARRIVED_MS = 60_000L
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val kept = HashMap<String, Kept>()

    private val _held = MutableStateFlow<Map<String, Held>>(emptyMap())
    /** What's held for each account ([Profile.id]) looked at so far, answered or not. */
    val held: StateFlow<Map<String, Held>> = _held.asStateFlow()

    private fun file(owner: String) = File(dir, "${Profile.keyOf(owner)}.json")

    private fun read(owner: String): Kept = kept.getOrPut(owner) {
        val f = file(owner)
        val k = try {
            if (f.isFile) json.decodeFromString<Kept>(f.readText()) else Kept()
        } catch (e: Exception) {
            Log.w("Sync", "couldn't read what's held: $e")
            Kept()
        }
        show(owner, k)
        k
    }

    private fun show(owner: String, k: Kept) = _held.update { if (k.held == null) it - owner else it + (owner to k.held) }

    @Synchronized private fun <T> look(owner: String, block: (Kept) -> T): T = block(read(owner))

    @Synchronized private fun change(owner: String, block: (Kept) -> Kept) {
        val was = read(owner)
        val now = block(was)
        if (now == was) return
        kept[owner] = now
        show(owner, now)
        try {
            dir.mkdirs()
            val part = File(dir, file(owner).name + ".part")
            part.writeText(json.encodeToString(Kept.serializer(), now))
            if (!part.renameTo(file(owner))) throw IOException("couldn't move it into place")
        } catch (e: IOException) {
            Log.w("Sync", "couldn't keep what's held: $e")
        }
    }

    /** Reads what an earlier run left for [owner], so it can be asked before the first pass. Returns what's held. */
    fun load(owner: String): Held? = look(owner) { it.held }

    /** [owner] took [songs] out of [source] here themselves, so there's nothing to ask about those. */
    fun tookOut(owner: String, source: String, songs: Collection<String>, now: Long = System.currentTimeMillis()) = change(owner) { k ->
        k.copy(byHand = k.byHand + (source to k.byHand[source].orEmpty().filterValues { now - it in 0 until DAY_MS } + songs.associateWith { now }))
    }

    /** What [owner] said to [asked]. Nothing if it's another question by now. */
    fun answer(owner: String, asked: Held, answer: DeletionRules.Answer, now: Long = System.currentTimeMillis()) = change(owner) { k ->
        if (k.held?.songs == asked.songs) k.copy(held = k.held.copy(answer = answer, answeredAt = now)) else k
    }

    /** [owner] signed out for good. */
    @Synchronized fun forget(owner: String) {
        kept -= owner
        _held.update { it - owner }
        file(owner).delete()
    }

    fun of(owner: String) = object : Losses {
        override fun held() = look(owner) { it.held }
        override fun setHeld(held: Held?) = change(owner) { it.copy(held = held) }
        override fun lostSince(since: Long) = look(owner) { k -> k.lost.filterValues { it >= since }.keys.toSet() }
        override fun noteLost(songs: Set<String>, now: Long) = change(owner) { k ->
            k.copy(lost = k.lost.filterValues { it >= now - DAY_MS } + songs.associateWith { now })
        }
        override fun byHand(source: String, now: Long) = look(owner) { k -> k.byHand[source].orEmpty().filterValues { now - it in 0 until DAY_MS }.keys.toSet() }
        override fun byHandDone(source: String, songs: Set<String>, now: Long, seen: Boolean) = change(owner) { k ->
            val left = k.byHand[source].orEmpty().filter { (id, at) -> id !in songs && !(seen && now - at >= ARRIVED_MS) }
            k.copy(byHand = if (left.isEmpty()) k.byHand - source else k.byHand + (source to left))
        }
    }
}

/**
 * Does [edit] to a list, and has [note] told which of its [songs] that took out: what else the server loses, a sync asks
 * about. If they can't be had, nothing's noted. An edit that threw may have got there all the same.
 */
suspend fun <T> notingTaken(songs: suspend () -> List<String>?, note: (List<String>) -> Unit, edit: suspend () -> T): T {
    val before = songs()
    try {
        return edit()
    } finally {
        val now = if (before != null) songs()?.toSet() else null
        if (now != null) before?.filterNot { it in now }?.takeIf { it.isNotEmpty() }?.let(note)
    }
}
