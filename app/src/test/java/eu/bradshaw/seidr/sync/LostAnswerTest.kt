package eu.bradshaw.seidr.sync

import eu.bradshaw.seidr.TinyServer
import eu.bradshaw.seidr.TinyServer.Companion.no
import eu.bradshaw.seidr.TinyServer.Companion.ok
import eu.bradshaw.seidr.data.StockRules.Play
import eu.bradshaw.seidr.data.db.EditType
import eu.bradshaw.seidr.data.db.PendingEdit
import eu.bradshaw.seidr.data.db.PendingScrobble
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** The server did as it was asked, but its answer never came: asking again mustn't do it twice. */
class LostAnswerTest {
    private val songs = mutableListOf("a", "b", "a")
    /** Songs the server leaves out of its answer, though it counts them. */
    private var cut = 0
    /** Does it, and hangs up. */
    private var mute = false
    private var refusal: Int? = null
    /** What somebody else does right after the next edit. */
    private var meanwhile: (() -> Unit)? = null
    private val scrobbles = mutableListOf<String>()

    private val server = TinyServer { call, params ->
        refusal?.let { return@TinyServer no(it) }
        when (call) {
            "getPlaylist" -> ok(""""playlist":{"id":"p","name":"n","songCount":${songs.size},"entry":[${songs.dropLast(cut).joinToString(",") { """{"id":"$it","title":"$it"}""" }}]}""")
            "updatePlaylist" -> {
                params["songIdToAdd"]?.let { songs += it }
                params["songIndexToRemove"]?.forEach { songs.removeAt(it.toInt()) }
                meanwhile?.invoke(); meanwhile = null
                if (mute) null else ok()
            }
            "scrobble" -> { scrobbles += params.getValue("id"); ok() }
            else -> ok()
        }
    }

    @After fun close() = server.close()

    private val queue = object : EditQueue {
        val list = mutableListOf<PendingEdit>()
        var next = 1L
        override suspend fun insertEdit(edit: PendingEdit) { list += edit.copy(id = next++) }
        override suspend fun edits() = list.toList()
        override suspend fun noteEdit(id: Long, before: Int) { list.replaceAll { if (it.id == id) it.copy(before = before) else it } }
        override suspend fun deleteEdit(id: Long) { list.removeAll { it.id == id } }
    }
    private val client = server.client()
    private val taken = mutableListOf<Set<String>>()
    private val editor = PlaylistEditor({ client.strict }, queue, taking = object : Taking {
        override suspend fun <T> around(playlistId: String, change: PlaylistChange, write: suspend () -> T): T {
            val gone = if (change is PlaylistChange.Songs) change.was.toSet() - change.now.toSet() else songs.toSet()
            return write().also { if (gone.isNotEmpty()) taken += gone }
        }
    }) {}

    @Test fun `an add that got there isn't sent again`() = runBlocking {
        mute = true
        assertEquals(EditResult.Queued, editor.add("p", listOf("c", "c", "a"), seen = songs.toList()))
        mute = false
        editor.replayPending()
        assertEquals(listOf("a", "b", "a", "c", "c", "a"), songs)
        assertEquals(0, queue.list.size)
    }

    @Test fun `nor one whose answer was lost while it was being replayed`() = runBlocking {
        queue.insertEdit(PendingEdit(playlistId = "p", type = EditType.ADD, songId = "a"))
        mute = true
        editor.replayPending()
        assertEquals(1, queue.list.size)
        mute = false
        editor.replayPending()
        assertEquals(listOf("a", "b", "a", "a"), songs)
        assertEquals(0, queue.list.size)
    }

    @Test fun `a remove that got there doesn't take the song's other place too`() = runBlocking {
        mute = true
        assertEquals(EditResult.Queued, editor.remove("p", "a", 2))
        mute = false
        editor.replayPending()
        assertEquals(listOf("a", "b"), songs)
        assertEquals(0, queue.list.size)
    }

    @Test fun `what they took out themselves is said, now or once it's sent`() = runBlocking {
        editor.add("p", listOf("c"))
        editor.remove("p", "b", 1)
        // One of two that are the same leaves the other.
        repeat(2) {
            queue.insertEdit(PendingEdit(playlistId = "p", type = EditType.REMOVE, songId = "a"))
            editor.replayPending()
        }
        editor.add("p", listOf("a"))
        editor.undoAdd("p", listOf("c"))
        editor.delete("p")
        assertEquals(listOf(setOf("b"), setOf("a"), setOf("c"), setOf("a")), taken)
    }

    @Test fun `edits that never got there all go, in order`() = runBlocking {
        for (e in listOf(EditType.ADD to "c", EditType.ADD to "c", EditType.REMOVE to "a", EditType.REMOVE to "c")) {
            queue.insertEdit(PendingEdit(playlistId = "p", type = e.first, songId = e.second))
        }
        editor.replayPending()
        assertEquals(listOf("b", "a", "c"), songs)
        assertEquals(0, queue.list.size)
        assertEquals("one fetch does for the adds", 3, server.asked.count { it == "getPlaylist" })
    }

    @Test fun `a remove goes by the list as it is by then, not as it was for the last one`() = runBlocking {
        songs.clear(); songs += listOf("x", "a", "b", "c")
        for (id in listOf("a", "b")) queue.insertEdit(PendingEdit(playlistId = "p", type = EditType.REMOVE, songId = id))
        // Another device takes one out just after the first.
        meanwhile = { songs.remove("x") }
        editor.replayPending()
        assertEquals(listOf("c"), songs)
    }

    @Test fun `a list that came cut short decides nothing`() = runBlocking {
        cut = 1
        assertEquals(EditResult.Queued, editor.remove("p", "a", 2))
        editor.replayPending()
        assertEquals(listOf("a", "b", "a"), songs)
        assertEquals(1, queue.list.size)
        cut = 0
        editor.replayPending()
        assertEquals(listOf("a", "b"), songs)
    }

    @Test fun `a login that needs putting right keeps the edits`() = runBlocking {
        for (code in listOf(40, 41, 44)) {
            queue.list.clear()
            queue.insertEdit(PendingEdit(playlistId = "p", type = EditType.ADD, songId = "c"))
            refusal = code
            editor.replayPending()
            assertEquals("$code", 1, queue.list.size)
        }
        refusal = 70
        editor.replayPending()
        assertEquals(0, queue.list.size)
    }

    @Test fun `a play the server's log has already isn't counted twice`() = runBlocking {
        val waiting = listOf(PendingScrobble(1, "s1", 10_400), PendingScrobble(2, "s1", 300_000), PendingScrobble(3, "s2", 600_000))
        val left = waiting.map { it.id }.toMutableList()
        Plays.replay(client.strict, waiting, logged = { since -> listOf(Play("s1", 10_000), Play("s2", 900_000)).filter { it.at >= since } }) { left -= it }
        assertEquals(listOf("s1", "s2"), scrobbles)
        assertEquals(emptyList<Long>(), left)
        // A server that can't say gets them all, as ever.
        scrobbles.clear()
        Plays.replay(client.strict, waiting) {}
        assertEquals(listOf("s1", "s1", "s2"), scrobbles)
    }
}
