package eu.bradshaw.seidr.sync

import eu.bradshaw.seidr.data.db.DownloadState
import eu.bradshaw.seidr.data.db.OfflineSource
import eu.bradshaw.seidr.data.db.SourceType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two accounts on one server, sharing one pool of files: each has an engine, and only its own claims to change. */
class SharedPoolTest {
    private val fake = FakeServer()
    private val files = FakeFiles()
    private val pool = mutableListOf<FakeStore>()
    private val lock = Mutex()
    private val lukes = FakeStore(pool)
    private val sams = FakeStore(pool)
    private val luke = SyncEngine(fake.server, lukes, files, { emptySet() }, lock = lock)
    private val sam = SyncEngine(fake.server, sams, files, { emptySet() }, lock = lock)

    private fun FakeStore.wants(id: String) {
        val sid = SourceType.sourceId(SourceType.PLAYLIST, id)
        sources[sid] = OfflineSource(sid, SourceType.PLAYLIST, id, id)
    }
    private fun onDisk() = lukes.downloads.filterValues { it.state == DownloadState.DONE }.keys

    @Test fun `a song two people want is downloaded once`() = runTest {
        fake.playlist("l", "a", "b")
        fake.playlist("s", "b", "c")
        lukes.wants("l"); sams.wants("s")
        assertEquals(2, luke.sync().queued)
        lukes.completeAll()
        assertEquals(1, sam.sync().queued)
        lukes.completeAll()
        assertEquals(setOf("a", "b", "c"), onDisk())
    }

    @Test fun `one person letting go of a song keeps it for the other`() = runTest {
        fake.playlist("l", "a", "b")
        fake.playlist("s", "b")
        lukes.wants("l"); sams.wants("s")
        luke.sync(); sam.sync(); lukes.completeAll()
        fake.edit("l") { clear() }
        fake.edit("l") { add(track("z")) }
        luke.sync()
        assertEquals(listOf("a"), files.deleted)
        assertTrue("b" in onDisk())
    }

    @Test fun `someone signed out still has their claims`() = runTest {
        fake.playlist("s", "b")
        sams.wants("s")
        sam.sync(); lukes.completeAll()
        // Only Luke syncs from here on.
        luke.sync()
        assertTrue(files.deleted.isEmpty())
        assertEquals(setOf("b"), onDisk())
    }

    @Test fun `the last one out takes the file`() = runTest {
        fake.playlist("l", "a"); fake.playlist("s", "a")
        lukes.wants("l"); sams.wants("s")
        luke.sync(); sam.sync(); lukes.completeAll()
        lukes.removeSource(SourceType.sourceId(SourceType.PLAYLIST, "l")); luke.sweep()
        assertTrue(files.deleted.isEmpty())
        sams.removeSource(SourceType.sourceId(SourceType.PLAYLIST, "s")); luke.sweep()
        assertEquals(listOf("a"), files.deleted)
    }
}
