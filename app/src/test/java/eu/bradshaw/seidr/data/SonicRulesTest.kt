package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Artist
import eu.bradshaw.seidr.data.api.Envelope
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.data.api.ok
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class SonicRulesTest {
    private fun songs(ids: String) = ids.map { Song(it.toString(), it.toString()) }
    private fun List<Song>.ids() = joinToString("") { it.id }

    @Test fun `a radio is the song, then the server's list in its order`() {
        assertEquals("adcb", SonicRules.radio(songs("a")[0], songs("dcb")).ids())
        // Said twice, or the song itself: once is enough.
        assertEquals("adc", SonicRules.radio(songs("a")[0], songs("dadc")).ids())
    }

    @Test fun `a radio leaves out what a kid can't play, and stops at its length`() {
        val list = songs("bcd").map { if (it.id == "c") it.copy(locked = true) else it }
        assertEquals("abd", SonicRules.radio(songs("a")[0], list).ids())
        val many = List(300) { Song("s$it", "") }
        assertEquals(SonicRules.RADIO, SonicRules.radio(songs("a")[0], many).size)
    }

    @Test fun `with nothing similar there's no radio`() {
        assertEquals("", SonicRules.radio(songs("a")[0], emptyList()).ids())
        assertEquals("", SonicRules.radio(songs("a")[0], songs("a")).ids())
    }

    @Test fun `a journey is the server's way, if there's anything on it`() {
        assertEquals("axyb", SonicRules.journey(songs("axyb")).ids())
        assertEquals("", SonicRules.journey(songs("ab")).ids())
    }

    @Test fun `an artist named twice shows once, and never as like themselves`() {
        val list = listOf("d", "s", "a", "d", "").map { Artist(it, it) }
        assertEquals(listOf("d", "s"), SonicRules.artists("a", list).map { it.id })
    }

    @Test fun `Navidrome's answers are read`() {
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
        fun read(s: String) = json.decodeFromString<Envelope>("""{"subsonic-response":{"status":"ok",$s}}""").ok()
        val r = read(""""sonicMatch":[{"entry":{"id":"1","title":"One"},"similarity":0.97},{"entry":{"id":"2","title":"Two"},"similarity":-1}]""")
        assertEquals("12", r.sonicMatch.mapNotNull { it.entry }.ids())
        val a = read(""""artistInfo2":{"biography":"x","similarArtist":[{"id":"9","name":"Danheim","coverArt":"ar-9"}]}""")
        assertEquals("ar-9", a.artistInfo2?.similarArtist?.single()?.coverArt)
    }
}
