package eu.bradshaw.seidr.data

import android.content.Context
import android.util.Log
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.SubsonicClient
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * Kid mode: while the login (signed in, or a guest's) is a kid's, this holds
 * the [KidRules] everything else filters by. Null rules mean "not a kid".
 *
 * The lists come from the server's three "Seidr: Kids" playlists, trusted only
 * when owned by the grown-up who signed the kid in ([ServerConfig.kidOf]), so
 * a kid can't make their own. A list that isn't there counts as empty, and
 * before the first fetch everything is empty: it fails closed. Each fetch is
 * strict and complete, and is saved, so offline the last one stands.
 */
class Kids(
    /** The login in use right now: signed in, else the guest's. */
    private val loginNow: () -> ServerConfig?,
    logins: Flow<ServerConfig?>,
    private val apiFor: (ServerConfig) -> SubsonicApi,
    private val dir: File,
    private val scope: CoroutineScope,
    private val context: Context,
    private val http: okhttp3.OkHttpClient,
    /** True while the login in use is a guest's (this device is signed out). */
    private val guestNow: () -> Boolean = { false },
) {
    /** Navidrome's own API as the kid, for which playlists have pictures. */
    private val native = NavidromeApi(http, loginNow)

    /** [guest]: a kid playing here as a guest; the rules are [vouched]'s songs. */
    private class Loaded(val key: String, val rules: KidRules, val guest: Boolean = false)

    /**
     * A kid playing here as a guest: the songs their own device sent, by login
     * key. That device only sends approved songs, and is trusted as much as for
     * saying it's a kid at all, so this device doesn't fetch the lists itself
     * (megabytes, ~25 s on a TV) and plays just these. Anything else (a voice
     * search here, say) stays out.
     */
    @Volatile private var vouched: Pair<String, Set<String>>? = null

    @Volatile private var loaded: Loaded? = null
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private val _rules = MutableStateFlow<KidRules?>(null)
    /** For reacting to changes; read [current] when deciding anything. */
    val rules: StateFlow<KidRules?> = _rules.asStateFlow()

    private val device = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    /** Each person's own choice: switching to someone else and back leaves it as they had it. */
    private fun cleanKey() = loginNow()?.let { "clean_mode:" + it.username.trim().lowercase() } ?: "clean_mode"
    private val _clean = MutableStateFlow(run {
        // Before several accounts it was the device's.
        if (device.contains("clean_mode") && loginNow() != null) {
            device.edit().putBoolean(cleanKey(), device.getBoolean("clean_mode", false)).remove("clean_mode").apply()
        }
        device.getBoolean(cleanKey(), false)
    })
    /**
     * Clean mode, this device's (Now Playing's queue, or the car): for a
     * grown-up, only the songs on their own Kids Approved list play here. The
     * rest stay in the queue, hidden and skipped until it's off again.
     * Browsing, downloads and other devices carry on as they are.
     */
    val clean: StateFlow<Boolean> = _clean.asStateFlow()

    @Volatile private var loadedClean: Loaded? = null
    private val _cleanRules = MutableStateFlow<KidRules?>(null)
    /** The grown-up's own lists while clean mode is on, for reacting to changes; read [playing] when deciding. */
    val cleanRules: StateFlow<KidRules?> = _cleanRules.asStateFlow()

    init {
        scope.launch {
            logins.collect {
                loginChanged()
                if (it?.isKid == true && !guestNow()) runCatching { refresh() }.onFailure { e -> Log.w(TAG, "refresh failed: $e") }
                else if (it != null && _clean.value) runCatching { refreshClean() }.onFailure { e -> Log.w(TAG, "clean refresh failed: $e") }
            }
        }
    }

    /** Another login is in use: from now on, its rules and its own clean mode. */
    fun loginChanged() {
        _clean.value = device.getBoolean(cleanKey(), false)
        _rules.value = current
        _cleanRules.value = cleanCurrent()
    }

    /** True while the login in use is a kid's. */
    val isKid: Boolean get() = loginNow()?.isKid == true

    /**
     * The rules for the login in use, or null if it isn't a kid's. Read on
     * every decision, so a new login is filtered from its first moment, before
     * any flow has caught up.
     */
    val current: KidRules?
        get() {
            val c = loginNow()?.takeIf { it.isKid } ?: return null
            val key = keyOf(c)
            val guest = guestNow()
            loaded?.takeIf { it.key == key && it.guest == guest }?.let { return it.rules }
            val l = if (guest) vouchedRules(key) else Loaded(key, KidRules(read(key) ?: KidLists()))
            loaded = l
            return l.rules
        }

    private fun vouchedRules(key: String): Loaded {
        val ids = vouched?.takeIf { it.first == key }?.second.orEmpty()
        return Loaded(key, KidRules(KidLists(approved = ids.map { KidSong(it) })), guest = true)
    }

    /** A kid playing here as a guest sent [songIds] from their own device: they play. See [vouched]. */
    @Synchronized
    fun vouch(songIds: Collection<String>) {
        if (!guestNow()) return
        val c = loginNow()?.takeIf { it.isKid } ?: return
        val key = keyOf(c)
        val before = vouched?.takeIf { it.first == key }?.second.orEmpty()
        if (before.containsAll(songIds)) return
        vouched = key to (before + songIds)
        val l = vouchedRules(key)
        loaded = l
        _rules.value = l.rules
    }

    /**
     * Fetches the three lists again (strict: throws rather than use a cached
     * copy, and keeps what it had). Returns the new rules, or null if the
     * login isn't a kid's.
     */
    suspend fun refresh(): KidRules? {
        val c = loginNow()?.takeIf { it.isKid } ?: return null
        // A guest's rules are what their own device sends (see [vouched]).
        if (guestNow()) return current
        return refreshFor(c)?.takeIf { loginNow() == c }
    }

    /**
     * [c]'s rules, fetched as [c]: for its own downloads, whether or not it's the
     * login in use. Only then do they become the rules here. Null if [c] isn't a kid's.
     */
    suspend fun refreshFor(c: ServerConfig): KidRules? = lock.withLock {
        if (!c.isKid) return null
        val owner = c.kidOf!!
        val key = keyOf(c)
        val saved = read(key)
        val lists = fetchLists(apiFor(c), owner, saved)
        val native = if (loginNow() == c) native else NavidromeApi(http) { c }
        // Pictures are one small call, so they're checked every time. Anyone's count: people are
        // trusted with what they choose for a playlist. Unreachable keeps what we had; a server without them has none.
        val pictures = try {
            native.playlistPictures().orEmpty().sorted()
        } catch (e: NotNavidromeException) {
            emptyList()
        } catch (e: IOException) {
            Log.w(TAG, "pictures: $e")
            (saved ?: lists).pictures
        }
        val withPictures = if (pictures == lists.pictures) lists else lists.copy(pictures = pictures)
        if (withPictures !== saved) write(key, withPictures)
        // Signed out or in as someone else meanwhile: these aren't the rules here.
        if (loginNow() != c || guestNow()) return KidRules(withPictures)
        // Unchanged lists keep the rules already loaded, so nothing downstream redoes its filtering.
        val rules = loaded?.takeIf { it.key == key && withPictures === saved }?.rules ?: KidRules(withPictures)
        loaded = Loaded(key, rules)
        _rules.value = rules
        Log.i(TAG, "lists${if (withPictures === saved) " (unchanged)" else ""}: ${lists.approved.size} approved, ${lists.titles.size} titles, ${lists.art.size} art, ${pictures.size} pictures")
        rules
    }

    /**
     * [owner]'s three lists, fetched strictly and completely, or [saved] (the
     * same object) when the listing says none has changed since.
     */
    private suspend fun fetchLists(api: SubsonicApi, owner: String, saved: KidLists?): KidLists {
        val listing = api.getPlaylists().ok().playlists?.playlist.orEmpty()
        val trusted = KidRules.NAMES.associateWith { name -> listing.filter { KidRules.trusted(it, name, owner) } }
        val versions = trusted.values.flatten().associate { it.id to "${it.changed}|${it.songCount}" }
        // The lists run to thousands of songs (megabytes each), so they're
        // fetched again only when the server says one changed.
        return if (saved != null && saved.versions == versions && saved.playlistIds.toSet() == versions.keys) saved
        else coroutineScope {
            suspend fun fetch(name: String): List<KidSong> {
                val out = LinkedHashMap<String, KidSong>()
                val fulls = trusted.getValue(name).map { p -> async { api.getPlaylist(p.id).ok().playlist ?: throw IOException("no playlist in response") } }
                for (full in fulls.awaitAll()) {
                    if (full.entry.size != full.songCount) throw IOException("$name incomplete (${full.entry.size} of ${full.songCount})")
                    full.entry.forEach { s: Song -> out.putIfAbsent(s.id, KidRules.kidSong(s)) }
                }
                return out.values.toList()
            }
            val (approved, titles, art) = listOf(KidRules.APPROVED, KidRules.SAFE_TITLES, KidRules.SAFE_ART)
                .map { async { fetch(it) } }.awaitAll()
            KidLists(approved, titles, art, versions.keys.toList(), versions)
        }
    }

    // --- Clean mode ---------------------------------------------------------------

    /**
     * Turns clean mode on or off. Never seen the lists before, it fetches them
     * first (with none, nothing would play, and the whole queue would be hidden
     * at once); if that fails it stays off and returns false.
     */
    suspend fun setClean(on: Boolean, forKids: Boolean = false): Boolean {
        if (!on) { cleanOff(); return true }
        if (_clean.value) return true
        val c = loginNow()?.takeIf { !it.isKid } ?: return false
        val known = read(keyOf(c)) != null
        if (!known) runCatching { lock.withLock { loadClean(c) } }.onFailure { Log.w(TAG, "clean lists: $it"); return false }
        device.edit().putBoolean(cleanKey(), true).putBoolean(cleanKey() + FOR_KIDS, forKids).apply()
        _clean.value = true
        _cleanRules.value = cleanCurrent()
        if (known) scope.launch { runCatching { refreshClean() }.onFailure { Log.w(TAG, "clean refresh failed: $it") } }
        return true
    }

    /** Clean mode is on because a kid joined this device's queue, so it goes off again when they've gone. */
    val cleanForKids: Boolean get() = _clean.value && device.getBoolean(cleanKey() + FOR_KIDS, false)

    /**
     * The grown-up's own lists as last fetched, clean mode or not: what their kids may add to
     * a queue here. Null: never fetched, or this is a kid's login.
     */
    fun own(): KidRules? {
        val c = loginNow()?.takeIf { !it.isKid } ?: return null
        val key = keyOf(c)
        loadedClean?.takeIf { it.key == key }?.let { return it.rules }
        return KidRules(read(key) ?: return null).also { loadedClean = Loaded(key, it) }
    }

    /** Keeps [own] up to date: a kid may join, and clean mode with them, where there's no signal to fetch them. */
    suspend fun keepOwn() {
        lock.withLock { loadClean(loginNow()?.takeIf { !it.isKid } ?: return) }
    }

    fun cleanOff() {
        device.edit().putBoolean(cleanKey(), false).remove(cleanKey() + FOR_KIDS).apply()
        _clean.value = false
        _cleanRules.value = null
    }

    /** The last lists seen for the grown-up signed in, while clean mode is on: empty (nothing plays) until fetched. */
    private fun cleanCurrent(): KidRules? {
        if (!_clean.value) return null
        val c = loginNow()?.takeIf { !it.isKid } ?: return null
        val key = keyOf(c)
        loadedClean?.takeIf { it.key == key }?.let { return it.rules }
        return KidRules(read(key) ?: KidLists()).also { loadedClean = Loaded(key, it) }
    }

    /**
     * What this device's playback goes by: a kid's rules, else clean mode's
     * (only [KidRules.playable] matters there), else none.
     */
    val playing: KidRules? get() = current ?: cleanCurrent()

    /** Fetches the grown-up's own lists again for clean mode (strict, like [refresh]). Null if it's off or not theirs. */
    suspend fun refreshClean(): KidRules? = lock.withLock {
        if (!_clean.value) return null
        val c = loginNow()?.takeIf { !it.isKid } ?: return null
        loadClean(c)
    }

    /** Fetches and saves [c]'s own lists for clean mode (under [lock]); null if the login changed meanwhile. */
    private suspend fun loadClean(c: ServerConfig): KidRules? {
        val key = keyOf(c)
        val saved = read(key)
        val lists = fetchLists(apiFor(c), c.username, saved)
        if (loginNow() != c) return null
        if (lists !== saved) write(key, lists)
        val rules = loadedClean?.takeIf { it.key == key && lists === saved }?.rules ?: KidRules(lists)
        loadedClean = Loaded(key, rules)
        if (_clean.value) _cleanRules.value = rules
        Log.i(TAG, "clean lists${if (lists === saved) " (unchanged)" else ""}: ${lists.approved.size} approved")
        return rules
    }

    /**
     * A grown-up adding a kid: makes sure the three lists exist under their
     * own login, and are public so the kid can read them. Creates only what
     * two fresh fetches agree is missing, like `BadReports`. Returns an error
     * message, or null.
     */
    suspend fun ensureLists(): String? = lock.withLock {
        val me = loginNow()?.takeIf { !it.isKid } ?: return context.getString(R.string.kids_signed_in_as_kid)
        val api = apiFor(me)
        suspend fun mine() = api.getPlaylists().ok().playlists?.playlist.orEmpty()
            .filter { p -> KidRules.NAMES.any { KidRules.trusted(p, it, me.username) } }
        return try {
            val first = mine()
            val missing = KidRules.NAMES.filter { n -> first.none { it.name.trim() == n } }
                .intersect(mine().let { again -> KidRules.NAMES.filter { n -> again.none { it.name.trim() == n } }.toSet() })
            for (name in missing) {
                val id = api.createPlaylist(name, emptyList()).ok().playlist?.id ?: throw IOException("no id for $name")
                api.updatePlaylist(id, public = true).ok()
                Log.i(TAG, "created $name")
            }
            for (p in first.filter { !it.public }) api.updatePlaylist(p.id, public = true).ok()
            null
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            context.getString(R.string.kids_setup_failed, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun keyOf(c: ServerConfig) =
        SubsonicClient.md5("${c.url}|${c.username.trim().lowercase()}|${c.kidOf?.trim()?.lowercase()}")

    private fun file(key: String) = File(dir, "$key.json")

    private fun read(key: String): KidLists? =
        runCatching { json.decodeFromString<KidLists>(file(key).readText()) }.getOrNull()

    private fun write(key: String, lists: KidLists) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "$key.tmp")
            tmp.writeText(json.encodeToString(KidLists.serializer(), lists))
            tmp.renameTo(file(key))
        }.onFailure { Log.w(TAG, "couldn't save lists: $it") }
    }

    companion object {
        private const val TAG = "Kids"
        private const val FOR_KIDS = ":for_kids"
    }
}
