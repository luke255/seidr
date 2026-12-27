package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.ServerAwayException
import eu.bradshaw.seidr.data.api.SubsonicException
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ConnectSecretTest {
    private fun made(at: Long) = ConnectSecret.make(emptyMap(), at)
    private fun list(set: Map<String, SyncedValue>) = SyncedRules.encode(SyncedComment(SyncedDoc(set = set)))

    /** Nothing that only keeps the server away may leave a device with less than it should have. */
    @Test
    fun withNoneYetItWaitsRatherThanDoWithLess() {
        assertEquals(OwnSecret.Unknown, ConnectSecret.of(guest = false, emptyMap(), cant = false))
        for (e in listOf(IOException("no signal"), ServerAwayException(503), SubsonicException(40, "wrong password"))) assertFalse("$e", ConnectSecret.refused(e))
    }

    @Test
    fun onlyTheServerCanSayThereIsNone() {
        assertTrue(ConnectSecret.refused(SubsonicException(50, "not allowed")))
        assertEquals(OwnSecret.None, ConnectSecret.of(guest = false, emptyMap(), cant = true))
        assertEquals(OwnSecret.None, ConnectSecret.of(guest = true, emptyMap(), cant = false))
    }

    @Test
    fun oneThereHasBeenIsNeverGivenUp() {
        val set = made(5)
        val kept = OwnSecret.Kept(ConnectSecret.read(set)!!)
        assertEquals(32, kept.bytes.size)
        assertEquals(kept, ConnectSecret.of(guest = false, set, cant = true))
        // The list is gone, or lost it: it's put back.
        assertEquals(set, SyncedRules.merge(SyncedRules.read(SyncedList.SETTINGS, null), set))
    }

    @Test
    fun ofTwoMadeAtOnceBothDevicesTakeTheNewer() {
        val a = made(5); val b = made(6)
        assertEquals(ConnectSecret.read(b), ConnectSecret.read(SyncedRules.merge(a, b)))
        assertEquals(ConnectSecret.read(b), ConnectSecret.read(SyncedRules.merge(b, a)))
    }

    /** An older version passes on what it doesn't know, and nothing here takes it for one of its own settings. */
    @Test
    fun itsKeptByWhateverElseChanges() {
        val set = made(5)
        val noted = SyncedRules.note(set, mapOf("theme" to JsonPrimitive("blue")), { it == "theme" }, 9)
        assertEquals(ConnectSecret.read(set), ConnectSecret.read(noted))
    }

    @Test
    fun onlyTheCurrentVersionOfTheListHasIt() {
        val was = SyncedRules.parse(list(made(5) + ("theme" to SyncedValue(JsonPrimitive("blue"), 5))))!!
        val next = SyncedRules.next(was, was.now.set + ("theme" to SyncedValue(JsonPrimitive("red"), 9)), 10)
        assertEquals(ConnectSecret.read(was.now.set), ConnectSecret.read(next.now.set))
        assertEquals(setOf("theme"), next.before.single().set.keys)
    }

    @Test
    fun somethingElseByThatNameIsntOne() {
        for (v in listOf("", "short", "AAAA", "not base64 at all!")) assertNull(ConnectSecret.read(mapOf(ConnectSecret.NAME to SyncedValue(JsonPrimitive(v), 1))))
        // The new one is past it, so it's what everybody ends up with.
        val bad = mapOf(ConnectSecret.NAME to SyncedValue(JsonPrimitive("short"), 1_000))
        assertTrue(ConnectSecret.make(bad, 5)[ConnectSecret.NAME]!!.at > 1_000)
    }
}
