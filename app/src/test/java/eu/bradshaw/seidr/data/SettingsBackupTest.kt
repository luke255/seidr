package eu.bradshaw.seidr.data

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A file of settings. The same one is read in Seiðr for Linux's tests. */
class SettingsBackupTest {
    private val file = """{"seidr":"settings","v":1,"at":1798761600000,"set":{"advanced_settings":{"v":true,"t":5},"played":{"v":{"p1":10,"gone":20},"t":20},""" +
        """"sort.gone":{"v":"title","t":3},"sort.p1":{"v":"title","t":3},"theme":{}},"here":{"replay_gain":null,"vis_loved":["a/b.milk"],"wifi_only":false}}"""

    @Test fun `it reads back as it was written`() {
        val b = SettingsBackup.read(file)!!
        assertEquals(1798761600000, b.at)
        assertEquals(b, SettingsBackup.read(SettingsBackup.write(b)))
        assertEquals(false, b.on("wifi_only"))
        assertNull(b.on("replay_gain"))
        assertNull(b.on("a newer one's"))
        assertEquals(setOf("a/b.milk"), b.texts("vis_loved"))
    }

    @Test fun `what's the default in it is put back to that, and playlists that are gone stay gone`() {
        val b = SettingsBackup.read(file)!!
        val all = b.changes(null)
        assertEquals(setOf("advanced_settings", "played", "sort.gone", "sort.p1", "theme"), all.keys)
        assertNull(all["theme"])
        val some = b.changes(setOf("p1"))
        assertEquals(setOf("advanced_settings", "played", "sort.p1", "theme"), some.keys)
        assertEquals(mapOf("p1" to 10L), SyncedRules.plays(some["played"]!!))
    }

    @Test fun `what devices know each other by is never in it, nor taken from one`() {
        val set = DeviceKeys.put(ConnectSecret.make(mapOf("theme" to SyncedValue(JsonPrimitive("red"), 1)), 1), "d1", "f".repeat(64), 1) +
            (SyncedRules.PICTURE to SyncedValue(JsonPrimitive(true), 1))
        assertEquals(4, set.size)
        assertEquals(setOf("theme"), SettingsBackup.read(SettingsBackup.write(SettingsBackup(set = set)))!!.set.keys)
        assertEquals(setOf("theme"), SettingsBackup(set = set).changes(null).keys)
    }

    @Test fun `anything else isn't one`() {
        for (text in listOf("", "{}", "[]", "null", """{"v":1,"at":5,"set":{}}""", file.replace("\"v\":1,\"at\"", "\"v\":2,\"at\""), file.dropLast(1)))
            assertNull(text, SettingsBackup.read(text))
        assertEquals(JsonNull, SettingsBackup.read(file)!!.set["theme"]!!.value)
    }
}
