package eu.bradshaw.seidr.playback

import kotlinx.serialization.Serializable

/**
 * A queue entry taken out of the player because its song is in Bad: Songs
 * (or, signed in as a kid, isn't approved),
 * remembered with its neighbours' keys so it can go back where it was once
 * the song is fixed (taken off that playlist).
 */
@Serializable
data class HiddenEntry(val entry: QueueEntry, val prevKey: String?, val nextKey: String?)

/**
 * Pure bookkeeping for hidden entries; [PlaybackService] applies the results to
 * the player. Keys are queue-slot keys (media ids), unique per slot.
 */
object HiddenQueue {
    /** The indexes of [keys] to hide, ascending, each with its nearest visible neighbours. */
    fun hide(keys: List<String>, bad: Set<String>) = hide(keys) { it in bad }

    /** As above, for songs [bad] says are out. */
    fun hide(keys: List<String>, bad: (String) -> Boolean): List<Triple<Int, String?, String?>> {
        val hide = keys.indices.filter { bad(songIdOf(keys[it])) }
        if (hide.isEmpty()) return emptyList()
        val set = hide.toSet()
        return hide.map { i ->
            val prev = (i - 1 downTo 0).firstOrNull { it !in set }?.let(keys::get)
            val next = (i + 1 until keys.size).firstOrNull { it !in set }?.let(keys::get)
            Triple(i, prev, next)
        }
    }

    /**
     * [hidden] with [more]. An entry is hidden once, however often it was found in the queue:
     * one can come back while it's hidden (a queue returning from another device, or a change
     * made from a screen that was behind), and would then be restored twice.
     */
    fun add(hidden: List<HiddenEntry>, more: List<HiddenEntry>): List<HiddenEntry> {
        val keys = more.mapTo(HashSet()) { it.entry.key }
        return hidden.filter { it.entry.key !in keys } + more.distinctBy { it.entry.key }
    }

    /** Swap [from] until [to] in the queue for that part ([newFrom] until [newTo]) of the new one. */
    data class Edit(val from: Int, val to: Int, val newFrom: Int, val newTo: Int)

    /**
     * What turns [old] into [new] around the entry [current], which is in both and isn't touched. Nor is the first
     * one after it that's in both, so there's always something to play next, should the song end partway. At most
     * three edits, the last part of the queue first, so each one's indexes are right when it's made. An edit for
     * every song would have everything that follows the queue read all of it again, hundreds of times.
     */
    fun edits(old: List<String>, new: List<String>, current: String?): List<Edit> {
        val o = old.indexOf(current)
        val n = new.indexOf(current)
        if (o < 0 || n < 0) return listOfNotNull(edit(old, 0, old.size, new, 0, new.size))
        val later = new.drop(n + 1).toSet()
        val next = (o + 1 until old.size).firstOrNull { old[it] in later } ?: old.size
        val newNext = if (next < old.size) new.lastIndexOf(old[next]) else new.size
        return listOfNotNull(
            if (next < old.size) edit(old, next + 1, old.size, new, newNext + 1, new.size) else null,
            edit(old, o + 1, next, new, n + 1, newNext),
            edit(old, 0, o, new, 0, n),
        )
    }

    private fun edit(old: List<String>, from: Int, to: Int, new: List<String>, newFrom: Int, newTo: Int): Edit? {
        var a = from; var b = to; var c = newFrom; var d = newTo
        while (a < b && c < d && old[a] == new[c]) { a++; c++ }
        while (a < b && c < d && old[b - 1] == new[d - 1]) { b--; d-- }
        return if (a == b && c == d) null else Edit(a, b, c, d)
    }

    data class Restore(
        /** The new timeline: [keys] with restored entries inserted. */
        val keys: List<String>,
        /** Restored entries by key. */
        val restored: Map<String, QueueEntry>,
        /** Entries that stay hidden. */
        val hidden: List<HiddenEntry>,
    )

    /**
     * Puts back every hidden entry whose song is no longer [bad]: after the
     * entry it followed, else before the one it preceded. Entries hidden next to
     * each other keep their order. An entry whose neighbours are both gone (the
     * queue was replaced since) is dropped, whether or not it's still bad; one
     * that had no neighbours (its whole queue was bad) only returns to an empty queue.
     * One that's in the queue already is dropped too.
     */
    fun restore(keys: List<String>, hidden: List<HiddenEntry>, bad: Set<String>) = restore(keys, hidden) { it in bad }

    fun restore(keys: List<String>, hidden: List<HiddenEntry>, bad: (String) -> Boolean): Restore {
        val out = keys.toMutableList()
        val here = keys.toSet()
        val pending = hidden.filter { it.entry.key !in here }.distinctBy { it.entry.key }.toMutableList()
        val restored = linkedMapOf<String, QueueEntry>()
        // The last entry put back after each anchor (START for the queue's start), so siblings stay in order.
        val chain = mutableMapOf<String, String>()
        var progress = true
        while (progress) {
            progress = false
            for (h in pending.toList()) {
                if (bad(h.entry.songId)) continue
                val anchor = h.prevKey ?: START
                val after = chain[anchor]?.takeIf { it in out } ?: h.prevKey
                val pos = when {
                    after != null && out.indexOf(after) >= 0 -> out.indexOf(after) + 1
                    // Was at the start: before its old successor, or into a queue that's otherwise empty.
                    h.prevKey == null && (h.nextKey in out || (h.nextKey == null && keys.isEmpty())) -> 0
                    h.nextKey != null && out.indexOf(h.nextKey) >= 0 -> out.indexOf(h.nextKey)
                    else -> continue
                }
                out.add(pos, h.entry.key)
                restored[h.entry.key] = h.entry
                chain[anchor] = h.entry.key
                pending.remove(h)
                progress = true
            }
        }
        // Keep what can still find its place: a neighbour in the queue, or in another hidden entry.
        val live = out.toSet() + pending.map { it.entry.key }
        val kept = pending.filter { h ->
            bad(h.entry.songId) &&
                ((h.prevKey == null && h.nextKey == null && keys.isEmpty()) || h.prevKey in live || h.nextKey in live)
        }
        return Restore(out, restored, kept)
    }

    private const val START = "\u0000start"
}
