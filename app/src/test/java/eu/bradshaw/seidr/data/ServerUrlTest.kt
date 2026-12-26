package eu.bradshaw.seidr.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerUrlTest {
    @Test fun `an address is taken however it's typed`() {
        for ((typed, url) in listOf(
            "music.example" to "http://music.example", " https://music.example/ " to "https://music.example",
            "HTTPS://music.example" to "https://music.example", "Http://192.168.1.20:4533/rest" to "http://192.168.1.20:4533",
            "httpserver.lan" to "http://httpserver.lan",
        )) assertEquals(typed, url, Settings.normaliseUrl(typed))
    }
}
