package eu.bradshaw.seidr.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

/** The server has no `/auth/login`, or answers it with a page of its own (LMS): it isn't Navidrome, so its native API isn't there. */
class NotNavidromeException : IOException("not a Navidrome server")

/** Navidrome answered, but turned the request down (HTTP [code]): retrying won't help. */
class NavidromeRefusedException(val code: Int) : IOException("HTTP $code")

/** Part of a list from Navidrome's own API, and how long the whole list is. */
data class NdPage<T>(val rows: List<T>, val total: Int)

/** How often this login has played a song, and when last (epoch ms). [missing]: its file has gone. */
data class NdSongPlays(val id: String, val plays: Long, val last: Long?, val missing: Boolean)

/** One of this login's plays ([at]: epoch ms). */
data class NdPlay(val id: String, val songId: String, val at: Long)

/** A playlist as Navidrome's own API has it, with what Subsonic leaves out: a smart playlist's [rules]. */
data class NdPlaylist(
    val id: String,
    val name: String,
    val owner: String?,
    val public: Boolean,
    val rules: JsonObject?,
    /** It has a picture of its own (uploaded, or from a URL). */
    val hasPicture: Boolean,
    val comment: String? = null,
)

/** A user on the server, as an admin sees them. */
data class NdUser(val id: String, val username: String, val isAdmin: Boolean)

/**
 * Navidrome's own API (`/api/…`, what its web UI uses), for the few things
 * Subsonic has no call for. Signed in with a JWT from `/auth/login`, kept
 * until the server turns it down. Always the signed-in login, never a guest's.
 */
class NavidromeApi(private val http: OkHttpClient, private val server: () -> ServerConfig?) {
    private companion object {
        val JSON = "application/json".toMediaType()
        const val LOG_PAGE = 1000

        /**
         * A JSON body typed exactly `application/json`: as bytes, so OkHttp adds no
         * `; charset=utf-8`, which Navidrome takes for an M3U import instead.
         */
        fun JsonObject.body() = toString().toByteArray().toRequestBody(JSON)
    }
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var token: Pair<ServerConfig, String>? = null

    private val signingIn = Mutex()

    private fun kept(server: ServerConfig) = token?.takeIf { it.first == server }?.second

    /** A session token for [server], signing in if there isn't one: once, however many ask (Navidrome limits how often). */
    suspend fun token(server: ServerConfig): String = kept(server) ?: signingIn.withLock {
        kept(server) ?: login(server).also { token = server to it }
    }

    /** Drops the token (the login changed). */
    fun forget() { token = null }

    /** Drops [refused], unless there's a newer one already. */
    @Synchronized
    fun forget(refused: String) { if (token?.second == refused) token = null }

    private suspend fun login(server: ServerConfig): String = runInterruptible(Dispatchers.IO) {
        val body = """{"username":${json.encodeToString(server.username)},"password":${json.encodeToString(server.password)}}"""
        val req = Request.Builder()
            .url(server.url.trimEnd('/') + "/auth/login")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 404) throw NotNavidromeException()
            if (!resp.isSuccessful) throw IOException("login HTTP ${resp.code}")
            // LMS answers any address with its web page. (So may a hotel's Wi-Fi, for a moment: whoever
            // asks finds out again next time.)
            if (resp.body.contentType()?.subtype == "html") throw NotNavidromeException()
            json.parseToJsonElement(resp.body.string()).jsonObject["token"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("no token")
        }
    }

    /** Sends a request to `/api/[path]`, signing in again once if the token has expired. */
    private suspend fun <T> call(path: String, build: Request.Builder.() -> Unit, read: (Response) -> T): T {
        val server = server() ?: throw IOException("not signed in")
        repeat(2) { attempt ->
            val tok = token(server)
            val req = Request.Builder().url(server.url.trimEnd('/') + "/api/" + path)
                .header("x-nd-authorization", "Bearer $tok").apply(build).build()
            val result = runInterruptible(Dispatchers.IO) {
                http.newCall(req).execute().use { resp ->
                    if (resp.code == 401 && attempt == 0) null
                    else if (resp.code in 400..499) throw NavidromeRefusedException(resp.code)
                    else if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    // A reply that doesn't read (not JSON, say) is the server's fault, not a crash.
                    else Result.success(try { read(resp) } catch (e: kotlinx.serialization.SerializationException) { throw IOException("unreadable reply", e) })
                }
            }
            if (result != null) return result.getOrThrow()
            forget(tok)
        }
        throw IOException("signed out by the server")
    }

    private fun ndPlaylist(o: JsonObject): NdPlaylist? {
        fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        return NdPlaylist(
            id = str("id") ?: return null,
            name = str("name").orEmpty(),
            owner = str("ownerName"),
            public = (o["public"] as? JsonPrimitive)?.booleanOrNull ?: false,
            rules = o["rules"] as? JsonObject,
            hasPicture = listOf("uploadedImage", "externalImageUrl").any { !str(it).isNullOrEmpty() },
            comment = str("comment"),
        )
    }

    /**
     * Every playlist this login can see, and whether the server takes playlist
     * pictures (Navidrome 0.61 added them, and with them `uploadedImage` on every
     * playlist).
     */
    suspend fun playlists(): Pair<List<NdPlaylist>, Boolean> = call("playlist", {}) { resp ->
        val list = json.parseToJsonElement(resp.body.string()) as? JsonArray ?: throw IOException("not a list")
        val objs = list.mapNotNull { it as? JsonObject }
        objs.mapNotNull(::ndPlaylist) to (objs.isEmpty() || objs.any { "uploadedImage" in it })
    }

    /**
     * Every playlist this login can see that has a picture of its own, by id;
     * or null when the server can't take pictures.
     */
    suspend fun playlistPictures(): List<String>? {
        val (list, supported) = playlists()
        return if (supported) list.filter { it.hasPicture }.map { it.id } else null
    }

    /**
     * The playlists this login has starred, by id, with when (ISO 8601). Only
     * entries marked `starred` count, so a server that ignores the filter can't
     * pass off every playlist as starred.
     */
    suspend fun starredPlaylists(): List<Pair<String, String?>> = call("playlist?starred=true", {}) { resp ->
        val list = json.parseToJsonElement(resp.body.string()) as? JsonArray ?: throw IOException("not a list")
        list.mapNotNull { o ->
            (o as? JsonObject)?.takeIf { (it["starred"] as? JsonPrimitive)?.booleanOrNull == true }?.let {
                val id = (it["id"] as? JsonPrimitive)?.contentOrNull ?: return@let null
                id to (it["starredAt"] as? JsonPrimitive)?.contentOrNull
            }
        }
    }

    /**
     * Rows [start] until [start] + [size] of the list at [path]. Throws unless every row that should
     * be there is, and reads: callers take what this returns as the whole truth.
     */
    private suspend fun <T : Any> page(path: String, start: Int, size: Int, row: (JsonObject) -> T?): NdPage<T> =
        call("$path&_start=$start&_end=${start + size}", {}) { resp ->
            val total = resp.header("X-Total-Count")?.toIntOrNull() ?: throw IOException("no total")
            val list = json.parseToJsonElement(resp.body.string()) as? JsonArray ?: throw IOException("not a list")
            val rows = list.mapNotNull { (it as? JsonObject)?.let(row) }
            val due = (total - start).coerceIn(0, size)
            if (rows.size != due) throw IOException("incomplete list (${rows.size} of $due)")
            NdPage(rows, total)
        }

    private fun songPlays(o: JsonObject): NdSongPlays? = NdSongPlays(
        id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return null,
        plays = (o["playCount"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L,
        last = (o["playDate"] as? JsonPrimitive)?.contentOrNull
            ?.let { at -> runCatching { java.time.OffsetDateTime.parse(at).toInstant().toEpochMilli() }.getOrNull() },
        missing = (o["missing"] as? JsonPrimitive)?.booleanOrNull ?: false,
    )

    /** Every song by how often this login has played it, most first. */
    suspend fun songsByPlays(start: Int, size: Int): NdPage<NdSongPlays> = page("song?_sort=play_count&_order=DESC", start, size, ::songPlays)

    /** Which of [ids] the server knows to have lost their files. */
    suspend fun missingSongs(ids: List<String>): Set<String> =
        if (ids.isEmpty()) emptySet()
        else call("song?" + ids.joinToString("&") { "id=" + java.net.URLEncoder.encode(it, "UTF-8") }, {}) { resp ->
            val list = json.parseToJsonElement(resp.body.string()) as? JsonArray ?: throw IOException("not a list")
            list.mapNotNull { (it as? JsonObject)?.let(::songPlays) }.filter { it.missing }.mapTo(HashSet()) { it.id }
        }

    /**
     * This login's own plays, newest first (Navidrome 0.59's log: each login sees only its own, an
     * admin included). [NavidromeRefusedException] 404 from a server without one.
     */
    suspend fun plays(start: Int, size: Int): NdPage<NdPlay> = page("scrobble?_sort=submissionTime&_order=DESC", start, size) { o ->
        NdPlay(
            id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@page null,
            songId = (o["mediaFileId"] as? JsonPrimitive)?.contentOrNull ?: return@page null,
            at = ((o["submissionTime"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return@page null) * 1000,
        )
    }

    /** Every one of this login's plays since [since] (epoch ms) and maybe some before, newest first. Throws unless it has them all. */
    suspend fun playsSince(since: Long): List<NdPlay> {
        val out = LinkedHashMap<String, NdPlay>()
        var start = 0
        while (true) {
            val page = plays(start, LOG_PAGE)
            if (page.rows.zipWithNext().any { (a, b) -> b.at > a.at }) throw IOException("plays out of order")
            // By id: a song played meanwhile pushes the last page's end onto this one.
            page.rows.associateByTo(out) { it.id }
            start += page.rows.size
            if (start >= page.total || page.rows.last().at <= since) return out.values.toList()
        }
    }

    /** This login's first play in the log, or null when it's empty. */
    suspend fun firstPlay(): NdPlay? = plays(0, 1).total.let { n -> if (n == 0) null else plays(n - 1, 1).rows.first() }

    /** [ids]' songs, as the year's stats need them. One the server has forgotten is left out. */
    suspend fun tracks(ids: List<String>): List<WrappedMaking.Track> =
        if (ids.isEmpty()) emptyList()
        else call("song?_start=0&_end=${ids.size}&" + ids.joinToString("&") { "id=" + java.net.URLEncoder.encode(it, "UTF-8") }, {}) { resp ->
            val list = json.parseToJsonElement(resp.body.string()) as? JsonArray ?: throw IOException("not a list")
            list.mapNotNull { (it as? JsonObject)?.let(::track) }
        }

    private fun track(o: JsonObject): WrappedMaking.Track? {
        fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val artist = o.str("artist").orEmpty()
        return WrappedMaking.Track(
            id = o.str("id") ?: return null,
            title = o.str("title") ?: return null,
            artist = artist,
            artists = ((o["participants"] as? JsonObject)?.get("artist") as? JsonArray).orEmpty()
                .mapNotNull { a -> (a as? JsonObject)?.let { it.str("id") to (it.str("name") ?: return@mapNotNull null) } }
                .ifEmpty { if (artist.isEmpty()) emptyList() else listOf(o.str("artistId") to artist) },
            albumId = o.str("albumId"),
            album = o.str("album").orEmpty(),
            albumArtist = o.str("albumArtist") ?: artist,
            genres = (o["genres"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("name") }.ifEmpty { listOfNotNull(o.str("genre")) },
            seconds = (o["duration"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0,
            missing = (o["missing"] as? JsonPrimitive)?.booleanOrNull ?: false,
        )
    }

    /** One playlist, fresh. */
    suspend fun playlist(id: String): NdPlaylist = call("playlist/$id", {}) { resp ->
        (json.parseToJsonElement(resp.body.string()) as? JsonObject)?.let(::ndPlaylist) ?: throw IOException("not a playlist")
    }

    /** Changes just the given [fields] of playlist [id] (Navidrome keeps the rest). */
    suspend fun updatePlaylist(id: String, fields: JsonObject) {
        call("playlist/$id", { put(fields.body()) }) {}
    }

    /** Deletes playlist [id]. */
    suspend fun deletePlaylist(id: String) {
        call("playlist/$id", { delete() }) {}
    }

    /** Creates a playlist from [fields] (`name`, `rules`, `public`…). Its id. */
    suspend fun createPlaylist(fields: JsonObject): String = call("playlist", { post(fields.body()) }) { resp ->
        (json.parseToJsonElement(resp.body.string()) as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
            ?: throw IOException("no id")
    }

    /** The user called [username], or null when there's none. Admins only. */
    suspend fun user(username: String): NdUser? = call("user", {}) { resp ->
        val list = json.parseToJsonElement(resp.body.string()) as? JsonArray ?: throw IOException("not a list")
        list.mapNotNull { o ->
            val u = o as? JsonObject ?: return@mapNotNull null
            NdUser(
                id = (u["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
                username = (u["userName"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                isAdmin = (u["isAdmin"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
        }.find { it.username.equals(username.trim(), ignoreCase = true) }
    }

    private fun userBody(username: String, password: String) = buildJsonObject {
        put("userName", JsonPrimitive(username))
        put("name", JsonPrimitive(username))
        put("email", JsonPrimitive(""))
        put("password", JsonPrimitive(password))
        put("isAdmin", JsonPrimitive(false))
    }

    /** Makes an ordinary user. Admins only. */
    suspend fun createUser(username: String, password: String) {
        call("user", { post(userBody(username, password).body()) }) {}
    }

    /** Gives [user], who isn't an admin, a new password. Admins only. */
    suspend fun setPassword(user: NdUser, password: String) {
        require(!user.isAdmin)
        // Fetched and sent back whole: Navidrome clears the fields a save leaves out.
        val now = call("user/${user.id}", {}) { resp -> json.parseToJsonElement(resp.body.string()).jsonObject }
        call("user/${user.id}", { put(JsonObject(now + ("password" to JsonPrimitive(password))).body()) }) {}
    }

    /** Uploads [jpeg] as [playlistId]'s picture. */
    suspend fun setPlaylistPicture(playlistId: String, jpeg: ByteArray) {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("image", "cover.jpg", jpeg.toRequestBody("image/jpeg".toMediaType()))
            .build()
        call("playlist/$playlistId/image", { post(body) }) {}
    }

    /** Removes [playlistId]'s own picture, so the server's mosaic shows again. */
    suspend fun removePlaylistPicture(playlistId: String) {
        call("playlist/$playlistId/image", { delete() }) {}
    }
}
