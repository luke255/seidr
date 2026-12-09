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
import eu.bradshaw.seidr.sync.RoomSyncStore
import eu.bradshaw.seidr.sync.SubsonicSyncServer
import eu.bradshaw.seidr.sync.SyncCoordinator
import eu.bradshaw.seidr.sync.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.getAndUpdate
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

    /** Whose preferences apply: the signed-in user, else the guest one. Lowercased username. */
    val user: kotlinx.coroutines.flow.StateFlow<String?> =
        kotlinx.coroutines.flow.combine(settings.server, guest) { s, g -> (s ?: g?.config)?.username?.trim()?.lowercase() }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, settings.server.value?.username?.trim()?.lowercase())

    /** A client certificate, for servers behind a proxy that asks for one. */
    val clientCert = eu.bradshaw.seidr.data.ClientCert(app).also { it.install() }

    val baseHttp: OkHttpClient = OkHttpClient.Builder()
        .sslSocketFactory(clientCert.socketFactory, clientCert.trustManager)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
        // Pooled connections made without the certificate would keep failing.
        .also { http -> clientCert.onChanged = { http.connectionPool.evictAll(); sync.request() } }

    /** The theme to show: this device's, or while playing for a guest, theirs. */
    val theme: kotlinx.coroutines.flow.StateFlow<String> =
        kotlinx.coroutines.flow.combine(settings.theme, settings.server, guest) { own, s, g -> if (s == null) g?.theme ?: own else own }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, settings.theme.value)

    val client = SubsonicClient({ settings.server.value ?: guest.value?.config }, settings.coverSalt, baseHttp, ResponseStore(File(app.filesDir, "api")), status)
    /** Kid mode's rules, while the login in use is a kid's (see `Kids`). */
    val kids = eu.bradshaw.seidr.data.Kids(
        loginNow = { settings.server.value ?: guest.value?.config },
        logins = kotlinx.coroutines.flow.combine(settings.server, guest) { s, g -> s ?: g?.config }
            .distinctUntilChanged(),
        api = { client.strict },
        dir = File(app.filesDir, "kids"),
        scope = scope,
        context = app,
        http = baseHttp,
        guestNow = { settings.server.value == null && guest.value != null },
    )

    /** Settings → Reporting, which kids don't get. */
    private val badReportsOn = kotlinx.coroutines.flow.combine(settings.badReports, settings.server) { on, s -> on && s?.isKid != true }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, settings.badReports.value && settings.server.value?.isKid != true)

    /** Navidrome's own API, for what Subsonic has no call for. The signed-in login only. */
    val navidrome = eu.bradshaw.seidr.data.NavidromeApi(baseHttp) { settings.server.value }
    /** Settings' Hide kids' / report playlists; a kid's login always hides both. */
    private fun hiding(setting: kotlinx.coroutines.flow.StateFlow<Boolean>) = kotlinx.coroutines.flow.combine(setting, settings.server) { hide, s -> hide || s?.isKid == true }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, setting.value || settings.server.value?.isKid == true)
    val library = Library(client, hiding(settings.hideKidsPlaylists), hiding(settings.hideBadPlaylists), user, settings.othersPrivatePlaylists, kids, scope, navidrome,
        eu.bradshaw.seidr.data.LovedStar(app, user, scope))
    /** Which playlists have a picture of their own, and changing it. */
    val playlistPictures = eu.bradshaw.seidr.data.PlaylistPictures(app, navidrome, { settings.server.value }, library, kids, scope) { list ->
        // Its listing has every smart playlist's rules: their history notes them.
        scope.launch { smart.listed(list, settings.server.value?.username) }
    }

    /** While an admin browses as one of their kids (see `KidView`); null otherwise. */
    val kidView = kotlinx.coroutines.flow.MutableStateFlow<eu.bradshaw.seidr.data.KidView?>(null)
    /** What the browsing screens read: the viewed kid's library, else [library]. */
    val browse: Library get() = kidView.value?.library ?: library
    /** The kid rules the browsing screens apply: the viewed kid's, else [kids]. */
    val browseKids: eu.bradshaw.seidr.data.Kids get() = kidView.value?.kids ?: kids
    /** Whose screens these are: the viewed kid's login, else the signed-in one. */
    val browseLogin: kotlinx.coroutines.flow.StateFlow<eu.bradshaw.seidr.data.ServerConfig?> =
        kotlinx.coroutines.flow.combine(settings.server, kidView) { s, v -> v?.config ?: s }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, settings.server.value)
    /** Browsing as a kid: the screens offer nothing that writes. */
    val readOnly: Boolean get() = kidView.value != null

    fun stopKidView() { kidView.getAndUpdate { null }?.close() }
    val db = AppDatabase.build(app)
    /** Earlier versions of the user's playlists, and deleted ones (see `PlaylistHistory`). */
    val history = eu.bradshaw.seidr.data.PlaylistHistory(db.history()).also { library.history = it }
    val files = MusicFiles(app)
    val downloads = DownloadIndex(db.offline(), scope)
    /** Covers and lyrics beside the downloads, for offline. */
    val companions = eu.bradshaw.seidr.sync.Companions(files, client, library, db.offline())

    val engine = SyncEngine(
        server = SubsonicSyncServer { client.strict },
        store = RoomSyncStore(db.offline()),
        files = files,
        protectedIds = { setOfNotNull(NowPlaying.currentSongId) },
        gate = {
            // Kid mode: only approved songs download, by lists fetched fresh for this pass.
            if (!kids.isKid) null
            else (kids.refresh() ?: throw java.io.IOException("signed in as someone else")).let { r ->
                eu.bradshaw.seidr.sync.TrackGate(r.lists.approved.map { it.id }.toSet())
            }
        },
    )

    val playlistPlays = PlaylistPlays(app)
    val wrappedSeen = eu.bradshaw.seidr.data.WrappedSeen(app, user, scope)
    val albumPlays = AlbumPlays(app)

    val lyricsOffsets = LyricsOffsets(app, { client.strict }, scope)

    val sync: SyncCoordinator

    val editor = PlaylistEditor(
        api = { client.strict },
        dao = db.offline().asEditQueue(),
        afterEdit = { id ->
            library.notifyPlaylistEdited(id)
            // Home and Library show the listing's counts, so fetch it again too.
            scope.launch { runCatching { library.refreshPlaylists() } }
        },
        text = { app.getString(it) },
        onCreated = { playlistPlays.record(it) },
    )

    /** Smart playlists' rules: reading, saving and making them (Navidrome's own API). */
    val smart by lazy {
        eu.bradshaw.seidr.data.SmartPlaylists(
            app, navidrome, history,
            text = { app.getString(it) },
            afterEdit = { id ->
                library.notifyPlaylistEdited(id)
                scope.launch { runCatching { library.refreshPlaylists() } }
            },
            onCreated = { playlistPlays.record(it) },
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
            kidView.value?.library?.forgetMusic()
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

    val bad = BadReports(badReportsOn, library, editor, db.offline(), scope, app) { client.strict }

    init {
        // New kid rules (an approval, say) change what every screen shows. Unchanged
        // lists keep the same rules object, so this fires only on a real change.
        scope.launch { kids.rules.drop(1).distinctUntilChanged { a, b -> a === b }.collect { _changes.tryEmit(Change.KIDS) } }
        // Signed out or in as someone else: whatever kid view was open was theirs.
        scope.launch { settings.server.drop(1).collect { stopKidView() } }
        // The history is one login's: someone else signing in starts it afresh.
        scope.launch {
            val prefs = app.getSharedPreferences("device", android.content.Context.MODE_PRIVATE)
            settings.server.collect { s ->
                val who = s?.let { "${it.url.trimEnd('/')}|${it.username.lowercase()}" } ?: return@collect
                if (prefs.getString("history_login", null) != who) {
                    history.clear()
                    prefs.edit().putString("history_login", who).apply()
                }
            }
        }
        sync = SyncCoordinator(app, engine, db.offline(), companions, settings, scope, beforeSync = {
            editor.replayPending()
            NowPlaying.flushScrobbles(this)
            lyricsOffsets.sync()
        }, afterSync = {
            // Keep every playlist openable offline (see Library.warmPlaylists). Wi-Fi only.
            val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
            if (status.online.value && !cm.isActiveNetworkMetered) library.warmPlaylists()
            bad.refresh()
        })
        // Every playlist change, wherever it came from (an edit here, a live event, a
        // listing that moved): the kid view's screens reload too, and a downloaded
        // one syncs. Changes come in bursts (an event, then the listing), so batch them.
        scope.launch {
            val due = mutableSetOf<String>()
            library.playlistEdited.collect { id ->
                kidView.value?.library?.notifyPlaylistEdited(id)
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
    val storyMusic by lazy { eu.bradshaw.seidr.playback.StoryMusic(app, this) }
    val sleep = eu.bradshaw.seidr.playback.SleepTimer()
    val loudness by lazy { eu.bradshaw.seidr.playback.LoudnessCoverage(app, settings, client, scope) }
    val streamQuality by lazy { eu.bradshaw.seidr.playback.StreamQuality(app, settings, client, scope) }

    val live by lazy { LiveEvents(this, scope) }

    /** Listening now: what others play, and telling them what this device plays. */
    val listening by lazy { eu.bradshaw.seidr.data.Listening(this) }

    /** Seiðr Connect: other devices on this account, and which one is playing. */
    val connect by lazy { eu.bradshaw.seidr.connect.Connect(app, settings) { player.connect() } }

    /** The visualiser's settings, hidden presets and tuner memory. */
    val presetPack by lazy { eu.bradshaw.seidr.vis.PresetPack(app, baseHttp, scope) }
    val visPrefs by lazy { eu.bradshaw.seidr.vis.VisPrefs(app, user, scope) }

    companion object {
        @Volatile private var instance: Graph? = null

        fun get(context: Context): Graph = instance ?: synchronized(this) {
            instance ?: Graph(context.applicationContext as Application).also { instance = it }
        }
    }
}
