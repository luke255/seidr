package eu.bradshaw.seidr.connect

import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom

/**
 * Getting past a firewall (tested). Most let a computer call out and nobody call in, so one behind a firewall is found and can't be
 * called. Then it's asked to call back: this device advertises [SERVICE_TYPE] for a moment, which says whom it's for, and the
 * handshake goes as if the first call had got through. A service of its own, so that versions from before it list nobody twice.
 *
 * **Both ends use the ports of the call that failed**: it went from P to L, and the call back goes from L to P, so to a
 * firewall here too it's the answer to that call. Only Seiðr for Linux answers (`connect/back.rs`; its advert says `b=1`): phones
 * and TVs have no firewall.
 */
internal object CallBack {
    const val SERVICE_TYPE = "_seidr-call._tcp"
    /** For the first call, where a call back can be asked for: long enough for it to be tried twice. */
    const val FIRST_MS = 1_500
    /** For the call back. It takes about a second. */
    const val BACK_MS = 5_000
    private const val PREFACE_MS = 500

    /** A new request's name. */
    fun request(): String = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

    /** What the call back starts with, so nobody else's is taken for it. It's no secret: who it is is for the handshake to show. */
    fun preface(request: String): ByteArray = "SLCB$request".toByteArray()

    /** Calls each of [hosts] at [port] in turn. If none answers and it [callsBack], [ask]s it to: null if it can't be asked.
     * Asked in vain, it's a [KeptOutException], unless Seiðr is only closed there. */
    fun connect(hosts: List<String>, port: Int, callsBack: Boolean, ask: (request: String, port: Int) -> Closeable?): Socket? {
        var from = 0
        var closed = false
        for (host in hosts) {
            val s = Socket()
            try {
                s.reuseAddress = true
                s.bind(InetSocketAddress(from))
                from = s.localPort
                s.connect(InetSocketAddress(host, port), if (callsBack) FIRST_MS else Connect.CONNECT_TIMEOUT_MS)
                return s
            } catch (e: IOException) {
                // Turned away by the computer itself, at any of them: Seiðr isn't open there.
                if (e is java.net.ConnectException && "refused" in e.message.orEmpty().lowercase(java.util.Locale.ROOT)) closed = true
                // Closed, or the call back couldn't come to its port.
                runCatching { s.close() }
            }
        }
        if (!callsBack || from == 0) return null
        var asked = false
        val back = await(from) { request, p -> ask(request, p).also { asked = it != null } }
        if (back == null && asked && !closed) throw KeptOutException()
        return back
    }

    private fun await(port: Int, ask: (String, Int) -> Closeable?): Socket? = try {
        ServerSocket().use { calls ->
            calls.reuseAddress = true
            calls.bind(InetSocketAddress(port))
            val request = request()
            ask(request, port)?.use { take(calls, preface(request)) }
        }
    } catch (_: IOException) {
        null
    }

    /** The first call that starts with [preface], which has [BACK_MS] to come. */
    private fun take(calls: ServerSocket, preface: ByteArray): Socket? {
        val end = System.nanoTime() + BACK_MS * 1_000_000L
        while (true) {
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) return null
            calls.soTimeout = left.toInt()
            val s = calls.accept()
            if (isIt(s, preface)) return s
            runCatching { s.close() }
        }
    }

    private fun isIt(s: Socket, preface: ByteArray): Boolean = try {
        val end = System.nanoTime() + PREFACE_MS * 1_000_000L
        val said = ByteArray(preface.size)
        var n = 0
        while (n < said.size) {
            // For all of it, however slowly it comes.
            s.soTimeout = ((end - System.nanoTime()) / 1_000_000).toInt().coerceAtLeast(1)
            val more = s.getInputStream().read(said, n, said.size - n)
            if (more < 0 || System.nanoTime() > end) return false
            n += more
        }
        s.soTimeout = 0
        said.contentEquals(preface)
    } catch (_: IOException) {
        false
    }
}
