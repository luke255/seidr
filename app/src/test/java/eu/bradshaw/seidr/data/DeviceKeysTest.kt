package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.connect.ConnectKeys
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.share.ShareRules
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceKeysTest {
    private val day = 24 * 60 * 60_000L
    private val now = 1_800_000_000_000L
    private val holly = ConnectKeys.newKeyPair().public.encoded
    private val mallory = ConnectKeys.newKeyPair().public.encoded

    private fun profile(owner: String, vararg devices: Pair<String, ByteArray>, at: Long = now) = Playlist(
        id = "profile-$owner", name = "Seidr: Profile", owner = owner, public = true,
        comment = SyncedRules.encode(SyncedComment(SyncedDoc(set = devices.fold(emptyMap()) { set, (id, key) -> DeviceKeys.put(set, id, ConnectKeys.fingerprint(key), at) }))),
    )
    private val everyones = Playlist(id = "all", name = "Everyone's", owner = "luke", public = true)
    private val lists = listOf(everyones, profile("Holly", "h1" to holly), profile("mallory", "m1" to mallory))

    @Test fun `a device is whoever's list it's in`() {
        assertTrue(DeviceKeys.isTheirs(lists, "holly ", null, holly, now))
        assertTrue(DeviceKeys.isTheirs(lists, "holly", "h1", holly, now))
        assertFalse(DeviceKeys.isTheirs(lists, "holly", "h2", holly, now))
        // Only they can write there.
        assertFalse(DeviceKeys.isTheirs(lists, "holly", null, mallory, now))
        assertFalse(DeviceKeys.isTheirs(lists, "luke", null, holly, now))
        assertFalse(DeviceKeys.isTheirs(listOf(everyones), "holly", null, holly, now))
        // Nor does a list of another name count.
        assertFalse(DeviceKeys.isTheirs(lists.map { it.copy(name = "Seidr: Profiles") }, "holly", null, holly, now))
    }

    @Test fun `over Bluetooth a name alone isn't enough`() {
        val salt = ByteArray(16) { 7 }
        val places = ShareRules.places(lists, salt)
        assertTrue(ShareRules.isWho(lists, "holly", null, holly, places, salt, now))
        assertTrue(ShareRules.isWho(lists, "holly", "h1", holly, places, salt, now))
        // Mallory's on this server, and says Holly.
        assertFalse(ShareRules.isWho(lists, "holly", null, mallory, places, salt, now))
        assertFalse(ShareRules.isWho(lists, "holly", "h1", mallory, places, salt, now))
        // Holly's real key, from another server.
        assertFalse(ShareRules.isWho(lists, "holly", null, holly, ShareRules.places(lists, ByteArray(16)), salt, now))
        // Holly has only just signed in, and this device hasn't heard.
        assertFalse(ShareRules.isWho(listOf(everyones), "holly", null, holly, places, salt, now))
    }

    @Test fun `an entry is renewed monthly and lapses after three`() {
        val set = DeviceKeys.put(emptyMap(), "h1", "f", now)
        assertSame(set, DeviceKeys.put(set, "h1", "f", now + 29 * day))
        assertEquals(now + 31 * day, DeviceKeys.put(set, "h1", "f", now + 31 * day).values.single().at)
        assertEquals(mapOf("h1" to "f"), DeviceKeys.read(set, now + 89 * day))
        assertEquals(emptyMap<String, String>(), DeviceKeys.read(set, now + 90 * day))
        // A new key at once, and newer than the last whatever the clock says.
        assertEquals(SyncedValue(JsonPrimitive("g"), now + 1), DeviceKeys.put(set, "h1", "g", now - day).values.single())
    }

    @Test fun `signing out takes it back, and in again puts it back`() {
        val set = DeviceKeys.put(mapOf("theme" to SyncedValue(JsonPrimitive("sky"), 5)), "h1", "f", now)
        val out = DeviceKeys.takeBack(set, "h1", now)!!
        assertEquals(emptyMap<String, String>(), DeviceKeys.read(out, now))
        assertEquals(set["theme"], out["theme"])
        // Another of their devices still has the old one: the later wins.
        assertEquals(out, SyncedRules.merge(set, out))
        assertNull(DeviceKeys.takeBack(out, "h1", now))
        assertEquals(mapOf("h1" to "f"), DeviceKeys.read(DeviceKeys.put(out, "h1", "f", now), now))
    }

    @Test fun `a device isn't a choice worth an earlier version`() {
        val was = SyncedComment(SyncedDoc(at = 1, set = mapOf("theme" to SyncedValue(JsonPrimitive("sky"), 5))))
        val next = SyncedRules.next(was, DeviceKeys.put(was.now.set, "h1", "f", now), now)
        assertEquals(emptyList<SyncedDoc>(), next.before)
        assertEquals(mapOf("h1" to "f"), DeviceKeys.read(next.now.set, now))
    }
}
