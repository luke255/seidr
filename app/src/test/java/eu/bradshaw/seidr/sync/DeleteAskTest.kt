package eu.bradshaw.seidr.sync

import eu.bradshaw.seidr.data.db.DownloadState
import eu.bradshaw.seidr.data.db.OfflineSource
import eu.bradshaw.seidr.data.db.SourceType
import eu.bradshaw.seidr.sync.DeletionRules.Answer
import eu.bradshaw.seidr.sync.DeletionRules.DAY_MS
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A server that has lost its music, or most of it, takes nobody's downloads without asking. */
class DeleteAskTest {
    @get:Rule val folder = TemporaryFolder()
    private val fake = FakeServer()
    private val store = FakeStore()
    private var clock = 1_000 * DAY_MS
    private val losses by lazy { LossStore(folder.root) }
    private fun engine(gate: suspend () -> TrackGate? = { null }) =
        SyncEngine(fake.server, store, FakeFiles(), now = { clock }, gate = gate, losses = losses.of("me"))
    private val engine by lazy { engine() }
    private val names = (0 until 80).map { "s$it" }

    private suspend fun start() {
        fake.playlist("p", *names.toTypedArray())
        fake.playlist("q", "x")
        for (id in listOf("p", "q")) SourceType.sourceId(SourceType.PLAYLIST, id).let { store.sources[it] = OfflineSource(it, SourceType.PLAYLIST, id, id) }
        engine.sync(); store.completeAll()
        assertEquals(81, onDisk().size)
    }
    private fun onDisk() = store.downloads.filterValues { it.state == DownloadState.DONE }.keys
    private fun held() = losses.held.value["me"]

    @Test fun `a server that comes back without its music deletes nothing until told to`() = runTest {
        start()
        fake.edit("p") { clear(); add(track("new")) }
        repeat(3) { engine.sync(); store.completeAll(); clock += 60_000 }
        assertEquals("the new one came, and all the others stayed", 82, onDisk().size)
        assertEquals(names.toSet(), held()!!.songs)
        assertEquals(listOf("p"), held()!!.from)

        // The app starts again.
        val again = LossStore(folder.root)
        assertEquals(held(), again.load("me"))

        losses.answer("me", held()!!, Answer.DELETE, clock)
        assertEquals(80, engine.sync().deleted.size)
        assertEquals(setOf("new", "x"), onDisk())
        assertNull(held())
    }

    @Test fun `the music coming back withdraws the question`() = runTest {
        start()
        fake.edit("p") { retainAll { it.id == "s0" } }
        engine.sync()
        assertEquals(79, held()!!.songs.size)
        fake.edit("p") { clear(); addAll(names.map { track(it) }) }
        assertEquals(0, engine.sync().queued)
        assertNull(held())
        assertEquals(81, onDisk().size)
    }

    @Test fun `playlists gone from the server are asked about too, and kept when told to`() = runTest {
        start()
        fake.playlists.remove("p")
        engine.sync()
        losses.answer("me", held()!!, Answer.KEEP, clock)
        clock += DAY_MS / 2
        engine.sync()
        assertEquals(81, onDisk().size)
        assertEquals(Answer.KEEP, held()!!.answer)
        clock += DAY_MS / 2
        engine.sync()
        assertNull("asked again after a day", held()!!.answer)
        assertEquals(81, onDisk().size)
    }

    @Test fun `deleting it here isn't asked about`() = runTest {
        start()
        fake.playlists.remove("p")
        losses.tookOut("me", PlaylistEditor.sourceId("p"), names, clock)
        assertEquals(80, engine.sync().deleted.size)
        assertNull(held())
    }

    @Test fun `nor is a folder's change here that the server's list only shows a moment later`() = runTest {
        start()
        losses.tookOut("me", PlaylistEditor.sourceId("p"), names - "s0", clock)
        fake.playlists.getValue("p").changed++ // its songs aren't worked out again yet
        engine.sync()
        clock += 7_000
        fake.edit("p") { retainAll { it.id == "s0" } }
        assertEquals(79, engine.sync().deleted.size)
        assertNull(held())
        assertEquals(emptySet<String>(), losses.of("me").byHand(PlaylistEditor.sourceId("p"), clock))
    }

    @Test fun `what the server loses at the same time as a change here is asked about`() = runTest {
        start()
        losses.tookOut("me", PlaylistEditor.sourceId("p"), names.take(10), clock)
        fake.edit("p") { clear() }
        assertEquals(10, engine.sync().deleted.size)
        assertEquals(names.drop(10).toSet(), held()!!.songs)
    }

    @Test fun `a change that has arrived excuses nothing the server loses later`() = runTest {
        start()
        // They're in another of the folder's playlists too, so they stay.
        losses.tookOut("me", PlaylistEditor.sourceId("p"), names.take(60), clock)
        clock += 61_000
        fake.playlists.getValue("p").changed++
        engine.sync()
        // The app's closed and opened again, and the server has lost its music.
        val again = LossStore(folder.root)
        assertEquals(emptySet<String>(), again.of("me").byHand(PlaylistEditor.sourceId("p"), clock))
        fake.edit("p") { clear() }
        val next = SyncEngine(fake.server, store, FakeFiles(), now = { clock }, gate = { null }, losses = again.of("me"))
        assertEquals(0, next.sync().deleted.size)
        assertEquals(80, again.held.value["me"]!!.songs.size)
    }

    @Test fun `a loss is asked about though another list still has what was taken out of it here`() = runTest {
        start()
        fake.edit("q") { addAll(names.map { track(it) }) }
        engine.sync()
        losses.tookOut("me", PlaylistEditor.sourceId("q"), names, clock)
        fake.edit("p") { clear() }
        engine.sync()
        assertEquals(names.toSet(), held()!!.songs)
        // It's gone from there too, and still nobody's been told to delete it.
        fake.edit("q") { retainAll { it.id == "x" } }
        engine.sync()
        assertEquals(names.toSet(), held()!!.songs)
        assertEquals(emptySet<String>(), names.toSet() - onDisk())
    }

    @Test fun `the version before's mark on a whole list excuses nothing`() = runTest {
        start()
        losses.tookOut("me", PlaylistEditor.sourceId("p"), listOf(""), clock)
        fake.edit("p") { clear() }
        assertEquals(0, engine.sync().deleted.size)
        assertEquals(80, held()!!.songs.size)
    }

    @Test fun `a kid's approvals lost wait a day, as there's nobody to ask`() = runTest {
        start()
        val kid = engine { TrackGate(setOf("x")) }
        kid.sync()
        assertEquals(81, onDisk().size)
        clock += DAY_MS
        kid.sync()
        assertEquals(setOf("x"), onDisk())
    }

    @Test fun `signing out forgets it`() = runTest {
        start()
        fake.playlists.remove("p")
        engine.sync()
        losses.forget("me")
        assertNull(LossStore(folder.root).load("me"))
    }
}
