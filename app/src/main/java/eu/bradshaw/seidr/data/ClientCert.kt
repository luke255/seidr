package eu.bradshaw.seidr.data

import android.app.Activity
import android.content.Context
import android.security.KeyChain
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * A client certificate (mutual TLS), for servers behind a proxy that asks for
 * one. The certificate lives in Android's KeyChain: the user installs it in
 * Settings, and Seiðr asks for access once through the system picker. Only the
 * alias is kept (in `device`), so a restore or a new phone needs the picker again.
 *
 * Every OkHttp client derives from `Graph.baseHttp`, which uses [socketFactory].
 * [install] also makes it the default for HttpURLConnection, which Media3 streams
 * through. When a server asks and nothing is chosen, [requested] turns true and
 * `MainActivity` shows the picker, once per launch.
 */
class ClientCert(context: Context) {
    private val app = context.applicationContext
    // Per device (never backed up): a KeyChain grant doesn't travel.
    private val prefs = app.getSharedPreferences("device", Context.MODE_PRIVATE)

    private val _alias = MutableStateFlow(prefs.getString(KEY_ALIAS, null))
    val alias: StateFlow<String?> = _alias.asStateFlow()

    private val _requested = MutableStateFlow(false)
    /** A server asked for a certificate and none is chosen. */
    val requested: StateFlow<Boolean> = _requested.asStateFlow()

    /** The picker was shown this launch: don't ask again unprompted. */
    @Volatile private var asked = false
    @Volatile private var cached: Pair<PrivateKey, Array<X509Certificate>>? = null

    /** Called after the certificate changes, so pooled connections made without it are dropped. */
    var onChanged: () -> Unit = {}

    val trustManager: X509TrustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first()

    private fun newContext(): SSLContext =
        SSLContext.getInstance("TLS").apply { init(arrayOf(KeyManager()), arrayOf(trustManager), null) }

    // A fresh context whenever the certificate changes: the old one's cached TLS
    // sessions were made without it, and resuming one would skip the certificate.
    @Volatile private var tls = newContext()

    /** Always the current context's factory, so OkHttp and HttpURLConnection follow a change. */
    val socketFactory: SSLSocketFactory = object : SSLSocketFactory() {
        private fun f() = tls.socketFactory
        override fun getDefaultCipherSuites(): Array<String> = f().defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = f().supportedCipherSuites
        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket = f().createSocket(s, host, port, autoClose)
        override fun createSocket(host: String?, port: Int): Socket = f().createSocket(host, port)
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            f().createSocket(host, port, localHost, localPort)
        override fun createSocket(host: InetAddress?, port: Int): Socket = f().createSocket(host, port)
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            f().createSocket(address, port, localAddress, localPort)
        override fun createSocket(): Socket = f().createSocket()
    }

    fun install() {
        HttpsURLConnection.setDefaultSSLSocketFactory(socketFactory)
    }

    /** The system picker. [unprompted] is the automatic ask, which happens once per launch. */
    fun choose(activity: Activity, unprompted: Boolean = false) {
        if (unprompted && asked) return
        asked = true
        _requested.value = false
        KeyChain.choosePrivateKeyAlias(activity, { chosen -> if (chosen != null) set(chosen) },
            arrayOf("EC", "RSA"), null, null, -1, _alias.value)
    }

    fun clear() = set(null)

    private fun set(alias: String?) {
        prefs.edit().apply { if (alias == null) remove(KEY_ALIAS) else putString(KEY_ALIAS, alias) }.apply()
        cached = null
        _alias.value = alias
        tls = newContext()
        onChanged()
    }

    /** The chosen key and chain, or null. Blocking (KeyChain is IPC), so never on the main thread. */
    private fun load(): Pair<PrivateKey, Array<X509Certificate>>? {
        cached?.let { return it }
        val alias = _alias.value ?: return null
        val key: PrivateKey?
        val chain: Array<X509Certificate>?
        try {
            key = KeyChain.getPrivateKey(app, alias)
            chain = KeyChain.getCertificateChain(app, alias)
        } catch (e: Exception) {
            Log.w(TAG, "couldn't read $alias", e)
            return null
        }
        if (key == null || chain.isNullOrEmpty()) {
            Log.i(TAG, "$alias was removed or access withdrawn")
            set(null)
            return null
        }
        return (key to chain).also { cached = it }
    }

    private inner class KeyManager : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? {
            val loaded = load()
            if (loaded == null) {
                _requested.value = true
                return null
            }
            return if (matches(loaded.second, issuers)) ALIAS else null
        }

        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) =
            chooseClientAlias(keyType, issuers, null)

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) =
            load()?.takeIf { matches(it.second, issuers) }?.let { arrayOf(ALIAS) }

        override fun getCertificateChain(alias: String?) = load()?.second
        override fun getPrivateKey(alias: String?) = load()?.first
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    }

    companion object {
        private const val TAG = "ClientCert"
        private const val KEY_ALIAS = "client_cert_alias"
        private const val ALIAS = "chosen"

        /** Answer a server that names no CAs, or names the one that signed ours; never anyone else's. */
        fun matches(chain: Array<X509Certificate>, issuers: Array<out Principal>?): Boolean {
            if (issuers.isNullOrEmpty()) return true
            val wanted = issuers.mapNotNull { runCatching { X500Principal(it.name) }.getOrNull() }.toSet()
            return chain.any { it.issuerX500Principal in wanted }
        }
    }
}
