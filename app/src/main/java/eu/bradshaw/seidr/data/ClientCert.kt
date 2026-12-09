package eu.bradshaw.seidr.data

import android.app.Activity
import android.content.Context
import android.os.UserManager
import android.security.KeyChain
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.UnrecoverableKeyException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.BadPaddingException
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
 * one. It comes from one of two places, and choosing one clears the other:
 *
 * - Android's KeyChain: the user installs it in Settings, and Seiðr asks for
 *   access once through the system picker. Only the alias is kept (in `device`).
 * - A .p12 file imported in the app, for phones that can't install certificates
 *   (Family Link sets `no_config_credentials`). The key and chain are kept in
 *   [Secrets], never the file's password.
 *
 * Neither is backed up, so a restore or a new phone needs choosing again.
 *
 * Every OkHttp client derives from `Graph.baseHttp`, which uses [socketFactory].
 * [install] also makes it the default for HttpURLConnection, which Media3 streams
 * through. When a server asks and nothing is chosen, [requested] turns true and
 * `MainActivity` asks, once per launch: the system picker, or where that can't
 * help (restricted, or it came back empty), [offer] for the in-app import.
 */
class ClientCert(context: Context) {
    private val app = context.applicationContext
    // Per device (never backed up): a KeyChain grant doesn't travel.
    private val prefs = app.getSharedPreferences("device", Context.MODE_PRIVATE)
    private val secrets = Secrets(app)

    @Volatile private var alias = prefs.getString(KEY_ALIAS, null)
    @Volatile private var fileLabel = secrets.read(KEY_FILE)?.let { decode(it)?.label }

    private val _label = MutableStateFlow(fileLabel ?: alias)
    /** What's in use, for Settings: the KeyChain alias or the imported certificate's name. */
    val label: StateFlow<String?> = _label.asStateFlow()

    private val _requested = MutableStateFlow(false)
    /** A server asked for a certificate and none is chosen. */
    val requested: StateFlow<Boolean> = _requested.asStateFlow()

    private val _offer = MutableStateFlow(false)
    /** The system picker can't help here: `MainActivity` offers the in-app import. */
    val offer: StateFlow<Boolean> = _offer.asStateFlow()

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

    /** Android won't let this user install certificates (Family Link does this), so KeyChain has nothing to offer. */
    val restricted: Boolean
        get() = app.getSystemService(UserManager::class.java)?.hasUserRestriction(UserManager.DISALLOW_CONFIG_CREDENTIALS) == true

    /**
     * The system picker. [unprompted] is the automatic ask, which happens once per
     * launch, and turns to [offer] when the picker can't help: restricted, or it
     * came back with nothing.
     */
    fun choose(activity: Activity, unprompted: Boolean = false) {
        if (unprompted && asked) return
        asked = true
        _requested.value = false
        if (unprompted && restricted) { _offer.value = true; return }
        KeyChain.choosePrivateKeyAlias(activity, { chosen ->
            if (chosen != null) setAlias(chosen) else if (unprompted) _offer.value = true
        }, arrayOf("EC", "RSA"), null, null, -1, alias)
    }

    fun dismissOffer() { _offer.value = false }

    /** Forgets both sources. */
    fun clear() {
        prefs.edit().remove(KEY_ALIAS).apply()
        secrets.write(KEY_FILE, null)
        changed(alias = null, file = null)
    }

    private fun setAlias(alias: String) {
        prefs.edit().putString(KEY_ALIAS, alias).apply()
        secrets.write(KEY_FILE, null)
        changed(alias = alias, file = null)
    }

    private fun changed(alias: String?, file: String?) {
        cached = null
        this.alias = alias
        fileLabel = file
        _label.value = file ?: alias
        tls = newContext()
        _offer.value = false
        onChanged()
    }

    sealed interface Import {
        data class Done(val label: String) : Import
        data object WrongPassword : Import
        data object NoKey : Import
        data object Unreadable : Import
    }

    /** A certificate from a `seidr-cert:` link, read but not used until the user confirms it. */
    class Linked(val bytes: ByteArray, val password: String, val label: String)

    private val _linked = MutableStateFlow<Linked?>(null)
    /** A link offered a certificate: `CertLinkDialog` asks before [import] replaces anything. */
    val linked: StateFlow<Linked?> = _linked.asStateFlow()

    /**
     * Reads a `seidr-cert://client-cert?p12=<base64url>&password=<password>` link.
     * Any web page can fire one, so it only ever offers ([linked]); nothing changes
     * until the user confirms. Blocking (key derivation), so off the main thread.
     */
    fun offerLink(uri: android.net.Uri): Import {
        val bytes = uri.getQueryParameter("p12")
            ?.let { runCatching { Base64.decode(it, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }.getOrNull() }
            ?.takeIf { it.isNotEmpty() && it.size <= MAX_FILE }
            ?: return Import.Unreadable
        val password = uri.getQueryParameter("password").orEmpty()
        val result = check(bytes, password, null)
        if (result is Import.Done) _linked.value = Linked(bytes, password, result.label)
        return result
    }

    fun dismissLink() { _linked.value = null }

    /** What [import] would make of a file, without keeping it. */
    private fun check(bytes: ByteArray, password: String, fileName: String?): Import = when (val r = parse(bytes, password)) {
        is Parsed.Ok -> Import.Done(label(r, fileName))
        Parsed.WrongPassword -> Import.WrongPassword
        Parsed.NoKey -> Import.NoKey
        Parsed.Unreadable -> Import.Unreadable
    }

    private fun label(parsed: Parsed.Ok, fileName: String?) = commonName(parsed.chain.first()) ?: fileName ?: "certificate"

    /**
     * Reads a PKCS#12 file and, if it holds a key and its certificate, uses it in
     * place of any KeyChain choice. Blocking (key derivation is deliberately slow).
     */
    fun import(bytes: ByteArray, password: String, fileName: String?): Import {
        _linked.value = null
        val parsed = when (val r = parse(bytes, password)) {
            is Parsed.Ok -> r
            Parsed.WrongPassword -> return Import.WrongPassword
            Parsed.NoKey -> return Import.NoKey
            Parsed.Unreadable -> return Import.Unreadable
        }
        val label = label(parsed, fileName)
        val stored = Stored(
            label = label,
            algorithm = parsed.key.algorithm,
            key = b64(parsed.key.encoded ?: return Import.Unreadable),
            chain = parsed.chain.map { b64(it.encoded) },
        )
        // Check it reads back before replacing anything.
        val back = toKeyAndChain(stored) ?: return Import.Unreadable
        secrets.write(KEY_FILE, json.encodeToString(Stored.serializer(), stored))
        prefs.edit().remove(KEY_ALIAS).apply()
        changed(alias = null, file = label)
        cached = back
        return Import.Done(label)
    }

    /** The chosen key and chain, or null. Blocking (KeyChain is IPC), so never on the main thread. */
    private fun load(): Pair<PrivateKey, Array<X509Certificate>>? {
        cached?.let { return it }
        if (fileLabel != null) {
            val stored = secrets.read(KEY_FILE)?.let(::decode)
            val loaded = stored?.let(::toKeyAndChain)
            if (loaded == null) {
                // Lost with the Keystore key (some OEM restores) or unreadable: ask again.
                Log.w(TAG, "the imported certificate won't load; forgetting it")
                clear()
                return null
            }
            return loaded.also { cached = it }
        }
        val alias = this.alias ?: return null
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
            clear()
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

    /** An imported certificate as kept in [Secrets]: PKCS#8 key and DER chain, base64. */
    @Serializable
    private data class Stored(val label: String, val algorithm: String, val key: String, val chain: List<String>)

    private sealed interface Parsed {
        class Ok(val key: PrivateKey, val chain: List<X509Certificate>) : Parsed
        data object WrongPassword : Parsed
        data object NoKey : Parsed
        data object Unreadable : Parsed
    }

    companion object {
        private const val TAG = "ClientCert"
        private const val KEY_ALIAS = "client_cert_alias"
        private const val KEY_FILE = "client_cert_file"
        private const val ALIAS = "chosen"
        /** A certificate file is a few kilobytes; anything this big isn't one. */
        const val MAX_FILE = 1 shl 20
        private val json = Json { ignoreUnknownKeys = true }

        /** Answer a server that names no CAs, or names the one that signed ours; never anyone else's. */
        fun matches(chain: Array<X509Certificate>, issuers: Array<out Principal>?): Boolean {
            if (issuers.isNullOrEmpty()) return true
            val wanted = issuers.mapNotNull { runCatching { X500Principal(it.name) }.getOrNull() }.toSet()
            return chain.any { it.issuerX500Principal in wanted }
        }

        private fun parse(bytes: ByteArray, password: String): Parsed {
            val pass = password.toCharArray()
            val store = try {
                KeyStore.getInstance("PKCS12").apply { load(bytes.inputStream(), pass) }
            } catch (e: IOException) {
                // BouncyCastle: "mac invalid - wrong password or corrupted file", or a bad
                // padding / unrecoverable key underneath. Anything else isn't a PKCS#12 file.
                val wrong = generateSequence(e as Throwable) { it.cause }.any {
                    it is UnrecoverableKeyException || it is BadPaddingException ||
                        it.message?.contains("password", ignoreCase = true) == true ||
                        it.message?.contains("mac", ignoreCase = true) == true
                }
                Log.i(TAG, "import: $e")
                return if (wrong) Parsed.WrongPassword else Parsed.Unreadable
            } catch (e: Exception) {
                Log.i(TAG, "import: $e")
                return Parsed.Unreadable
            }
            for (alias in store.aliases()) {
                if (!store.isKeyEntry(alias)) continue
                val key = try {
                    store.getKey(alias, pass) as? PrivateKey
                } catch (_: UnrecoverableKeyException) {
                    return Parsed.WrongPassword
                } ?: continue
                val chain = store.getCertificateChain(alias)?.filterIsInstance<X509Certificate>().orEmpty()
                if (chain.isNotEmpty()) return Parsed.Ok(key, chain)
            }
            return Parsed.NoKey
        }

        private fun toKeyAndChain(stored: Stored): Pair<PrivateKey, Array<X509Certificate>>? = runCatching {
            val key = KeyFactory.getInstance(stored.algorithm).generatePrivate(PKCS8EncodedKeySpec(unb64(stored.key)))
            val factory = CertificateFactory.getInstance("X.509")
            val chain = stored.chain.map { factory.generateCertificate(unb64(it).inputStream()) as X509Certificate }
            if (chain.isEmpty()) null else key to chain.toTypedArray()
        }.onFailure { Log.w(TAG, "stored certificate won't load: $it") }.getOrNull()

        private fun decode(s: String): Stored? = runCatching { json.decodeFromString(Stored.serializer(), s) }.getOrNull()

        private val CN = Regex("""(?:^|,)\s*CN=((?:\\.|[^,\\])*)""", RegexOption.IGNORE_CASE)

        /** The subject's CN, from its RFC 2253 name (most specific first), unescaped. */
        private fun commonName(cert: X509Certificate): String? =
            CN.find(cert.subjectX500Principal.getName(X500Principal.RFC2253))?.groupValues?.get(1)
                ?.replace(Regex("""\\(.)"""), "$1")?.trim()?.takeIf { it.isNotBlank() }

        private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
        private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
    }
}
