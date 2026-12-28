package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.TinyServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

class StatusListsTest {
    private val lists = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Has everyone taking it down look before anyone deletes. */
    private var together: CyclicBarrier? = null

    private fun entry(id: String) = """{"id":"$id","name":"${ListeningRules.NAME}","owner":"sam","public":true,"songCount":0,"comment":"${lists[id]!!.replace("\"", "\\\"")}"}"""
    private val server = TinyServer { call, p ->
        val id = p["id"]?.first() ?: p["playlistId"]?.first()
        when (call) {
            "getPlaylists" -> TinyServer.ok(""""playlists":{"playlist":[${lists.keys.joinToString(",", transform = ::entry)}]}""").also { together?.await(5, TimeUnit.SECONDS) }
            "getPlaylist" -> if (lists.containsKey(id!!)) TinyServer.ok(""""playlist":${entry(id)}""") else TinyServer.no(70)
            "createPlaylist" -> { lists["new"] = ""; TinyServer.ok(""""playlist":${entry("new")}""") }
            "updatePlaylist" -> if (lists.containsKey(id!!)) { lists[id] = p["comment"]!!.first().let { over?.invoke(it) ?: it }; TinyServer.ok() } else TinyServer.no(70)
            "setRating" -> TinyServer.ok()
            "deletePlaylist" -> if (lists.remove(id!!) != null) TinyServer.ok() else TinyServer.no(70)
            else -> TinyServer.no(0)
        }
    }
    private val api = server.client().strict

    private fun device(name: String) = DeviceStatus(name, "phone", song = "a", state = DeviceStatus.PLAY, at = 1, until = Long.MAX_VALUE)
    private suspend fun publish(w: StatusLists, name: String) = w.write(api, "sam", create = true) { l, now -> ListeningRules.withDevice(l, name, device(name), now) }

    @Test
    fun goingPrivateOnTwoDevicesAtOnceLeavesNobodyShown() = runBlocking {
        val (phone, tv) = StatusLists() to StatusLists()
        publish(phone, "phone")
        publish(tv, "tv")
        assertEquals(setOf("phone", "tv"), ListeningRules.parse(lists.values.single())!!.devices.keys)
        together = CyclicBarrier(2)
        assertEquals(listOf(true, true), listOf(phone, tv).map { async(Dispatchers.IO) { it.takeDown(api, "sam") } }.awaitAll())
        assertTrue(lists.isEmpty())
        // Nor was one read to be written back.
        assertEquals(0, server.asked.takeLast(4).count { it == "updatePlaylist" || it == "getPlaylist" })
    }

    @Test
    fun oneThatsGoneIsMadeAgain() = runBlocking {
        val phone = StatusLists()
        publish(phone, "phone")
        lists.clear()
        assertTrue(publish(phone, "phone"))
        assertEquals(1, lists.size)
    }

    /** What the list says once a write by the phone has gone through, if not what was written. */
    @Volatile private var over: ((String) -> String?)? = null
    private val scope = CoroutineScope(Dispatchers.IO)
    private val lock = Mutex()
    private val phone = StatusLists()
    private val looks = Looks(scope, lock, phone, "phone", afterMs = 50)
    @Volatile private var may = true

    private suspend fun tell(status: DeviceStatus) = lock.withLock {
        phone.write(api, "sam", create = true) { l, now -> ListeningRules.withDevice(l, "phone", status, now) }
        looks.after(api, status) { may }
    }
    private fun said() = lists.values.singleOrNull()?.let { ListeningRules.parse(it)!!.devices.mapValues { (_, s) -> s.state } }
    private fun writes() = server.asked.count { it == "updatePlaylist" }

    /** Each device writes the whole list, so one that had read it before this one wrote takes this one off again. */
    @Test
    fun whatAnotherDeviceWroteOverIsSaidAgain() = runBlocking {
        publish(StatusLists(), "tv")
        val read = lists.values.single()
        var times = 2
        over = { if (times-- > 0) read else null }
        tell(device("phone"))
        assertEquals(setOf("tv"), said()!!.keys)
        delay(1_000)
        assertEquals(mapOf("tv" to DeviceStatus.PLAY, "phone" to DeviceStatus.PLAY), said())
        // It stands, so nobody looks any more.
        val asked = server.asked.size
        delay(300)
        assertEquals(asked, server.asked.size)
    }

    @Test
    fun aServerThatKeepsSomethingElseIsToldThreeTimesMoreAtMost() = runBlocking {
        over = { "" }
        tell(device("phone"))
        delay(1_000)
        assertEquals(1 + Looks.LOOKS, writes())
        // Nor each time it's back within reach.
        lock.withLock { looks.start() }
        delay(300)
        assertEquals(1 + Looks.LOOKS, writes())
    }

    @Test
    fun whoeverWentPrivateOrLeftIsntToldOfAgain() = runBlocking {
        // On another device: the list's gone.
        tell(device("phone"))
        lists.clear()
        delay(300)
        assertTrue(lists.isEmpty())
        // Here, or someone else is in use.
        over = { "" }
        tell(device("phone"))
        looks.stop()
        tell(device("phone").copy(at = 2))
        may = false
        val writes = writes()
        delay(300)
        assertEquals(writes, writes())
        assertEquals("", lists.values.single())
    }

    @Test
    fun outOfReachItsLookedAtOnceTheServersBack() = runBlocking {
        over = { "" }
        tell(device("phone"))
        may = false
        delay(300)
        assertEquals("", lists.values.single())
        may = true
        over = null
        lock.withLock { looks.start() }
        delay(500)
        assertEquals(setOf("phone"), said()!!.keys)
    }

    @Test
    fun oneThatStoppedNeedntBeThere() = runBlocking {
        val stopped = DeviceStatus("phone", "phone", at = 2, until = 2)
        tell(device("phone"))
        val playing = lists.values.single()
        over = { "" }
        tell(stopped)
        delay(300)
        assertEquals("", lists.values.single())
        // But not as playing.
        var times = 1
        over = { if (times-- > 0) playing else null }
        tell(stopped.copy(at = 3))
        delay(500)
        assertEquals(mapOf("phone" to DeviceStatus.STOP), said())
    }
}
