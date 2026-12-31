package eu.bradshaw.seidr

import android.app.Application
import android.content.Context
import eu.bradshaw.seidr.data.BadReports
import eu.bradshaw.seidr.data.Library
import eu.bradshaw.seidr.data.LiveEvents
import eu.bradshaw.seidr.data.LyricsOffsets
import eu.bradshaw.seidr.data.AlbumPlays
import eu.bradshaw.seidr.data.PlaylistPlays
import eu.bradshaw.seidr.data.ServerStatus
import eu.bradshaw.seidr.data.Settings
import eu.bradshaw.seidr.data.api.ResponseStore
import eu.bradshaw.seidr.data.api.SubsonicClient
import eu.bradshaw.seidr.data.db.AppDatabase
import eu.bradshaw.seidr.playback.NowPlaying
import eu.bradshaw.seidr.playback.PlayerConnection
import eu.bradshaw.seidr.sync.DownloadIndex
import eu.bradshaw.seidr.sync.MusicFiles
import eu.bradshaw.seidr.sync.PlaylistEditor
import eu.bradshaw.seidr.sync.asEditQueue
import eu.bradshaw.seidr.sync.SyncCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.stateIn
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** Hand-wired singletons. One per process, created on first use. */
class Graph(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val settings = Settings(app)
    val status = ServerStatus(scope)

    /**
     * Signed out, the login of whoever is playing music here over Connect
     * (in memory only; see `ConnectSession`). The client uses it for
     * streams, art and scrobbles; sync never runs on it.
     */
    val guest = kotlinx.coroutines.flow.MutableStateFlow<eu.bradshaw.seidr.connect.GuestLogin?>(null)

    /** Whose music this device plays: the login in use, or the one that came with what another device sent. */
    val login: eu.bradshaw.seidr.data.ServerConfig? get() = settings.server.value ?: guest.value?.config

    /** Playing what another device sent (see `ConnectProtocol.kt`). */
    val receiving: Boolean get() = settings.server.value == null && guest.value != null

    private fun userKey(p: eu.bradshaw.seidr.data.Profile?, g: eu.bradshaw.seidr.connect.GuestLogin?) = p?.userKey ?: g?.config?.username?.trim()?.lowercase()
    /** [user], as of this moment. */
    private val userNow: String? get() = userKey(settings.active.value, guest.value)

    /** Whose preferences apply: the signed-in user (`Profile.userKey`), else the guest one (their username, lowercased). */
    val user: kotlinx.coroutines.flow.StateFlow<String?> =
        kotlinx.coroutines.flow.combine(settings.active, guest, ::userKey)
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, settings.active.value?.userKey)

    /** Whose playlists are their own, whichever server they're on. */
    private val username: kotlinx.coroutines.flow.StateFlow<String?> =
        kotlinx.coroutines.flow.combine(settings.server, guest) { s, g -> eu.bradshaw.seidr.data.ProfileRules.nameInUse(s, g?.config) }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, eu.bradshaw.seidr.data.ProfileRules.nameInUse(settings.server.value, null))

    /** A client certificate, for servers behind a proxy that asks for one. */
    val clientCert = eu.bradshaw.seidr.data.ClientCert(app)

    /** For anywhere that isn't the user's server (GitHub, lyrics): it never shows the certificate. */
    val publicHttp: OkHttpClient = OkHttpClient.Builder()
        .addNetworkInterceptor(eu.bradshaw.seidr.data.api.NoDowngrade)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** For the user's server. */
    val baseHttp: OkHttpClient = publicHttp.newBuilder()
        .sslSocketFactory(clientCert.socketFactory, clientCert.trustManager)
        .build()
        // Pooled connections made without the certificate would keep failing.
        .also { http -> clientCert.onChanged = { http.connectionPool.evictAll(); sync.request() } }

    /** The theme to show: this device's, or while playing for a guest, theirs. */
    val theme: kotlinx.coroutines.flow.StateFlow<String> =
        kotlinx.coroutines.flow.combine(settings.theme, settings.server, guest) { own, s, g -> if (s == null) g?.theme ?: own else own }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, settings.theme.value)

    /** Each login's last-seen responses, kept apart: what one may see isn't another's. */
    private fun responses(config: eu.bradshaw.seidr.data.ServerConfig?): ResponseStore {
        val p = config?.let { c -> settings.profiles.value.find { it.config == c } }
        val dir = File(app.filesDir, "responses")
        // A guest's (or a login being tried out) is thrown away with it.
        if (p == null) return ResponseStore(File(app.cacheDir, "responses-guest"))
        // From before several accounts: the first one's.
        if (p.id == settings.active.value?.id) File(app.filesDir, "api").takeIf { it.isDirectory }?.let { dir.mkdirs(); it.renameTo(File(dir, p.key)) }
        return ResponseStore(File(dir, p.key))
    }

    /** [p] signed out: what it last saw goes too. */
    fun forgetResponses(p: eu.bradshaw.seidr.data.Profile) {
        client.forget(p.config)
        File(app.filesDir, "responses/${p.key}").deleteRecursively()
    }

    val client = SubsonicClient({ settings.server.value ?: guest.value?.config }, settings.coverSalt, baseHttp, ::responses, status)
    /** Kid mode's rules, while the login in use is a kid's (see `Kids`). */
    val kids = eu.bradshaw.seidr.data.Kids(
        loginNow = { settings.server.value ?: guest.value?.config },
        userNow = { userNow },
        logins = kotlinx.coroutines.flow.combine(settings.server, guest) { s, g -> s ?: g?.config }
            .distinctUntilChanged(),
        apiFor = { client.strictFor(it) },
        dir = File(app.filesDir, "kids"),
        scope = scope,
        context = app,
        http = baseHttp,
        guestNow = { settings.server.value == null && guest.value != null },
    )

    /** Settings → Report problems, which kids don't get. */
    private val badReportsOn = kotlinx.coroutines.flow.combine(settings.badReports, settings.server) { on, s -> on && s?.isKid != true }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, settings.badReports.value && settings.server.value?.isKid != true)

    /** Navidrome's own API, for what Subsonic has no call for. The signed-in login only. */
    val navidrome = eu.bradshaw.seidr.data.NavidromeApi(baseHttp) { settings.server.value }
    /** Settings' Hide kids' / report playlists; a kid's login always hides both. */
    private fun hiding(setting: kotlinx.coroutines.flow.StateFlow<Boolean>) = kotlinx.coroutines.flow.combine(setting, settings.server) { hide, s -> hide || s?.isKid == true }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, setting.value || settings.server.value?.isKid == true)
    /** Works out the built-in playlists made from plays (Anthems, Hot, Rediscover). */
    val stock = eu.bradshaw.seidr.data.StockSource(baseHttp, client::strictFor)
    val stockStars = eu.bradshaw.seidr.data.StockStars(app, user, scope)
    /** What each playlist folder holds, as last listed. */
    val folderStore = eu.bradshaw.seidr.data.FolderStore(app) { settings.server.value }
    val library = Library(client, hiding(settings.hideKidsPlaylists), hiding(settings.hideBadPlaylists), username, settings.othersPrivatePlaylists, kids, scope, navidrome,
        stockStars, stock, { settings.server.value }, folderStore.listed)
    /** Which playlists have a picture of their own, and changing it. */
    val playlistPictures = eu.bradshaw.seidr.data.PlaylistPictures(app, navidrome, { settings.server.value }, library, kids, scope) { list ->
        // Its listing has every smart playlist's rules: their history notes them.
        scope.launch { smart.listed(list, settings.server.value?.username) }
        // And what each folder holds.
        if (list != null) folderStore.noted(list)
    }

    /** Whether the server can say what sounds alike, for song radio and journeys. */
    val sonic = eu.bradshaw.seidr.data.Sonic(settings.server, { settings.server.value }, status.returns, client::strictFor, scope)

    /** The guest account is in use. */
    val guestAccount: Boolean get() = settings.server.value?.guest == true
    /** The guest account's: the screens offer nothing that writes. */
    val readOnly: Boolean get() = guestAccount

    val db = AppDatabase.build(app) { settings.active.value?.id.orEmpty() }

    /** The account in use's id, for everything kept per account; "" for nobody. */
    private val owner: String get() = settings.active.value?.id.orEmpty()

    /** Who's using the app, switching, locks and signing in and out. */
    val accounts by lazy { eu.bradshaw.seidr.data.Accounts(this) }
    /** Everyone's pictures, for the account picker. */
    val avatars by lazy { eu.bradshaw.seidr.data.Avatars(this) }

    /** Earlier versions of the user's playlists, and deleted ones (see `PlaylistHistory`). */
    val history = eu.bradshaw.seidr.data.PlaylistHistory(db.history(), { owner }).also { library.history = it; library.historyOwner = { owner }; library.taken = { if (owner.isEmpty()) null else takenBy(owner) } }
    val files = MusicFiles(app)
    val downloads = DownloadIndex(db.offline(), settings.active, scope)
    /** Covers and lyrics beside the downloads, for offline. */
    val companions = eu.bradshaw.seidr.sync.Companions(files, client, library, db.offline()) { settings.active.value }

    /** What syncs would delete, and wait to be told ([eu.bradshaw.seidr.sync.DeletionRules]). */
    val losses = eu.bradshaw.seidr.sync.LossStore(java.io.File(app.noBackupFilesDir, "losses"))

    private val takens = java.util.concurrent.ConcurrentHashMap<String, eu.bradshaw.seidr.sync.Taken>()

    /** What [owner]'s edits, hearts and plays here take out of what they've downloaded, so no sync asks about that. */
    fun takenBy(owner: String): eu.bradshaw.seidr.sync.Taken = takens.computeIfAbsent(owner) {
        // As they are at the time: it outlives a change of password, and of who's in use.
        fun login() = settings.profile(owner)?.config ?: throw java.io.IOException("signed out")
        eu.bradshaw.seidr.sync.Taken(
            losses, owner, scope,
            api = { client.strictFor(login()) },
            sources = { db.offline().sources(owner).map { it.id } },
            rules = {
                val login = login()
                val native = if (login == settings.server.value) navidrome else eu.bradshaw.seidr.data.NavidromeApi(baseHttp) { login }
                native.playlists().first.associate { it.id to it.rules }
            },
            // Until a listing of theirs has said which are, any may be.
            mayBeRuled = { id -> owner != this.owner || smart.ids.value.let { it.isEmpty() || id in it } },
            seen = { if (owner == this.owner) library.playlistSongs.value else emptyMap() },
        )
    }

    /** Sync and downloads for each account signed in here, as that account. */
    val logins = eu.bradshaw.seidr.sync.Logins(
        settings, client, { kids }, db.offline(), files,
        protectedIds = { setOfNotNull(NowPlaying.currentSongId) },
        stock = stock,
        losses = losses,
        replayEdits = { editorFor(it).replayPending() },
        taken = ::takenBy,
    )

    val playlistPlays = PlaylistPlays(app, user, scope)
    val wrappedSeen = eu.bradshaw.seidr.data.WrappedSeen(app, user, scope)
    /** What Home features, as each person has said: hidden, in season, featured for everyone. */
    val featured = eu.bradshaw.seidr.data.FeaturedStore(app, user, scope)
    /** Makes each person's Wrapped! where nothing else does, and gives them all their covers. */
    private val wrappedMaker = app.getSharedPreferences("device", Context.MODE_PRIVATE).let { prefs ->
        eu.bradshaw.seidr.data.WrappedMaker(baseHttp, client::strictFor,
            recall = { prefs.getString("wrappedMaker.$it", null) },
            note = { key, s -> prefs.edit().putString("wrappedMaker.$key", s).apply() },
            cover = { eu.bradshaw.seidr.ui.wrapped.wrappedPicture(app, it) })
    }

    /** [p]'s, if it's due. A year of plays is a few megabytes, so not on a metered network. */
    private suspend fun makeWrapped(p: eu.bradshaw.seidr.data.Profile) {
        if (app.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered) return
        try {
            var changed = wrappedMaker.run(p)
            // One just made shows, whatever comes of the covers.
            try { if (wrappedMaker.picture(p)) changed = true } finally { if (changed && p.id == settings.active.value?.id) library.refreshPlaylists() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("Wrapped", "couldn't make one: $e")
        }
    }

    /** Settings that follow each person to their other devices. */
    val settingsSync = eu.bradshaw.seidr.data.SettingsSync(this)
    val settingsFile = eu.bradshaw.seidr.data.SettingsFile(this)
    val albumPlays = AlbumPlays(app) { user.value }

    val lyricsOffsets = LyricsOffsets(app, { settings.active.value?.id }, { id -> settings.profile(id)?.let { client.strictFor(it.config) } }, scope)

    val sync: SyncCoordinator

    /**
     * Playlist writes as the account in use. Read it for each edit: it stays that
     * account's until the edit is done, whoever is in use by then.
     */
    val editor: PlaylistEditor get() = editorFor(settings.active.value)

    private fun editorFor(p: eu.bradshaw.seidr.data.Profile?) = PlaylistEditor(
        api = { p?.let { client.strictFor((settings.profile(it.id) ?: it).config) } ?: client.strict },
        dao = db.offline().asEditQueue(p?.id.orEmpty()),
        taking = p?.let { takenBy(it.id) } ?: eu.bradshaw.seidr.sync.Taking.None,
        afterEdit = { id ->
            if (p?.id == settings.active.value?.id) {
                library.notifyPlaylistEdited(id)
                // Home and Library show the listing's counts, so fetch it again too.
                scope.launch { runCatching { library.refreshPlaylists() } }
            }
        },
        text = { app.getString(it) },
        onCreated = { if (p?.id == settings.active.value?.id) playlistPlays.record(it) },
        onListing = {
            if (p != null) scope.launch {
                // One of Seiðr's own lists, not the playlist itself: ringing would take off its rating, if it has one.
                val list = library.allPlaylists.value?.firstOrNull { eu.bradshaw.seidr.data.HiddenLists.isOne(it.name) && it.owner != null && it.ownedBy(p.username) }
                if (list != null) eu.bradshaw.seidr.data.HiddenLists.ring(client.strictFor((settings.profile(p.id) ?: p).config), list.id)
            }
        },
    )

    /** Smart playlists' rules: reading, saving and making them (Navidrome's own API). */
    val smart by lazy {
        eu.bradshaw.seidr.data.SmartPlaylists(
            app, navidrome, history,
            text = { app.getString(it) },
            taking = { takenBy(owner) },
            afterEdit = { id ->
                library.notifyPlaylistEdited(id)
                scope.launch { runCatching { library.refreshPlaylists() } }
            },
            onCreated = { playlistPlays.record(it) },
        )
    }

    /** Playlist folders: making them, and moving playlists in and out. */
    val folders by lazy {
        eu.bradshaw.seidr.data.Folders(
            folderStore, navidrome, library, { smart }, { editor }, { history.deleted(it) }, scope,
        )
    }

    /** What changed on the server, so open screens can reload (see [LiveEvents]). */
    enum class Change {
        /** A scan added, changed or removed music. */
        MUSIC,
        /** Plays or saves (songs, albums) changed; a burst per track played. */
        ANNOTATIONS,
        /** A kid's rules changed: the same music, seen through new lists. */
        KIDS,
    }

    private val _changes = kotlinx.coroutines.flow.MutableSharedFlow<Change>(extraBufferCapacity = 8)
    val changes: kotlinx.coroutines.flow.SharedFlow<Change> = _changes

    fun changed(change: Change) {
        if (change == Change.MUSIC) {
            library.forgetMusic()
            // Tags may have changed (say, ReplayGain added): sample the library again.
            loudness.refresh(soon = true)
        }
        _changes.tryEmit(change)
    }

    /** Loves changed (here or elsewhere): a downloaded Loved list follows them. */
    fun lovedChanged() {
        val id = eu.bradshaw.seidr.data.db.SourceType.STARRED_ID
        if (id in downloads.sources.value) sync.request(setOf(id))
    }

    val bad = BadReports(badReportsOn, library, { editor }, { db.offline().edits(owner) }, scope, app) { client.strict }

    init {
        settingsSync.start()
        // A question an earlier run left is asked before the first pass.
        scope.launch { settings.active.collect { p -> if (p != null) losses.load(p.id) } }
        // New kid rules (an approval, say) change what every screen shows. Unchanged
        // lists keep the same rules object, so this fires only on a real change.
        scope.launch { kids.rules.drop(1).distinctUntilChanged { a, b -> a === b }.collect { _changes.tryEmit(Change.KIDS) } }
        sync = SyncCoordinator(app, logins, losses, db.offline(), companions, settings, scope, beforeSync = {
            lyricsOffsets.sync()
        }, afterSync = {
            if (settings.kidLogins.value.any { !it.guest }) runCatching { kids.keepOwn() }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; android.util.Log.w("Kids", "own lists: $it") }
            // Keep every playlist openable offline (see Library.warmPlaylists). Wi-Fi only.
            val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
            if (status.online.value && !cm.isActiveNetworkMetered) library.warmPlaylists()
            bad.refresh()
            settings.active.value?.let { accounts.refresh(it) }
            // Read again: the refresh may just have learnt how the server spells their name.
            settings.active.value?.let { makeWrapped(it) }
        }, afterOther = ::makeWrapped)
        // Every playlist change, wherever it came from (an edit here, a live event, a
        // listing that moved): a downloaded one syncs. Changes come in bursts (an event,
        // then the listing), so batch them.
        // A playlist in a folder changed, so the folder's songs will too. (A folder's own news says so itself.)
        scope.launch {
            library.playlistEdited.collect { id -> library.folders.value.let { if (!it.isFolder(id) && it.parent(id) != null) folders.settle(listOf(id)) } }
        }
        scope.launch {
            val due = mutableSetOf<String>()
            library.playlistEdited.collect { id ->
                val source = PlaylistEditor.sourceId(id)
                if (source !in downloads.sources.value) return@collect
                val first = synchronized(due) { due.isEmpty().also { due += source } }
                if (first) launch {
                    kotlinx.coroutines.delay(1_000)
                    sync.request(synchronized(due) { due.toSet().also { due.clear() } })
                }
            }
        }
    }

    val player by lazy { PlayerConnection(app, this) }
    /** The home screen widget. */
    val widgets by lazy { eu.bradshaw.seidr.widget.Widgets(this) }
    val storyMusic by lazy { eu.bradshaw.seidr.playback.StoryMusic(app, this) }
    val sleep = eu.bradshaw.seidr.playback.SleepTimer()
    val loudness by lazy { eu.bradshaw.seidr.playback.LoudnessCoverage(app, settings, client, scope) }
    val streamQuality by lazy { eu.bradshaw.seidr.playback.StreamQuality(app, settings, client, scope) }

    val live by lazy { LiveEvents(this, scope) }

    /** Listening now: what others play, and telling them what this device plays. */
    val listening by lazy { eu.bradshaw.seidr.data.Listening(this) }

    /** Shared queues: joining someone's, and others joining this device's. */
    val share by lazy { eu.bradshaw.seidr.share.Sharing(this) }

    /** One queue per person: following their other device, and being followed. */
    val own by lazy { eu.bradshaw.seidr.share.Own(this) }

    /** Seiðr Connect: other devices on this account, and which one is playing. */
    val connect by lazy { eu.bradshaw.seidr.connect.Connect(app, settings, settingsSync::deviceKey, settingsSync::secret, settingsSync.secretChanges) { player.connect() } }

    /** The visualiser's settings, hidden presets and tuner memory. */
    /** Songs streamed lately, so going back to one doesn't fetch it again. */
    val streamCache by lazy { eu.bradshaw.seidr.playback.StreamCache(app, baseHttp) }

    /** Lyrics the server hasn't got, when the user asks for them. */
    val onlineLyrics by lazy { eu.bradshaw.seidr.data.OnlineLyrics(publicHttp, File(app.cacheDir, "online-lyrics")) }

    val presetPack by lazy { eu.bradshaw.seidr.vis.PresetPack(app, publicHttp, scope) }
    val visPrefs by lazy { eu.bradshaw.seidr.vis.VisPrefs(app, user, scope) }

    companion object {
        @Volatile private var instance: Graph? = null

        fun get(context: Context): Graph = instance ?: synchronized(this) {
            instance ?: Graph(context.applicationContext as Application).also { instance = it }
        }
    }
}
