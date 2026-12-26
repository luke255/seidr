package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.TinyServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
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
            "updatePlaylist" -> if (lists.containsKey(id!!)) { lists[id] = p["comment"]!!.first(); TinyServer.ok() } else TinyServer.no(70)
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
        assertEquals(listOf(true, true), listOf(phone, tv).map { async(kotlinx.coroutines.Dispatchers.IO) { it.takeDown(api, "sam") } }.awaitAll())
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
}
