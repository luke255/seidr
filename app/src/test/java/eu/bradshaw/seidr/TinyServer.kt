package eu.bradshaw.seidr

import eu.bradshaw.seidr.data.ServerConfig
import eu.bradshaw.seidr.data.ServerStatus
import eu.bradshaw.seidr.data.api.ResponseStore
import eu.bradshaw.seidr.data.api.SubsonicClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.nio.file.Files
import kotlin.concurrent.thread

/** A server on a real socket that says what [answer] does for a call ("getPlaylists") and its parameters. Null: it hangs up without a word. */
class TinyServer(private val answer: (call: String, params: Map<String, List<String>>) -> String?) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    /** The calls it was asked, in order. */
    val asked: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    init {
        thread(isDaemon = true) {
            while (true) {
                val s = try { socket.accept() } catch (_: IOException) { return@thread }
                thread(isDaemon = true) {
                    s.use {
                        val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val head = generateSequence { input.readLine() }.takeWhile { l -> l.isNotEmpty() }.toList()
                        if (head.isEmpty()) return@use
                        val length = head.firstOrNull { l -> l.startsWith("Content-Length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                        val body = String(CharArray(length) { input.read().toChar() })
                        val target = head[0].split(' ')[1]
                        val params = (target.substringAfter('?', "") + "&" + body).split('&').filter { p -> '=' in p }
                            .groupBy({ p -> p.substringBefore('=') }, { p -> URLDecoder.decode(p.substringAfter('='), "UTF-8") })
                        val call = target.substringBefore('?').substringAfterLast('/').removeSuffix(".view")
                        asked += call
                        val said = (answer(call, params) ?: return@use).toByteArray()
                        it.getOutputStream().write("HTTP/1.1 200 x\r\nContent-Length: ${said.size}\r\nConnection: close\r\n\r\n".toByteArray() + said)
                    }
                }
            }
        }
    }

    val url = "http://127.0.0.1:${socket.localPort}"
    fun client(user: String = "sam") = SubsonicClient({ ServerConfig(url, user, "pw") }, "salt", OkHttpClient(),
        ResponseStore(Files.createTempDirectory("tiny").toFile()), ServerStatus(CoroutineScope(Dispatchers.Unconfined)))

    override fun close() = socket.close()

    companion object {
        fun ok(body: String = "") = """{"subsonic-response":{"status":"ok"${if (body.isEmpty()) "" else ",$body"}}}"""
        fun no(code: Int) = """{"subsonic-response":{"status":"failed","error":{"code":$code,"message":"no"}}}"""
    }
}
