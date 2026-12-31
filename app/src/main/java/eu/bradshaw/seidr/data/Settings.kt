package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.BuildConfig
import eu.bradshaw.seidr.update.Versions
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID

/**
 * A login. [kidOf] marks a kid's account, signed in through Connect by the
 * grown-up named there: the app then shows and plays only what that person's
 * "Seidr: Kids" playlists allow (see `Kids`).
 */
data class ServerConfig(
    val url: String, val username: String, val password: String, val kidOf: String? = null,
    /** The shared guest account: a kid's rules, and read-only as well. */
    val guest: Boolean = false,
) {
    val isKid: Boolean get() = kidOf != null
}

/** A kid's (or the guest's) login under the grown-up signed in: theirs to use here, and to sign other devices in with. */
@kotlinx.serialization.Serializable
/** [name] is what to call them on screen ([Profile.name]). */
data class KidLogin(val username: String, val password: String, val guest: Boolean = false, val name: String = username)

/**
 * App preferences in SharedPreferences (app-private storage). The password
 * has to be stored recoverably because Subsonic token auth hashes it with a
 * fresh salt on every request, so it and the kids' logins are encrypted under
 * a Keystore key ([Secrets]).
 *
 * Several accounts can be signed in ([profiles]), one of them in use
 * ([active]). How things look is each person's own ([own], by [Profile.userKey]);
 * what this device does (Wi-Fi only, updates) is shared.
 */
class Settings(context: Context, private val tv: Boolean = eu.bradshaw.seidr.ui.isTv(context)) {
    /** Backed up and moved to a new phone (`data_extraction_rules.xml`), so nothing secret or device-specific. */
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** This device's own flags: never backed up. */
    private val device = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    private val secrets = Secrets(context, legacy = prefs)

    /** The Keystore wouldn't encrypt a login, so it's stored plain (see [Secrets]). */
    val secretsUnprotected: StateFlow<Boolean> = Secrets.unprotected

    private val _profiles = MutableStateFlow(readProfiles())
    /** Every account signed in on this device. */
    val profiles: StateFlow<List<Profile>> = _profiles.asStateFlow()

    private val _active = MutableStateFlow(device.getString("active_profile", null)?.let { id -> _profiles.value.find { it.id == id } })
    /** The account in use; null when nobody is signed in, or nobody has been picked yet. */
    val active: StateFlow<Profile?> = _active.asStateFlow()

    private val _server = MutableStateFlow(_active.value?.config)
    /** [active]'s login. */
    val server: StateFlow<ServerConfig?> = _server.asStateFlow()

    private val user: String? get() = _active.value?.userKey

    /** The active person's own copy of preference [name]. Nobody in use: a name nothing is saved under. */
    private fun own(name: String, user: String? = this.user) = "$name:${user.orEmpty()}"

    init {
        _active.value?.let { adoptShared(it) }
        keyByServer(context)
    }

    /**
     * Once: the same username on two servers was one set of settings. Those on the second get a copy of what there is,
     * and go their own way from here.
     */
    private fun keyByServer(context: Context) {
        if (device.getBoolean("keyed_by_server", false)) return
        for (p in _profiles.value) {
            for (file in listOf("settings", "device", "stock_stars", "loved_star", "wrapped", "playlist_plays", "album_plays")) {
                val saved = context.getSharedPreferences(file, Context.MODE_PRIVATE)
                copy(saved.all.mapNotNull { (k, v) -> ProfileRules.ownName(p, k)?.let { it to v } }, saved)
            }
            if (p.userKey != p.username.trim().lowercase()) {
                fun file(user: String) = context.getSharedPreferences(eu.bradshaw.seidr.vis.VisPrefs.fileOf(user), Context.MODE_PRIVATE)
                copy(file(p.username.trim().lowercase()).all.toList(), file(p.userKey))
            }
        }
        // Not while some can't be read: theirs would be left behind.
        if (!secrets.unread("profiles")) device.edit().putBoolean("keyed_by_server", true).apply()
    }

    private fun copy(all: List<Pair<String, Any?>>, to: android.content.SharedPreferences) {
        val new = all.filter { !to.contains(it.first) }
        if (new.isEmpty()) return
        val edit = to.edit()
        for ((k, v) in new) when (v) {
            is Boolean -> edit.putBoolean(k, v)
            is String -> edit.putString(k, v)
            is Int -> edit.putInt(k, v)
            is Long -> edit.putLong(k, v)
            is Float -> edit.putFloat(k, v)
            is Set<*> -> edit.putStringSet(k, v.filterIsInstance<String>().toSet())
        }
        edit.apply()
    }

    /** Before several accounts, these were one set for the device: they're the first person's. */
    private fun adoptShared(p: Profile) {
        val u = p.userKey
        val edit = prefs.edit()
        val all = prefs.all
        for (name in OWN) {
            val v = all[name] ?: continue
            if (own(name, u) !in all) when (v) {
                is Boolean -> edit.putBoolean(own(name, u), v)
                is String -> edit.putString(own(name, u), v)
            }
            edit.remove(name)
        }
        (all["bad_reports"] as? Boolean)?.let { old ->
            if (badReportsKey(p.config) !in all) edit.putBoolean(badReportsKey(p.config), old)
            edit.remove("bad_reports")
        }
        edit.apply()
    }

    // Each device's own: a new phone that takes over the old one's backup starts from the defaults.
    init {
        val moving = prefs.all.filterKeys { it in HERE }
        if (moving.isNotEmpty()) {
            copy(moving.toList(), device)
            prefs.edit().apply { moving.keys.forEach(::remove) }.apply()
        }
    }

    private val _wifiOnly = MutableStateFlow(device.getBoolean("wifi_only", true))
    /** Downloads only run on unmetered networks while this is set (the default). */
    val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()

    private val _replayGainChoice = MutableStateFlow(if (prefs.contains("replay_gain")) prefs.getBoolean("replay_gain", false) else null)
    /** Even out volume as the user set it; null until they do, and `LoudnessCoverage` decides. */
    val replayGainChoice: StateFlow<Boolean?> = _replayGainChoice.asStateFlow()

    private val _saveMobileData = MutableStateFlow(device.getBoolean("save_mobile_data", false))
    /** Stream lower-bitrate MP3 on metered networks (`StreamQuality`); off by default. */
    val saveMobileData: StateFlow<Boolean> = _saveMobileData.asStateFlow()

    private val _theme = MutableStateFlow(readTheme())
    /**
     * Colour theme key (see `ThemeChoice`): "system", "neutral" or a colour
     * name. Each login keeps its own; signed out, it's always Red.
     */
    val theme: StateFlow<String> = _theme.asStateFlow()

    private fun readTheme(): String = if (_active.value == null) SIGNED_OUT_THEME else prefs.getString(own("theme"), null) ?: "system"

    /** The colour someone chose, for drawing them on the account picker. */
    fun themeOf(p: Profile): String = prefs.getString(own("theme", p.userKey), null) ?: "system"

    private val _playlistsSort = MutableStateFlow(readPlaylistsSort())
    /** How playlists are ordered, on Home's shelves and in Library alike. */
    val playlistsSort: StateFlow<PlaylistSort> = _playlistsSort.asStateFlow()

    private val _albumSort = MutableStateFlow(readAlbumSort())
    /** Library's Albums order. */
    val albumSort: StateFlow<AlbumSort> = _albumSort.asStateFlow()

    private val _artistSort = MutableStateFlow(readArtistSort())
    /** Library's Artists order. */
    val artistSort: StateFlow<ArtistSort> = _artistSort.asStateFlow()

    private val _libraryGrid = MutableStateFlow(prefs.getBoolean(own("library_grid"), false))
    /** Library shows a grid of covers rather than a list. */
    val libraryGrid: StateFlow<Boolean> = _libraryGrid.asStateFlow()

    private val _libraryShared = MutableStateFlow(prefs.getBoolean(own("library_shared"), false))
    /** Library's playlists show other people's (shared with everyone, or an admin's view of private ones) instead of yours. */
    val libraryShared: StateFlow<Boolean> = _libraryShared.asStateFlow()

    private val _playlistSorts = MutableStateFlow(readPlaylistSorts())
    /** Each playlist's chosen track order (id → [TrackOrder.key]); a playlist missing here shows [playlistSortDefault]. */
    val playlistSorts: StateFlow<Map<String, String>> = _playlistSorts.asStateFlow()

    private val _playlistSortDefault = MutableStateFlow(readSortDefault())
    /** How a playlist lists its songs until one is chosen for it (Settings → Appearance). */
    val playlistSortDefault: StateFlow<TrackOrder> = _playlistSortDefault.asStateFlow()

    /** [playlistId]'s order: its own choice, else the default. */
    fun playlistSort(playlistId: String, sorts: Map<String, String> = _playlistSorts.value, default: TrackOrder = _playlistSortDefault.value): TrackOrder =
        TrackOrder.of(sorts[playlistId], default)

    private val _autoUpdate = MutableStateFlow(device.getBoolean("auto_update", true))
    /** Check GitHub for a newer release when the app comes to the front (`Updater`). */
    val autoUpdate: StateFlow<Boolean> = _autoUpdate.asStateFlow()

    // Off unless this is a beta already: whoever installed one by hand wants the next.
    private val _betas = MutableStateFlow(device.getBoolean("betas", Versions.isBeta(BuildConfig.VERSION_NAME)))
    /** Offer beta versions too (`Updater`). Per device, so the TV can stay on releases. */
    val betas: StateFlow<Boolean> = _betas.asStateFlow()

    private val _badReports = MutableStateFlow(readBadReports(_server.value))
    /**
     * Opt-in: use the server's "Bad: " playlists (see `BadReports`). Each login
     * on each server has its own, since on means creating playlists there; off
     * while signed out.
     */
    val badReports: StateFlow<Boolean> = _badReports.asStateFlow()

    private fun readBadReports(server: ServerConfig?): Boolean = server != null && prefs.getBoolean(badReportsKey(server), false)

    private val _lyricsLookup = MutableStateFlow(prefs.getBoolean(own("lyrics_lookup"), false))
    /** Always look online for lyrics the server hasn't got (`OnlineLyrics`), rather than ask each time. */
    val lyricsLookup: StateFlow<Boolean> = _lyricsLookup.asStateFlow()

    private val _advanced = MutableStateFlow(prefs.getBoolean(own("advanced_settings"), false))
    /** Settings shows everything, rather than only what most people change. It only hides: what's set stays set. */
    val advanced: StateFlow<Boolean> = _advanced.asStateFlow()

    private val _shareListening = MutableStateFlow(prefs.getBoolean(own("share_listening"), true))
    /** On unless opted out: others on the server see what this login plays (see `Listening`). */
    val shareListening: StateFlow<Boolean> = _shareListening.asStateFlow()

    private val _othersPrivatePlaylists = MutableStateFlow(prefs.getBoolean(own("others_private_playlists"), false))
    /**
     * Opt-in: list other users' private playlists. The server gives them to
     * admins, but they're someone else's, so `Library` leaves them out by default.
     */
    val othersPrivatePlaylists: StateFlow<Boolean> = _othersPrivatePlaylists.asStateFlow()

    private val _hideKidsPlaylists = MutableStateFlow(prefs.getBoolean(own("hide_kids_playlists"), true))
    /** On by default: `Library` leaves out the three "Seidr: Kids …" playlists. A kid's login never sees them. */
    val hideKidsPlaylists: StateFlow<Boolean> = _hideKidsPlaylists.asStateFlow()

    private val _hideBadPlaylists = MutableStateFlow(prefs.getBoolean(own("hide_bad_playlists"), true))
    /** On by default: `Library` leaves out the "Bad: " playlists. A kid's login never sees them. */
    val hideBadPlaylists: StateFlow<Boolean> = _hideBadPlaylists.asStateFlow()

    private val _kidLogins = MutableStateFlow(kidsOfActive())
    /** The kids' (and guest's) accounts the grown-up in use looks after here, which can sign other devices in. */
    val kidLogins: StateFlow<List<KidLogin>> = _kidLogins.asStateFlow()

    private val _recentSearches = MutableStateFlow(readRecent())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    /** Fixed per install so cover-art URLs are stable and Coil's disk cache can key on them. */
    val coverSalt: String = prefs.getString("cover_salt", null) ?: UUID.randomUUID().toString().take(12).also {
        prefs.edit().putString("cover_salt", it).apply()
    }

    /** Per device: a restored or transferred install still has to ask its new phone. */
    var batteryPromptShown: Boolean
        get() = device.getBoolean("battery_prompt_shown", false) || prefs.getBoolean("battery_prompt_shown", false)
        set(v) {
            device.edit().putBoolean("battery_prompt_shown", v).apply()
            prefs.edit().remove("battery_prompt_shown").apply()
        }

    /** Whether Seiðr has explained [ask] here and got an answer, so it doesn't bring it up again by itself. Per device, like the permission. */
    fun answered(ask: PermissionAsk): Boolean = device.getBoolean("answered:${ask.key}", false)
    fun setAnswered(ask: PermissionAsk) { device.edit().putBoolean("answered:${ask.key}", true).apply() }

    /**
     * The server and username of the last login, kept while signed out without
     * a password: after a restore from backup (secrets aren't backed up) or a
     * lost Keystore key. Login starts from them.
     */
    val lastLogin: Pair<String, String>?
        get() {
            val url = prefs.getString("server_url", null) ?: return null
            val user = prefs.getString("username", null) ?: return null
            return url to user
        }

    /**
     * The Keystore wouldn't give up some saved logins, so [profiles] may not be everyone: someone
     * missing from it may not have signed out ([signedOut]), so nothing of theirs may be deleted.
     */
    private val loginsUnread: Boolean get() = secrets.unread("profiles") || secrets.has(UNREAD_PROFILES)

    /** Whether [id], who isn't in [profiles], really has gone, and isn't just one that couldn't be read. */
    fun signedOut(id: String): Boolean = !loginsUnread || id in device.getStringSet(REMOVED_UNREAD, null).orEmpty()

    private fun readProfiles(): List<Profile> {
        fun parse(saved: String) = runCatching { json.decodeFromString<List<Profile>>(saved) }.getOrNull().orEmpty()
        val saved = secrets.read("profiles")?.let(::parse)
        // Someone signed in again while the rest couldn't be read: they come back once they can be.
        if (!secrets.unread("profiles") && secrets.has(UNREAD_PROFILES)) {
            val before = secrets.read(UNREAD_PROFILES)
            if (!secrets.unread(UNREAD_PROFILES)) {
                val removed = device.getStringSet(REMOVED_UNREAD, null).orEmpty()
                val all = ProfileRules.recovered(saved.orEmpty(), before?.let(::parse).orEmpty(), removed)
                writeProfiles(all)
                secrets.write(UNREAD_PROFILES, null)
                device.edit().remove(REMOVED_UNREAD).apply()
                return all
            }
        }
        if (saved != null) return saved
        if (secrets.unread("profiles")) return emptyList()
        // From before there were several: the one login, and the kids' kept with it.
        val url = prefs.getString("server_url", null) ?: return emptyList()
        val user = prefs.getString("username", null) ?: return emptyList()
        val pass = secrets.read("password") ?: return emptyList()
        val first = Profile(url = url, username = user, password = pass, kidOf = prefs.getString("kid_of", null), lastUsed = System.currentTimeMillis())
        val kids = secrets.read("kid_logins")?.let { runCatching { json.decodeFromString<List<KidLogin>>(it) }.getOrNull() }.orEmpty()
            .map { Profile(url = url, username = it.username, password = it.password, kidOf = user) }
        val all = (listOf(first) + kids).distinctBy { it.id }
        writeProfiles(all)
        device.edit().putString("active_profile", first.id).putString("pool:" + ProfileRules.urlKey(url), first.pool).apply()
        secrets.write("password", null)
        secrets.write("kid_logins", null)
        prefs.edit().remove("kid_of").apply()
        return all
    }

    private fun writeProfiles(all: List<Profile>) {
        if (secrets.unread("profiles")) secrets.setAside("profiles", UNREAD_PROFILES)
        secrets.write("profiles", if (all.isEmpty()) null else json.encodeToString(all))
    }

    private fun setProfiles(all: List<Profile>) {
        writeProfiles(all)
        _profiles.value = all
        _kidLogins.value = kidsOfActive()
    }

    private fun kidsOfActive(): List<KidLogin> =
        _active.value?.let { ProfileRules.under(_profiles.value, it) }.orEmpty().map { KidLogin(it.username, it.password, it.guest, it.name) }

    fun profile(id: String): Profile? = _profiles.value.find { it.id == id }

    /** Keeps [p], new or changed, without switching to it. */
    fun saveProfile(p: Profile) {
        device.edit().putString("pool:" + ProfileRules.urlKey(p.url), p.pool).apply()
        setProfiles(ProfileRules.put(_profiles.value, p))
        if (_active.value?.id == p.id) { _active.value = p; _server.value = p.config; _kidLogins.value = kidsOfActive() }
    }

    fun removeProfile(id: String) {
        // Not to come back with the ones set aside.
        if (loginsUnread) device.edit().putStringSet(REMOVED_UNREAD, device.getStringSet(REMOVED_UNREAD, null).orEmpty() + id).apply()
        setProfiles(_profiles.value.filterNot { it.id == id })
    }

    /** Which pool each server address seen here uses. */
    val knownPools: Map<String, String>
        get() = device.all.mapNotNull { (k, v) -> if (k.startsWith("pool:")) k.removePrefix("pool:") to v.toString() else null }.toMap()

    /**
     * Puts [p] in use (null: nobody, with every account still signed in). Only
     * `Accounts` calls this, once the last one's playback and screens are put away.
     */
    @Synchronized
    fun activate(p: Profile?) {
        val next = p?.copy(lastUsed = System.currentTimeMillis())
        if (next != null) {
            adoptShared(next)
            setProfiles(ProfileRules.put(_profiles.value, next))
            prefs.edit().putString("server_url", next.url).putString("username", next.username).apply()
        }
        device.edit().apply { if (next == null) remove("active_profile") else putString("active_profile", next.id) }.apply()
        _badReports.value = false // never the last login's on this one's server, even for a moment
        _active.value = next
        // Before the login itself, which is what everything reacts to.
        readOwn()
        _recentSearches.value = readRecent()
        _kidLogins.value = kidsOfActive()
        _server.value = next?.config
        _badReports.value = readBadReports(_server.value)
    }

    /** Everything of the active person's own, from [prefs]. */
    private fun readOwn() {
        _theme.value = readTheme()
        _playlistsSort.value = readPlaylistsSort()
        _albumSort.value = readAlbumSort()
        _artistSort.value = readArtistSort()
        _libraryGrid.value = prefs.getBoolean(own("library_grid"), false)
        _libraryShared.value = prefs.getBoolean(own("library_shared"), false)
        _playlistSorts.value = readPlaylistSorts()
        _playlistSortDefault.value = readSortDefault()
        _shareListening.value = prefs.getBoolean(own("share_listening"), true)
        _othersPrivatePlaylists.value = prefs.getBoolean(own("others_private_playlists"), false)
        _hideKidsPlaylists.value = prefs.getBoolean(own("hide_kids_playlists"), true)
        _hideBadPlaylists.value = prefs.getBoolean(own("hide_bad_playlists"), true)
        _themeHere.value = readThemeHere()
        _lyricsLookup.value = prefs.getBoolean(own("lyrics_lookup"), false)
        _advanced.value = prefs.getBoolean(own("advanced_settings"), false)
    }

    // --- Settings that follow a person between devices (see `SettingsSync`) ---------

    /** What [user] (a [Profile.userKey]) has chosen here, by its synced name. Only choices: what's still the default isn't there. */
    fun chosen(user: String): Map<String, JsonElement> {
        val all = prefs.all
        val out = mutableMapOf<String, JsonElement>()
        for (name in SYNCED) when (val v = all[own(name, user)]) {
            is Boolean -> out[name] = JsonPrimitive(v)
            is String -> out[name] = JsonPrimitive(v)
        }
        (all[own("playlist_sorts", user)] as? String)?.let { readSorts(it) }?.forEach { (id, sort) -> out[SORT_PREFIX + id] = JsonPrimitive(sort) }
        return out
    }

    /** The names [chosen] can have, besides each playlist's order. */
    val syncedNames: Set<String> get() = SYNCED

    /** Whether [name] is one [chosen] knows about. */
    fun syncs(name: String): Boolean = name in SYNCED || name.startsWith(SORT_PREFIX)

    /** Makes [changes] (from another device) [user]'s choices here; null goes back to the default. A value of the wrong kind is ignored. */
    @Synchronized
    fun choose(user: String, changes: Map<String, JsonElement?>) {
        val edit = prefs.edit()
        val sorts = readSorts(prefs.getString(own("playlist_sorts", user), null)).toMutableMap()
        val sortsWere = sorts.toMap()
        for ((name, v) in changes) {
            val p = v as? JsonPrimitive
            when {
                name.startsWith(SORT_PREFIX) -> {
                    val id = name.removePrefix(SORT_PREFIX)
                    if (v == null) sorts -= id else if (p?.isString == true) sorts[id] = p.content
                }
                name !in SYNCED -> {}
                v == null -> edit.remove(own(name, user))
                name in SYNCED_SWITCHES -> p?.takeUnless { it.isString }?.booleanOrNull?.let { edit.putBoolean(own(name, user), it) }
                p?.isString == true -> edit.putString(own(name, user), p.content)
            }
        }
        if (sorts != sortsWere) edit.putString(own("playlist_sorts", user), Json.encodeToString<Map<String, String>>(sorts))
        edit.apply()
        if (user == this.user) readOwn()
    }

    /** Calls [onChange] whenever anything here is set. */
    fun watch(onChange: () -> Unit) {
        // The prefs only hold it weakly.
        watcher = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange() }.also(prefs::registerOnSharedPreferenceChangeListener)
    }
    private var watcher: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun readThemeHere() = _active.value != null && themeHere(user.orEmpty())
    private val _themeHere = MutableStateFlow(readThemeHere())
    /** This device keeps a colour of its own, for the person using it, rather than the one they have everywhere. */
    val themeHere: StateFlow<Boolean> = _themeHere.asStateFlow()

    fun themeHere(user: String): Boolean = device.getBoolean(own("theme_here", user), false)

    fun setThemeHere(user: String, on: Boolean) {
        device.edit().putBoolean(own("theme_here", user), on).apply()
        if (user == this.user) _themeHere.value = on
    }

    /** Signed out for good: Login shouldn't offer their name next time. */
    fun forgetLastLogin() { prefs.edit().remove("server_url").remove("username").apply() }

    private val _askWho = MutableStateFlow(if (device.contains("ask_who")) device.getBoolean("ask_who", false) else null)
    /** Ask who's listening when the app opens, rather than carry on as the last one; null until chosen here (TVs ask, phones don't). */
    val askWho: StateFlow<Boolean?> = _askWho.asStateFlow()

    fun setAskWho(value: Boolean?) {
        device.edit().apply { if (value == null) remove("ask_who") else putBoolean("ask_who", value) }.apply()
        _askWho.value = value
    }

    // Both are a TV's nature: it's everyone's, and it's for looking at.
    private val _anyonePlays = MutableStateFlow(device.getBoolean("anyone_plays", tv))
    /** Anyone on the Wi-Fi can play here with their own login, even while someone's signed in (Connect's guests). */
    val anyonePlays: StateFlow<Boolean> = _anyonePlays.asStateFlow()

    fun setAnyonePlays(value: Boolean) {
        device.edit().putBoolean("anyone_plays", value).apply()
        _anyonePlays.value = value
    }

    private val _keepAwake = MutableStateFlow(device.getBoolean("keep_awake", tv))
    /** Now Playing keeps the screen on while music plays (`ScreenRest` looks after the screen). */
    val keepAwake: StateFlow<Boolean> = _keepAwake.asStateFlow()

    fun setKeepAwake(value: Boolean) {
        device.edit().putBoolean("keep_awake", value).apply()
        _keepAwake.value = value
    }

    private val _oneQueue = MutableStateFlow(device.getBoolean("one_queue", true))
    /** This device shares one queue with this person's others (`share/OwnRules`). Off: it keeps its own. */
    val oneQueue: StateFlow<Boolean> = _oneQueue.asStateFlow()

    fun setOneQueue(value: Boolean) {
        device.edit().putBoolean("one_queue", value).apply()
        _oneQueue.value = value
    }

    private val _playsInBackground = MutableStateFlow(device.getBoolean("plays_in_background", true))
    /** Music on this device carries on once Seiðr isn't on screen. Off: it stops there (`Accounts.left`). */
    val playsInBackground: StateFlow<Boolean> = _playsInBackground.asStateFlow()

    fun setPlaysInBackground(value: Boolean) {
        device.edit().putBoolean("plays_in_background", value).apply()
        _playsInBackground.value = value
    }

    private fun readPlaylistsSort() = PlaylistSort.of(prefs.getString(own("playlists_sort"), null), PlaylistSort.RECENT)
    private fun readAlbumSort() = AlbumSort.of(prefs.getString(own("album_sort"), null))
    private fun readArtistSort() = ArtistSort.of(prefs.getString(own("artist_sort"), null))
    private fun readPlaylistSorts(): Map<String, String> = readSorts(prefs.getString(own("playlist_sorts"), null))
    private fun readSorts(saved: String?): Map<String, String> = saved
        ?.let { runCatching { Json.decodeFromString<Map<String, String>>(it) }.getOrNull() }.orEmpty()
    private fun readSortDefault() = TrackOrder.of(prefs.getString(own("playlist_sort_default"), null), TrackOrder(TrackSort.ARTIST))

    fun setWifiOnly(value: Boolean) {
        device.edit().putBoolean("wifi_only", value).apply()
        _wifiOnly.value = value
    }

    /** Null: `LoudnessCoverage` decides again. */
    fun setReplayGain(value: Boolean?) {
        prefs.edit().apply { if (value == null) remove("replay_gain") else putBoolean("replay_gain", value) }.apply()
        _replayGainChoice.value = value
    }

    fun setSaveMobileData(value: Boolean) {
        device.edit().putBoolean("save_mobile_data", value).apply()
        _saveMobileData.value = value
    }

    /** Whether [url]'s server can convert for streaming (see `StreamQuality`); null if not known yet. */
    fun transcodeSupport(url: String): Boolean? =
        if (device.contains("transcode:$url")) device.getBoolean("transcode:$url", false) else null

    fun setTranscodeSupport(url: String, ok: Boolean) { device.edit().putBoolean("transcode:$url", ok).apply() }

    fun setTheme(key: String) {
        if (_active.value == null) return
        prefs.edit().putString(own("theme"), key).apply()
        _theme.value = key
    }

    fun setPlaylistsSort(sort: PlaylistSort) {
        prefs.edit().putString(own("playlists_sort"), sort.key).apply()
        _playlistsSort.value = sort
    }

    fun setAlbumSort(sort: AlbumSort) {
        prefs.edit().putString(own("album_sort"), sort.key).apply()
        _albumSort.value = sort
    }

    fun setArtistSort(sort: ArtistSort) {
        prefs.edit().putString(own("artist_sort"), sort.key).apply()
        _artistSort.value = sort
    }

    fun setLibraryGrid(value: Boolean) {
        prefs.edit().putBoolean(own("library_grid"), value).apply()
        _libraryGrid.value = value
    }

    fun setLibraryShared(value: Boolean) {
        prefs.edit().putBoolean(own("library_shared"), value).apply()
        _libraryShared.value = value
    }

    /** A choice equal to the default isn't kept, so the playlist follows the default if that changes. */
    fun setPlaylistSort(id: String, sort: TrackOrder) {
        val next = if (sort == _playlistSortDefault.value) _playlistSorts.value - id else _playlistSorts.value + (id to sort.key)
        prefs.edit().putString(own("playlist_sorts"), Json.encodeToString(next)).apply()
        _playlistSorts.value = next
    }

    fun setPlaylistSortDefault(sort: TrackOrder) {
        prefs.edit().putString(own("playlist_sort_default"), sort.key).apply()
        _playlistSortDefault.value = sort
    }

    fun setAutoUpdate(value: Boolean) {
        device.edit().putBoolean("auto_update", value).apply()
        _autoUpdate.value = value
    }

    fun setBetas(value: Boolean) {
        device.edit().putBoolean("betas", value).apply()
        _betas.value = value
    }

    fun setBadReports(value: Boolean) {
        val server = _server.value ?: return
        prefs.edit().putBoolean(badReportsKey(server), value).apply()
        _badReports.value = value
    }

    fun setLyricsLookup(value: Boolean) {
        prefs.edit().putBoolean(own("lyrics_lookup"), value).apply()
        _lyricsLookup.value = value
    }

    fun setAdvanced(value: Boolean) {
        prefs.edit().putBoolean(own("advanced_settings"), value).apply()
        _advanced.value = value
    }

    fun setShareListening(value: Boolean) {
        prefs.edit().putBoolean(own("share_listening"), value).apply()
        _shareListening.value = value
    }

    fun setOthersPrivatePlaylists(value: Boolean) {
        prefs.edit().putBoolean(own("others_private_playlists"), value).apply()
        _othersPrivatePlaylists.value = value
    }

    fun setHideKidsPlaylists(value: Boolean) {
        prefs.edit().putBoolean(own("hide_kids_playlists"), value).apply()
        _hideKidsPlaylists.value = value
    }

    fun setHideBadPlaylists(value: Boolean) {
        prefs.edit().putBoolean(own("hide_bad_playlists"), value).apply()
        _hideBadPlaylists.value = value
    }

    /** Adds (or updates) an account under the grown-up in use: a kid's, or the guest's. */
    fun saveKid(kid: KidLogin) {
        val me = _active.value?.takeIf { it.kidOf == null } ?: return
        val was = profile(Profile.idOf(me.pool, kid.username))
        saveProfile(Profile(me.pool, me.url, kid.username, kid.password, kidOf = me.username, guest = kid.guest, lastUsed = was?.lastUsed ?: 0, spelling = was?.spelling))
    }

    private fun readRecent(): List<String> =
        prefs.getString(own("recent_searches"), null)?.let {
            runCatching { Json.decodeFromString<List<String>>(it) }.getOrNull()
        } ?: emptyList()

    fun addRecentSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val list = (listOf(q) + _recentSearches.value.filterNot { it.equals(q, ignoreCase = true) }).take(15)
        prefs.edit().putString(own("recent_searches"), Json.encodeToString(list)).apply()
        _recentSearches.value = list
    }

    fun clearRecentSearches() {
        prefs.edit().remove(own("recent_searches")).apply()
        _recentSearches.value = emptyList()
    }

    companion object {
        /** Logins that couldn't be read when others were saved over them ([loginsUnread]), and who was removed meanwhile. */
        private const val UNREAD_PROFILES = "profiles_unread"
        private const val REMOVED_UNREAD = "removed_unread"

        private val json = Json { ignoreUnknownKeys = true }

        /** Preferences each person has their own of. */
        private val OWN = listOf(
            "theme", "playlists_sort", "album_sort", "artist_sort", "library_grid", "library_shared", "playlist_sorts",
            "playlist_sort_default", "recent_searches", "share_listening", "others_private_playlists", "hide_kids_playlists", "hide_bad_playlists", "lyrics_lookup", "advanced_settings",
        )

        private val SYNCED_SWITCHES = setOf("library_grid", "share_listening", "others_private_playlists", "hide_kids_playlists", "hide_bad_playlists", "lyrics_lookup", "advanced_settings")
        /** Which of [OWN] follow a person to their other devices, with each playlist's order as [SORT_PREFIX] and its id. */
        private val SYNCED = SYNCED_SWITCHES + setOf(SyncedRules.THEME, "playlists_sort", "album_sort", "artist_sort", "playlist_sort_default")
        private const val SORT_PREFIX = "sort."

        /** `ThemeChoice.RED`: signed out (sign-in, a TV waiting for a guest) is always the brand colour. */
        const val SIGNED_OUT_THEME = "red"

        internal fun badReportsKey(server: ServerConfig) =
            "bad_reports:" + server.url.trim().trimEnd('/').lowercase() + "|" + server.username.trim().lowercase()
        /** Accepts "192.168.1.20:4533" or a full URL; strips trailing slashes and a trailing /rest. */
        private val HERE = setOf("wifi_only", "save_mobile_data", "auto_update")

        /** Whether [url], as [normaliseUrl] leaves it, is an address at all. */
        fun isAddress(url: String): Boolean = url.toHttpUrlOrNull() != null

        fun normaliseUrl(input: String): String {
            var u = input.trim().trimEnd('/')
            val scheme = Regex("(?i)^https?://").find(u)?.value
            u = if (scheme == null) "http://$u" else scheme.lowercase() + u.substring(scheme.length)
            if (u.endsWith("/rest")) u = u.removeSuffix("/rest")
            return u
        }
    }
}
