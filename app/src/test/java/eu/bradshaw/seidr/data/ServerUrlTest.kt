package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.ResponseStore
import eu.bradshaw.seidr.data.api.SubsonicClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class ServerUrlTest {
    @Test fun `an address is taken however it's typed`() {
        for ((typed, url) in listOf(
            "music.example" to "http://music.example", " https://music.example/ " to "https://music.example",
            "HTTPS://music.example" to "https://music.example", "Http://192.168.1.20:4533/rest" to "http://192.168.1.20:4533",
            "httpserver.lan" to "http://httpserver.lan",
        )) {
            assertEquals(typed, url, Settings.normaliseUrl(typed))
            assertTrue(typed, Settings.isAddress(url))
        }
    }

    /** Typed at the login, or sent by a stranger with their music: thrown on one of OkHttp's own threads, anything but an IOException closes the app. */
    @Test fun `one that isn't an address only fails`() {
        val uncaught = mutableListOf<Throwable>()
        val was = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> synchronized(uncaught) { uncaught += e } }
        try {
            for (typed in listOf("http://[", "", "http://a b", "music.example:99999", "http://%zz", "http://\u0000")) {
                val url = Settings.normaliseUrl(typed)
                assertEquals(typed, false, Settings.isAddress(url))
                val http = OkHttpClient()
                val client = SubsonicClient({ ServerConfig(url, "sam", "pw") }, "salt", http, ResponseStore(Files.createTempDirectory("url").toFile()), ServerStatus(CoroutineScope(Dispatchers.Unconfined)))
                val error = runCatching { runBlocking { client.strict.ping() } }.exceptionOrNull()
                assertTrue("$typed: $error", error is IOException)
                http.dispatcher.executorService.run { shutdown(); awaitTermination(5, TimeUnit.SECONDS) }
            }
            Thread.sleep(100)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(was)
        }
        assertEquals(emptyList<Throwable>(), uncaught)
    }
}
