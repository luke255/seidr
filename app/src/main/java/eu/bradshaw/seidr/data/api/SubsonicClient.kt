package eu.bradshaw.seidr.data.api

import eu.bradshaw.seidr.data.upTo
import eu.bradshaw.seidr.data.ServerConfig
import eu.bradshaw.seidr.data.ServerStatus
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Converter
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.lang.reflect.Type
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

class SubsonicException(val code: Int, message: String) : IOException(message)

/** A proxy answered for a server that's down behind it: as out of reach as no answer at all. */
class ServerAwayException(code: Int) : IOException("HTTP $code")

/** Something answered, but not in Subsonic: a captive portal's page, or a server without that call (LMS sends its web page). */
class NotSubsonicException(cause: Throwable) : IOException("not a Subsonic answer", cause)

/** Thrown when there is no server configured yet. */
class NotLoggedInException : IOException("Not logged in")

/** Another account took over while a screen's request was under way: its answer is nobody's now. */
class AccountChangedException : IOException("signed in as someone else")

/**
 * Builds the two API instances:
 *  - [api] for screens: falls back to the last-seen response when offline.
 *  - [strict] for sync and edits: a network failure is always an exception, and an
 *    [IOException] even when a proxy or a captive portal answers in the server's place.
 *    Any other HTTP error is still Retrofit's `HttpException`, which isn't one.
 *
 * Both are bound to the login in use when they're read ([Bound]), not when a
 * request goes out: something made of several requests should read it once and
 * hold on to it, so switching accounts part-way can't finish it as someone else.
 */
class SubsonicClient(
    /** The login in use, read on every call so logging in, out or over takes effect at once. */
    private val server: () -> ServerConfig?,
    /** Fixed salt for cover-art URLs (see [coverArtUrl]). */
    private val coverSalt: String,
    private val baseClient: OkHttpClient,
    /** Where each login's last-seen responses are kept. */
    private val storeFor: (ServerConfig?) -> ResponseStore,
    private val status: ServerStatus,
) {
    constructor(server: () -> ServerConfig?, coverSalt: String, baseClient: OkHttpClient, store: ResponseStore, status: ServerStatus) :
        this(server, coverSalt, baseClient, { store }, status)

    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
    private val random = SecureRandom()

    /** Everything that talks to the server as one login, whoever is in use since. */
    private inner class Bound(val config: ServerConfig?) {
        val store = storeFor(config)

        private val authInterceptor = Interceptor { chain ->
            val req = chain.request()
            val server = config ?: throw NotLoggedInException()
            val url = rewrite(req.url, server)
            chain.proceed(req.newBuilder().url(url).build())
        }

        // Tracks reachability from real traffic so offline mode reacts quickly. A proxy's
        // 502-504 (the server restarting or updating behind it) counts as out of reach.
        // A cancelled call (a screen reloading over itself) throws too, but says nothing
        // about the server: counting it flashed offline mode on every burst of changes.
        // Nor does another account's (its sync, in the background): that may be another server.
        private val statusInterceptor = Interceptor { chain ->
            val resp = try {
                chain.proceed(chain.request())
            } catch (e: IOException) {
                if (e !is NotLoggedInException && !chain.call().isCanceled() && server() == config) status.reportFailure()
                throw e
            }
            if (server() == config) { if (resp.code in UNAVAILABLE) status.reportFailure() else status.reportSuccess() }
            resp
        }

        private val fallbackInterceptor = Interceptor { chain ->
            val req = chain.request()
            val endpoint = req.url.pathSegments.lastOrNull().orEmpty()
            if (req.method != "GET" || endpoint !in ResponseStore.CACHEABLE) return@Interceptor chain.proceed(req)
            val key = cacheKey(req.url)
            fun cached(body: String) = Response.Builder()
                .request(req).protocol(Protocol.HTTP_1_1).code(200).message("cached")
                .header("X-Seidr-Cached", "1")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
            // Known offline: answer from the last-seen copy at once rather than wait out a
            // connect timeout. SeidrApp's probe notices when the server is back.
            if (!status.online.value) store.get(key)?.let { return@Interceptor cached(it) }
            val ask = store.ask()
            try {
                val resp = chain.proceed(req)
                if (resp.code in UNAVAILABLE) store.get(key)?.let { resp.close(); return@Interceptor cached(it) }
                if (!resp.isSuccessful) return@Interceptor resp
                var body = resp.body.string()
                // Something asked later has its answer already: this one would put a screen back to how it was.
                if (body.contains("\"status\":\"ok\"")) runCatching { if (!store.put(key, body, ask)) store.get(key)?.let { body = it } }
                resp.newBuilder().body(body.toResponseBody("application/json".toMediaType())).build()
            } catch (e: IOException) {
                // Cancelled: nobody's waiting for it, and after a switch the copy isn't theirs.
                if (chain.call().isCanceled()) throw e
                cached(store.get(key) ?: throw e)
            }
        }

        /** Outermost for screens: an answer that arrives after a switch isn't for the account on screen now. */
        private val ownerInterceptor = Interceptor { chain ->
            if (server() != config) throw AccountChangedException()
            val resp = chain.proceed(chain.request())
            if (server() != config) { resp.close(); throw AccountChangedException() }
            resp
        }

        /** Outermost for [strict], once [statusInterceptor] has seen the answer. */
        private val awayInterceptor = Interceptor { chain ->
            val resp = chain.proceed(chain.request())
            if (resp.code in UNAVAILABLE) { resp.close(); throw ServerAwayException(resp.code) }
            resp
        }

        private val strictHttp = baseClient.newBuilder()
            .addInterceptor(awayInterceptor)
            .addInterceptor(statusInterceptor)
            .addInterceptor(authInterceptor)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        private val lenientHttp = baseClient.newBuilder()
            .addInterceptor(ownerInterceptor)
            .addInterceptor(fallbackInterceptor)
            .addInterceptor(statusInterceptor)
            .addInterceptor(authInterceptor)
            .build()

        val api: SubsonicApi = retrofit(lenientHttp)
        val strict: SubsonicApi = retrofit(strictHttp, StrictConverter(converter))

        val mediaHttp: OkHttpClient = baseClient.newBuilder()
            .addInterceptor(statusInterceptor)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /** One per login used lately: few people share a device, and each is cheap (they share connections). */
    private val bounds = object : LinkedHashMap<ServerConfig?, Bound>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ServerConfig?, Bound>?) = size > 12
    }

    private fun bound(config: ServerConfig?): Bound = synchronized(bounds) { bounds.getOrPut(config) { Bound(config) } }
    private val now: Bound get() = bound(server())

    val api: SubsonicApi get() = now.api
    val strict: SubsonicApi get() = now.strict

    /** The strict API as [config], whoever is in use: for work that must finish as the login it began with. */
    fun strictFor(config: ServerConfig): SubsonicApi = bound(config).strict

    /** Plain authenticated client for streams and downloads. */
    val mediaHttp: OkHttpClient get() = now.mediaHttp
    fun mediaHttpFor(config: ServerConfig): OkHttpClient = bound(config).mediaHttp

    /** The last-seen response for a cacheable GET, without touching the network. */
    fun cached(endpoint: String, vararg params: Pair<String, String>): Envelope? =
        now.store.get(storeKey(endpoint, *params))?.let { runCatching { json.decodeFromString<Envelope>(it) }.getOrNull() }

    /** Keeps [response] as the last [config] saw of something worked out here, for [cached] to find. */
    fun keep(config: ServerConfig, response: SubsonicResponse, endpoint: String, vararg params: Pair<String, String>) =
        bound(config).store.put(storeKey(endpoint, *params), json.encodeToString(Envelope(response)))

    /** The server can be reached, as far as anyone knows. */
    val online: Boolean get() = status.online.value

    /** Whether there's a last-seen response for a cacheable GET (no reading or parsing). */
    fun hasCached(endpoint: String, vararg params: Pair<String, String>): Boolean =
        now.store.has(storeKey(endpoint, *params))

    private fun storeKey(endpoint: String, vararg params: Pair<String, String>) =
        endpoint + "?" + params.sortedWith(compareBy({ it.first }, { it.second }))
            .joinToString("&") { "${it.first}=${it.second}" }

    /** The playlists [config] last saw, without the network. */
    fun seenPlaylists(config: ServerConfig): List<Playlist> =
        bound(config).store.get(storeKey("getPlaylists.view"))?.let { runCatching { json.decodeFromString<Envelope>(it) }.getOrNull() }
            ?.response?.playlists?.playlist.orEmpty()

    /** Forgets the login in use's last-seen responses. */
    fun clearCache() = now.store.clear()

    /** [config] has just become one of this device's accounts: what it sees is kept as that from now on. */
    fun adopt(config: ServerConfig) { synchronized(bounds) { bounds.remove(config) } }

    /** [config] signed out: it would start from nothing. */
    fun forget(config: ServerConfig) { synchronized(bounds) { bounds.remove(config) } }

    private val converter get() = json.asConverterFactory("application/json".toMediaType())

    /** [json]'s converter, with an answer it can't read as a [NotSubsonicException]. */
    private class StrictConverter(private val json: Converter.Factory) : Converter.Factory() {
        override fun responseBodyConverter(type: Type, annotations: Array<out Annotation>, retrofit: Retrofit): Converter<ResponseBody, *>? {
            val read = json.responseBodyConverter(type, annotations, retrofit) ?: return null
            return Converter<ResponseBody, Any?> { body ->
                try { read.convert(body) } catch (e: SerializationException) { throw NotSubsonicException(e) }
            }
        }
    }

    private fun retrofit(client: OkHttpClient, converter: Converter.Factory = this.converter) = Retrofit.Builder()
        // Placeholder; authInterceptor swaps in the configured server.
        .baseUrl("http://seidr.invalid/rest/")
        .client(client)
        .addConverterFactory(converter)
        .build()
        .create(SubsonicApi::class.java)

    /** An [IOException] if it isn't an address: OkHttp throws anything else again, on a thread of its own, and the app closes. */
    private fun base(server: ServerConfig): HttpUrl = server.url.toHttpUrlOrNull() ?: throw IOException("Not an address: ${server.url}")

    private fun rewrite(url: HttpUrl, server: ServerConfig, salt: String? = null): HttpUrl {
        val endpoint = url.pathSegments.last()
        val b = base(server).newBuilder().addPathSegment("rest").addPathSegment(endpoint)
        for (i in 0 until url.querySize) b.addQueryParameter(url.queryParameterName(i), url.queryParameterValue(i))
        return addAuth(b, server, salt).build()
    }

    private fun addAuth(b: HttpUrl.Builder, server: ServerConfig, fixedSalt: String? = null): HttpUrl.Builder {
        val salt = fixedSalt ?: ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        return b.setQueryParameter("u", server.username)
            .setQueryParameter("t", md5(server.password + salt))
            .setQueryParameter("s", salt)
            .setQueryParameter("v", "1.16.1")
            .setQueryParameter("c", "seidr")
            .setQueryParameter("f", "json")
    }

    private fun endpointUrl(endpoint: String, server: ServerConfig, salt: String?, vararg params: Pair<String, String>): String {
        val b = base(server).newBuilder().addPathSegment("rest").addPathSegment(endpoint)
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return addAuth(b, server, salt).build().toString()
    }

    /** Original file, never transcoded. */
    fun streamUrl(id: String): String? = server()?.let {
        endpointUrl("stream.view", it, null, "id" to id, "format" to "raw")
    }

    /**
     * A constant-bitrate MP3 at [kbps], from [offsetSec] on (OpenSubsonic
     * `transcodeOffset`), with an estimated length so ExoPlayer can seek it by bytes.
     */
    fun transcodedUrl(id: String, kbps: Int, offsetSec: Long = 0): String? = server()?.let {
        val params = mutableListOf("id" to id, "format" to "mp3", "maxBitRate" to kbps.toString(), "estimateContentLength" to "true")
        if (offsetSec > 0) params += "timeOffset" to offsetSec.toString()
        endpointUrl("stream.view", it, null, *params.toTypedArray())
    }

    /**
     * Whether the server converts to MP3 (Navidrome needs ffmpeg for that) and
     * can start a conversion part-way, which seeking needs. Null if it couldn't tell.
     */
    suspend fun canTranscode(): Boolean? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            if (strict.getOpenSubsonicExtensions().ok().openSubsonicExtensions.none { it.name == "transcodeOffset" }) return@runCatching false
            val songs = strict.getRandomSongs(10).ok().randomSongs?.song.orEmpty()
            // An MP3 might come back as it is; anything else proves a conversion.
            val song = songs.firstOrNull { !it.suffix.equals("mp3", ignoreCase = true) } ?: songs.firstOrNull() ?: return@runCatching null
            val url = transcodedUrl(song.id, 128) ?: return@runCatching null
            mediaHttp.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) return@use false
                val head = r.body.byteStream().upTo(3)
                head.size == 3 && (String(head, Charsets.ISO_8859_1) == "ID3" ||
                    (head[0].toInt() and 0xFF == 0xFF && head[1].toInt() and 0xE0 == 0xE0))
            }
        }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; null }
    }

    fun downloadUrl(id: String, config: ServerConfig): String = endpointUrl("download.view", config, null, "id" to id)

    fun coverArtUrl(id: String, size: Int, config: ServerConfig): String =
        endpointUrl("getCoverArt.view", config, coverSalt, "id" to id, "size" to size.toString())

    /** Stable for a given id and size, so image caches can key on it. */
    fun coverArtUrl(id: String, size: Int): String? = server()?.let { coverArtUrl(id, size, it) }

    private fun cacheKey(url: HttpUrl): String {
        val skip = setOf("u", "t", "s", "p", "v", "c", "f")
        val params = (0 until url.querySize)
            .map { url.queryParameterName(it) to url.queryParameterValue(it) }
            .filter { it.first !in skip }
            .sortedWith(compareBy({ it.first }, { it.second }))
        return url.pathSegments.last() + "?" + params.joinToString("&") { "${it.first}=${it.second}" }
    }

    companion object {
        /** Gateway answers meaning the server behind them is down, not that the request failed. */
        private val UNAVAILABLE = 502..504

        fun md5(s: String): String = MessageDigest.getInstance("MD5").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}

/** Unwraps an envelope, turning a Subsonic error into an exception. */
fun Envelope.ok(): SubsonicResponse {
    if (response.status != "ok") {
        throw SubsonicException(response.error?.code ?: 0, response.error?.message ?: "Server error")
    }
    return response
}

/** Subsonic error code 70: the requested data was not found. */
val Throwable.isNotFound: Boolean get() = this is SubsonicException && code == 70
