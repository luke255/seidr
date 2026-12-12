package eu.bradshaw.seidr.data

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncedRulesTest {
    private fun s(v: String, at: Long) = SyncedValue(JsonPrimitive(v), at)
    private val all: (String) -> Boolean = { true }

    @Test fun `each setting's newest wins by itself`() {
        val phone = mapOf("theme" to s("red", 10), "sort" to s("name", 50))
        val tv = mapOf("theme" to s("sky", 20), "sort" to s("recent", 5), "grid" to s("on", 1))
        val want = mapOf("theme" to s("sky", 20), "sort" to s("name", 50), "grid" to s("on", 1))
        assertEquals(want, SyncedRules.merge(phone, tv))
        assertEquals(want, SyncedRules.merge(tv, phone))
    }

    @Test fun `the server's wins a tie`() =
        assertEquals("red", (SyncedRules.merge(mapOf("theme" to s("red", 1)), mapOf("theme" to s("sky", 1)))["theme"]!!.value as JsonPrimitive).content)

    @Test fun `a change here is newer than what it replaces, whatever the clock says`() {
        val out = SyncedRules.note(mapOf("theme" to s("red", 1_000)), mapOf("theme" to JsonPrimitive("sky")), all, now = 5)
        assertEquals(s("sky", 1_001), out["theme"])
    }

    @Test fun `taking something back is a change too`() {
        val out = SyncedRules.note(mapOf("star.loved" to s("2026", 10)), emptyMap(), all, now = 20)
        assertEquals(SyncedValue(JsonNull, 20), out["star.loved"])
        assertEquals(mapOf<String, JsonElement?>("star.loved" to null), SyncedRules.changes(mapOf("star.loved" to JsonPrimitive("2026")), out, all))
    }

    @Test fun `nothing changed here means nothing to send`() {
        val known = mapOf("theme" to s("red", 10), "gone" to SyncedValue(JsonNull, 3))
        assertEquals(known, SyncedRules.note(known, mapOf("theme" to JsonPrimitive("red")), all, now = 99))
        assertTrue(SyncedRules.changes(mapOf("theme" to JsonPrimitive("red")), known, all).isEmpty())
    }

    @Test fun `a device's old choices give way to the server's`() {
        val old = SyncedRules.note(emptyMap(), mapOf("theme" to JsonPrimitive("sky")), all, now = 500, firstTime = true)
        assertEquals("red", (SyncedRules.merge(mapOf("theme" to s("red", 40)), old)["theme"]!!.value as JsonPrimitive).content)
        // But they're the answer where it has none.
        assertEquals(old, SyncedRules.merge(emptyMap(), old))
    }

    @Test fun `names this device doesn't speak for are left alone`() {
        val known = mapOf("from.the.future" to s("x", 10), "theme" to s("red", 10))
        val out = SyncedRules.note(known, mapOf("theme" to JsonPrimitive("sky")), { it != "from.the.future" && it != "theme" }, now = 20)
        assertEquals(known, out)
        assertTrue(SyncedRules.changes(emptyMap(), known) { false }.isEmpty())
    }

    @Test fun `reads back what it writes`() {
        val c = SyncedRules.next(null, mapOf("theme" to s("red", 10), "gone" to SyncedValue(JsonNull, 3)), 100)
        assertEquals(c, SyncedRules.parse(SyncedRules.encode(c)))
    }

    @Test fun `keeps two earlier versions, and not one for every tap`() {
        val h = SyncedRules.APART_MS
        var c = SyncedRules.next(null, mapOf("theme" to s("a", 1)), 0)
        c = SyncedRules.next(c, mapOf("theme" to s("b", 2)), h)
        c = SyncedRules.next(c, mapOf("theme" to s("c", 3)), h + 5)
        fun themes() = (listOf(c.now) + c.before).map { (it.set["theme"]!!.value as JsonPrimitive).content }
        assertEquals(listOf("c", "a"), themes())
        c = SyncedRules.next(c, mapOf("theme" to s("d", 4)), 3 * h)
        c = SyncedRules.next(c, mapOf("theme" to s("e", 5)), 5 * h)
        assertEquals(listOf("e", "d", "c"), themes())
    }

    @Test fun `a damaged version falls back to the one before`() {
        val c = SyncedComment(SyncedDoc(set = mapOf("theme" to s("red", 10))), listOf(SyncedDoc(set = mapOf("theme" to s("sky", 5)))))
        val damaged = SyncedRules.encode(c).replaceFirst("{", "")
        assertEquals("sky", (SyncedRules.read(SyncedList.SETTINGS, damaged)["theme"]!!.value as JsonPrimitive).content)
        assertNull(SyncedRules.parse("hello"))
        assertNull(SyncedRules.parse(null))
    }

    @Test fun `a newer format isn't written over`() {
        assertTrue(SyncedRules.tooNew(SyncedRules.parse("""{"v":2,"at":1,"set":{}}""")))
        assertFalse(SyncedRules.tooNew(SyncedRules.parse("""{"v":1,"at":1,"set":{}}""")))
        assertFalse(SyncedRules.tooNew(null))
    }

    @Test fun `a profile list from before settings has a picture`() {
        assertTrue(SyncedRules.hasPicture(null))
        assertTrue(SyncedRules.hasPicture(""))
        assertFalse(SyncedRules.hasPicture("""{"v":1,"at":1,"set":{"theme":{"v":"red","t":4}}}"""))
        assertTrue(SyncedRules.hasPicture("""{"v":1,"at":1,"set":{"picture":{"v":true,"t":4}}}"""))
        assertFalse(SyncedRules.hasPicture("""{"v":1,"at":1,"set":{"picture":{"v":false,"t":4}}}"""))
    }

    @Test fun `knows its lists by name`() {
        assertEquals(SyncedList.PROFILE, SyncedList.of(" Seidr: Profile "))
        assertEquals(SyncedList.SETTINGS, SyncedList.of("Seidr: Settings"))
        assertNull(SyncedList.of("Seidr: Listening"))
    }
}
