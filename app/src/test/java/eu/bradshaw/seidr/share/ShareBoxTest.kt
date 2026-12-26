package eu.bradshaw.seidr.share

import eu.bradshaw.seidr.TinyServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareBoxTest {
    /** Each list's comment and when it last changed, by id. */
    private val lists = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    private val server = TinyServer { call, p ->
        when (call) {
            "getPlaylists" -> TinyServer.ok(""""playlists":{"playlist":[${lists.entries.joinToString(",") { (id, l) ->
                """{"id":"$id","name":"${ShareRules.NAME}","owner":"sam","comment":"${l.first}","changed":"${l.second}"}""" }}]}""")
            "deletePlaylist" -> { lists.remove(p["id"]!!.first()); TinyServer.ok() }
            else -> TinyServer.no(0)
        }
    }
    private val api = server.client().strict
    private fun asking(device: String) = ShareRules.encode(ShareNote(ask = Ask("s", device, "jo", "tv")))

    @Test fun aListJustMadeIsntSweptUp() = runBlocking {
        lists += mapOf("mine" to (asking("me") to "1"), "theirs" to (asking("tablet") to "1"), "new" to ("" to "1"), "old" to ("" to "1"), "busy" to ("" to "1"))
        val blank = ShareBox.sweep(api, "sam", "me")
        assertEquals(setOf("theirs", "new", "old", "busy"), lists.keys.toSet())
        // A minute later one has its note, and another's been touched.
        lists["new"] = asking("tablet") to "2"
        lists["busy"] = "" to "2"
        ShareBox.sweepBlank(api, "sam", blank)
        assertEquals(setOf("theirs", "new", "busy"), lists.keys.toSet())
    }
}
