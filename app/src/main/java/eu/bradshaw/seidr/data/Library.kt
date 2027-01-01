package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Album
import eu.bradshaw.seidr.data.api.Artist
import eu.bradshaw.seidr.data.api.Envelope
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.data.api.SearchResult
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.data.api.SubsonicClient
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.SubsonicResponse
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.time.LocalDate

/**
 * Read access for screens, over the lenient API (falls back to the last-seen
 * response when offline). Nothing here is ever used to decide a deletion.
 *
 * Signed in as a kid, everything it hands out is filtered by [kids]' rules
 * (songs, albums, artists, playlists, lyrics), so screens, the car and
 * search all see the same kid's-eye view.
 */
class Library(
    private val client: SubsonicClient,
    /** Leave out the "Seidr: Kids …" playlists (Settings → Accounts, on by default). */
    private val hideKids: StateFlow<Boolean>,
    /** Leave out the "Bad: " playlists (Settings → Library, on by default). */
    private val hideBad: StateFlow<Boolean>,
    /** The username in use (signed in, else the guest's), lowercased ([ProfileRules.nameInUse]). */
    private val user: StateFlow<String?>,
    private val showOthersPrivate: StateFlow<Boolean>,
    private val kids: Kids,
    private val scope: CoroutineScope,
    /** Navidrome's own API for the same login, which alone knows starred playlists; null for none. */
    private val navidrome: NavidromeApi? = null,
    /** This device's stars on the built-in playlists. */
    private val stockStars: StockStars? = null,
    private val stockSource: StockSource? = null,
    /** The signed-in login, whose plays make the built-in playlists. */
    private val login: () -> ServerConfig? = { null },
    /** What each playlist folder's rules name (see [FolderStore]). */
    private val listedInFolders: StateFlow<Map<String, List<String>>> = MutableStateFlow(emptyMap()),
) {
    /** The safety net, told of every full fetch and listing. */
    var history: PlaylistHistory? = null
    /** Whose history a fetch starting now is for. */
    var historyOwner: () -> String = { "" }
    /** Hearts and stars are sent in this, for whoever's in use (null: nobody signed in). */
    var taken: () -> eu.bradshaw.seidr.sync.Taken? = { null }

    private val api get() = client.api

    /**
     * Bumped by [clear] when another account takes over. Whatever was being
     * fetched for the last one is dropped when it arrives, not shown to the next.
     */
    private var epoch = 0
    private fun epoch() = synchronized(this) { epoch }
    private inline fun ifStill(e: Int, block: () -> Unit) = synchronized(this) { if (e == epoch) block() }
    private val kid: KidRules? get() = kids.current

    private val _allPlaylists = MutableStateFlow<List<Playlist>?>(null)
    /** Every playlist, including the kids' and "Bad: " ones that [playlists] may hide. */
    val allPlaylists: StateFlow<List<Playlist>?> = _allPlaylists.asStateFlow()

    private val _playlists = MutableStateFlow<List<Playlist>?>(null)
    /**
     * The playlists screens show: the kids' and "Bad: " ones are left out
     * unless Settings asks for them (each in its own section), and so are
     * other users' private ones (which admins get). Wrapped! playlists aren't
     * here ([wrapped] has them; screens show them in a folder of their own,
     * `WrappedRules.folder`). One in a folder goes by its own name, without the
     * folder's ([folders]).
     */
    val playlists: StateFlow<List<Playlist>?> = _playlists.asStateFlow()

    private val _wrapped = MutableStateFlow<List<Wrapped>>(emptyList())
    /** The user's own Wrapped! playlists, newest year first (see [WrappedRules]). */
    val wrapped: StateFlow<List<Wrapped>> = _wrapped.asStateFlow()

    private val _folders = MutableStateFlow(FolderTree.NONE)
    /** Which of [playlists] are folders, and what's in them. It has the names the server has. */
    val folders: StateFlow<FolderTree> = _folders.asStateFlow()

    private val chosenPictures = MutableStateFlow<Set<String>>(emptySet())
    /** Which playlists have a picture of their own, as [PlaylistPictures] knows: what's in a folder shows the folder's if it has none. */
    fun picturesChosen(ids: Set<String>) { chosenPictures.value = ids }

    private fun shown(list: List<Playlist>): List<Playlist> {
        // The kids' and Bad: lists run kid mode and reporting, and status lists carry Listening now; they're not for listening.
        val extra = extraWrapped(list)
        return list.filterNot {
            it.id in extra || HiddenLists.isOne(it.name) || (hideKids.value && KidRules.isKidsList(it.name)) || (hideBad.value && BadReports.isBadPlaylist(it.name)) ||
                (!showOthersPrivate.value && isOthersPrivate(it))
        }
    }

    private fun visible(list: List<Playlist>): List<Playlist> = shown(list).let { visible(it, FolderTree(it, listedInFolders.value, chosenPictures.value)) }

    private fun visible(shown: List<Playlist>, tree: FolderTree): List<Playlist> {
        val today = LocalDate.now()
        val named = shown.mapNotNull { p ->
            if (WrappedRules.read(p, today) != null) null
            else p.copy(name = if (tree.parent(p.id) == null) p.name else tree.short(p.id), coverArt = tree.cover(p.id))
        }
        return kid?.playlists(named) ?: named
    }

    /** What `WrappedMaker` is part-way through, or has yet to take away. */
    private fun extraWrapped(list: List<Playlist>): Set<String> = user.value?.let { WrappedRules.extras(list, it) }.orEmpty()

    private fun ownWrapped(list: List<Playlist>): List<Wrapped> {
        val today = LocalDate.now()
        val extra = extraWrapped(list)
        return list.filterNot { isOthers(it) || it.id in extra }.mapNotNull { WrappedRules.read(it, today) }
            .mapNotNull { w -> kid.let { k -> if (k == null) w else k.playlist(w.playlist)?.let { w.copy(playlist = it) } } }
            .sortedByDescending { it.year }
    }

    /** A Wrapped!, and anything in a folder, goes by its short name on its own page too. */
    private fun named(p: Playlist): Playlist {
        wrapped.value.find { it.id == p.id }?.let { return p.copy(name = it.name) }
        val t = folders.value
        val folder = t.parent(p.id) ?: return p
        return p.copy(name = p.name.removePrefix(t.prefixIn(folder)).ifBlank { p.name })
    }

    /** Someone else's private playlist, which the server shows only because this login is an admin. */
    fun isOthersPrivate(p: Playlist): Boolean = !p.public && isOthers(p)

    /**
     * Someone else's playlist: shared with everyone, or (for an admin) private.
     * Home and Library keep these apart from the user's own.
     */
    fun isOthers(p: Playlist): Boolean {
        val me = user.value ?: return false
        return !p.ownedBy(me)
    }

    private fun publishPlaylists() {
        _wrapped.value = _allPlaylists.value?.let(::ownWrapped).orEmpty()
        val shown = _allPlaylists.value?.let(::shown)
        val tree = FolderTree(shown.orEmpty(), listedInFolders.value, chosenPictures.value)
        _folders.value = tree
        _playlists.value = shown?.let { visible(it, tree) }
    }

    private fun setAll(list: List<Playlist>?) { _allPlaylists.value = list; publishPlaylists() }

    private val _starredSongs = MutableStateFlow<Set<String>>(emptySet())
    /** Ids of starred ("liked") songs; the heart everywhere reads from this. */
    val starredSongs: StateFlow<Set<String>> = _starredSongs.asStateFlow()

    private val _lastLoved = MutableStateFlow<String?>(null)
    /** When the newest loved song was loved (ISO 8601), for sorting Loved by "Recently updated". */
    val lastLoved: StateFlow<String?> = _lastLoved.asStateFlow()

    private val _stars = MutableStateFlow<List<Star>>(emptyList())
    /** Starred albums, artists and playlists (the built-in ones too), newest first: Home's Starred row. */
    val stars: StateFlow<List<Star>> = stockStars?.let { built ->
        kotlinx.coroutines.flow.combine(_stars, built.stars) { s, b -> Star.sorted(s + Star.ofStock(b)) }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, Star.sorted(Star.ofStock(built.stars.value)))
    } ?: _stars.asStateFlow()

    private val _canStarPlaylists = MutableStateFlow(false)
    /**
     * Playlists can be starred: Navidrome, read through its own API (Subsonic
     * takes a playlist's star but never shows it). False until it has answered.
     */
    val canStarPlaylists: StateFlow<Boolean> = _canStarPlaylists.asStateFlow()

    private val _playlistEdited = MutableSharedFlow<String>(extraBufferCapacity = 64)
    /**
     * Ids of playlists just edited, here or elsewhere (live events, or a listing
     * that changed), so open screens reload and downloads follow.
     */
    val playlistEdited: SharedFlow<String> = _playlistEdited.asSharedFlow()
    fun notifyPlaylistEdited(id: String) { _playlistEdited.tryEmit(id) }

    private var artistsCache: List<Artist>? = null
    private var albumsCache: List<Album>? = null

    /** The server's music changed (a scan): the next artists/albums read fetches again. */
    fun forgetMusic() {
        artistsCache = null
        albumsCache = null
        stockDetails.clear()
        lastStock = 0
    }

    /** Refetches the list and returns the visible playlists (see [playlists]). */
    suspend fun refreshPlaylists(): List<Playlist> = visible(fetchAllPlaylists())

    /**
     * Refetches every playlist. Any that changed since the last listing (or came
     * or went) is announced on [playlistEdited], so open screens reload and
     * downloads follow, whatever made the change.
     */
    suspend fun fetchAllPlaylists(): List<Playlist> {
        val e = epoch()
        val owner = historyOwner()
        val list = api.getPlaylists().ok().playlists?.playlist.orEmpty()
        ifStill(e) {
            val before = _allPlaylists.value
            setAll(list)
            if (before != null) changedPlaylists(before, list).forEach(::notifyPlaylistEdited)
            // Nobody's signed in, and it's playing for someone: their history is their own devices' to keep.
            history?.takeIf { owner.isNotEmpty() }?.let { h -> scope.launch { h.listed(list, owner) } }
        }
        return list
    }

    suspend fun playlist(id: String): Playlist {
        val e = epoch()
        val owner = historyOwner()
        val p = api.getPlaylist(id).ok().playlist ?: error("No playlist")
        ifStill(e) {
            rememberSongs(p)
            history?.takeUnless { isOthers(p) || owner.isEmpty() }?.let { h -> scope.launch { h.seen(p, owner) } }
            checkListing(p)
        }
        return forKid(named(p))
    }

    private var listingJob: Job? = null

    /**
     * A full fetch newer than the listing's entry (or one the listing lacks) means
     * the listing is stale, so Home and Library's counts are wrong: fetch it again.
     * Smart playlists change on every read, so they're left to scans.
     */
    private fun checkListing(p: Playlist) {
        if (p.readonly) return
        val listed = _allPlaylists.value ?: return
        if (listed.find { it.id == p.id }?.changed == p.changed) return
        if (listingJob?.isActive == true) return
        listingJob = scope.launch { runCatching { fetchAllPlaylists() } }
    }

    private fun forKid(p: Playlist): Playlist = kid?.let { it.playlist(p) ?: error("No playlist") } ?: p
    private fun forKid(a: Album): Album = kid?.let { it.album(a) ?: error("No album") } ?: a

    // Last-seen copies, without touching the network: the car shows these at once
    // rather than wait on a patchy mobile connection, then refreshes behind them.
    fun cachedPlaylists(): List<Playlist>? =
        playlists.value ?: client.cached("getPlaylists.view")?.response?.playlists?.playlist?.let(::visible)
    fun cachedPlaylist(id: String): Playlist? = client.cached("getPlaylist.view", "id" to id)?.response?.playlist
        ?.let(::named)?.let { p -> kid.let { k -> if (k == null) p else k.playlist(p) } }
    fun cachedStarredSongs(): List<Song>? = client.cached("getStarred2.view")?.response?.starred2?.song
        ?.sortedByDescending { it.starred ?: "" }?.let { s -> kid?.songs(s) ?: s }
    fun cachedAlbum(id: String): Album? = client.cached("getAlbum.view", "id" to id)?.response?.album
        ?.let { a -> kid.let { k -> if (k == null) a else k.album(a) } }

    private val _playlistSongs = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    /**
     * Song ids per playlist, as last seen. Lets a playlist whose tracks are all
     * downloaded by other means (inside a downloaded smart playlist, say) count
     * as available offline. Display only, like the rest of this class.
     */
    val playlistSongs: StateFlow<Map<String, List<String>>> = _playlistSongs.asStateFlow()
    private val seenChanged = mutableMapOf<String, String?>()
    @Volatile private var lastWarm = 0L

    private fun rememberSongs(p: Playlist) {
        synchronized(seenChanged) { seenChanged[p.id] = p.changed }
        _playlistSongs.update { it + (p.id to p.entry.map { e -> e.id }) }
    }

    /** Fills [playlists] and [playlistSongs] from the display cache, without the network. */
    fun loadCachedPlaylists() {
        val e = epoch()
        // The hearts too: the notification shows them with the app closed.
        val loved = runCatching { client.cached("getStarred2.view")?.ok()?.starred2?.song }.getOrNull()
        if (loved != null) ifStill(e) { if (_starredSongs.value.isEmpty()) _starredSongs.value = loved.map { it.id }.toSet() }
        val list = runCatching { client.cached("getPlaylists.view")?.ok()?.playlists?.playlist }.getOrNull() ?: return
        ifStill(e) { if (_allPlaylists.value == null) setAll(list) }
        for (s in Stock.PLAYED) readStock(s)?.let { songs -> ifStill(e) { _stock.update { if (s in it) it else it + (s to songs) } } }
        for (p in list) {
            if (epoch() != e) return
            runCatching { client.cached("getPlaylist.view", "id" to p.id)?.ok()?.playlist }.getOrNull()?.let { ifStill(e) { rememberSongs(it) } }
        }
    }

    /**
     * Refreshes every playlist's cached track list, so any playlist can be opened
     * offline. Unchanged playlists are skipped; smart (readonly) ones always
     * look changed, so callers run this on unmetered networks only.
     */
    suspend fun warmPlaylists() {
        val now = System.currentTimeMillis()
        if (now - lastWarm < 15 * 60_000L) return
        lastWarm = now
        for (p in fetchAllPlaylists()) {
            val known = synchronized(seenChanged) { seenChanged[p.id] }
            if (!p.readonly && p.changed != null && known == p.changed) continue
            runCatching { playlist(p.id) }
        }
    }
    suspend fun album(id: String): Album = (api.getAlbum(id).ok().album ?: error("No album")).let(::forKid)
    suspend fun artist(id: String): Artist = (api.getArtist(id).ok().artist ?: error("No artist"))
        .let { a -> kid?.let { it.artist(a) ?: error("No artist") } ?: a }
    suspend fun song(id: String): Song? = anySong(id)?.let { s -> kid.let { k -> if (k == null) s else k.song(s) } }
    /** As the server has it: for a kid, what's shown of it has to go through `KidRules.heard`. */
    suspend fun anySong(id: String): Song? = runCatching { api.getSong(id).ok().song }.getOrNull()

    suspend fun artists(refresh: Boolean = false): List<Artist> {
        val e = epoch()
        val all = artistsCache.takeUnless { refresh }
            ?: api.getArtists().ok().artists.let { a ->
                a?.index.orEmpty().flatMap { it.artist }.also { ifStill(e) { artistsCache = it; SortName.listen(a?.ignoredArticles) } }
            }
        return kid?.artists(all) ?: all
    }

    /** Every album, paged in 500s. */
    suspend fun allAlbums(refresh: Boolean = false): List<Album> {
        val all = albumsCache.takeUnless { refresh } ?: fetchAllAlbums()
        return kid?.albums(all) ?: all
    }

    private suspend fun fetchAllAlbums(): List<Album> {
        val e = epoch()
        val api = api
        val out = mutableListOf<Album>()
        var offset = 0
        while (true) {
            val page = api.getAlbumList2("alphabeticalByName", 500, offset).ok().albumList2?.album.orEmpty()
            out += page
            if (page.size < 500) break
            offset += 500
        }
        return out.also { ifStill(e) { albumsCache = it } }
    }

    suspend fun albumList(type: String, size: Int = 20): List<Album> {
        val k = kid ?: return api.getAlbumList2(type, size).ok().albumList2?.album.orEmpty()
        // Few albums pass, so look further down the list for enough that do.
        return k.albums(api.getAlbumList2(type, 500).ok().albumList2?.album.orEmpty()).take(size)
    }

    /** Loved songs, most recently loved first (the server's order isn't defined). */
    suspend fun starredSongsList(): List<Song> {
        val e = epoch()
        val s = api.getStarred2().ok().starred2
        val songs = s?.song.orEmpty().sortedByDescending { it.starred ?: "" }
        val albums = s?.album.orEmpty().let { a -> kid?.albums(a) ?: a }.map { Star.OfAlbum(it, it.starred) }
        val artists = s?.artist.orEmpty().let { a -> kid?.artists(a) ?: a }.map { Star.OfArtist(it, it.starred) }
        ifStill(e) {
            _starredSongs.value = songs.map { it.id }.toSet()
            _lastLoved.value = songs.firstOrNull()?.starred
            _stars.update { Star.sorted(albums + artists + it.filterIsInstance<Star.OfPlaylist>()) }
        }
        return kid?.songs(songs) ?: songs
    }

    // --- The built-in playlists made from plays ---------------------------------------

    private val _stock = MutableStateFlow<Map<Stock, List<Song>>>(emptyMap())
    /**
     * The built-in playlists made from this login's plays that there's anything to show in, with
     * their songs as last seen. None for the guest account, nor on a server that can't say (see [StockSource]).
     */
    val stock: StateFlow<Map<Stock, List<Song>>> =
        kotlinx.coroutines.flow.combine(_stock, kids.rules) { all, _ -> all.mapValues { approved(it.value) }.filterValues { it.isNotEmpty() } }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyMap())
    /** Details fetched already, so a song isn't asked about each time its list is. */
    private val stockDetails = java.util.concurrent.ConcurrentHashMap<String, Song>()
    @Volatile private var lastStock = 0L

    /** A kid gets only what they can play: these lists are for playing, not for seeing what's waiting. */
    private fun approved(songs: List<Song>): List<Song> = kid.let { k -> if (k == null) songs else songs.filter { k.playable(it.id) } }

    private fun readStock(stock: Stock): List<Song>? = client.cached(STOCK_VIEW, "id" to stock.key)?.response?.playlist?.entry

    /** [stock]'s songs as last seen, without the network. */
    fun cachedStock(stock: Stock): List<Song>? = (_stock.value[stock] ?: readStock(stock))?.let(::approved)

    /** [stock]'s songs, fresh; as last seen when the server's out of reach. */
    suspend fun stockSongs(stock: Stock): List<Song> {
        val source = stockSource ?: throw StockUnavailableException("no built-in playlists")
        val config = login()?.takeUnless { it.guest } ?: throw StockUnavailableException("no built-in playlists")
        if (!client.online) cachedStock(stock)?.let { return it }
        return try {
            fetchStock(source.open(config), config, stock)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: StockUnavailableException) {
            throw e
        } catch (e: Exception) {
            cachedStock(stock) ?: throw e
        }
    }

    /** Brings [Library.stock] up to date, at most every [STOCK_MS]: plays move it slowly, and opening one fetches it. */
    suspend fun refreshStock() {
        val source = stockSource ?: return
        val config = login()?.takeUnless { it.guest } ?: return
        val now = System.currentTimeMillis()
        if (!client.online || now - lastStock < STOCK_MS) return
        lastStock = now
        val fetch = source.open(config)
        for (s in Stock.PLAYED) {
            try {
                fetchStock(fetch, config, s)
            } catch (e: kotlinx.coroutines.CancellationException) {
                lastStock = 0
                throw e
            } catch (e: StockUnavailableException) {
                continue
            } catch (e: Exception) {
                lastStock = 0 // Keep what's showing, and ask again next time.
                return
            }
        }
    }

    private suspend fun fetchStock(fetch: StockSource.Fetch, config: ServerConfig, stock: Stock): List<Song> {
        val e = epoch()
        val k = kid
        // Someone else's by the time it's here: not for this screen.
        fun ours() = config == login()
        val songs = try {
            fetch.songs(stock, k?.let { it::playable }, stockDetails::get)
        } catch (gone: StockUnavailableException) {
            if (ours()) ifStill(e) { _stock.update { it - stock } }
            throw gone
        }
        if (ours()) ifStill(e) {
            songs.associateByTo(stockDetails) { it.id }
            _stock.update { it + (stock to songs) }
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (ours()) runCatching { client.keep(config, SubsonicResponse("ok", playlist = Playlist(stock.key, songCount = songs.size, entry = songs)), STOCK_VIEW, "id" to stock.key) }
        }
        return approved(songs)
    }

    /** Loved songs and every star, fresh. */
    suspend fun refreshStarred() {
        runCatching { starredSongsList() }
        refreshPlaylistStars()
    }

    private suspend fun refreshPlaylistStars() {
        val nd = navidrome ?: return
        val began = epoch()
        val list = try {
            nd.starredPlaylists().also { ifStill(began) { _canStarPlaylists.value = true } }
        } catch (e: NotNavidromeException) {
            ifStill(began) { _canStarPlaylists.value = false }
            emptyList()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return // Out of reach: keep what's showing.
        }
        val playlists = list.map { (id, at) -> Star.OfPlaylist(id, at) }
        ifStill(began) { _stars.update { Star.sorted(it.filterNot { s -> s is Star.OfPlaylist } + playlists) } }
    }

    /** Optimistic: stars or unstars [star] at once, then writes to the server; reverts on failure. */
    suspend fun setStarred(star: Star, on: Boolean): Boolean {
        if (star is Star.OfStock) return stockStars?.let { it.star(star.stock, on); true } ?: false
        val began = epoch()
        val old = _stars.value.find { it.id == star.id }
        val now = when (star) {
            is Star.OfAlbum -> star.copy(at = java.time.Instant.now().toString())
            is Star.OfArtist -> star.copy(at = java.time.Instant.now().toString())
            is Star.OfPlaylist -> star.copy(at = java.time.Instant.now().toString())
            is Star.OfStock -> return false
        }
        _stars.update { list -> list.filterNot { it.id == star.id }.let { if (on) listOf(now) + it else it } }
        return try {
            val api = client.strict
            // Rules can go by an album's star or an artist's, and then it's any song of theirs.
            val taken = if (star is Star.OfPlaylist) null else taken()
            suspend fun send() = when (star) {
                is Star.OfAlbum -> if (on) api.starAlbum(star.id) else api.unstarAlbum(star.id)
                is Star.OfArtist -> if (on) api.starArtist(star.id) else api.unstarArtist(star.id)
                // Navidrome finds what an id is, playlists included.
                is Star.OfPlaylist -> if (on) api.star(star.id) else api.unstar(star.id)
                is Star.OfStock -> throw IllegalStateException()
            }.ok()
            if (taken != null) taken.moving(null) { send() } else send()
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ifStill(began) { _stars.update { list -> Star.sorted(list.filterNot { it.id == star.id } + listOfNotNull(old)) } }
            false
        }
    }

    suspend fun search(query: String): SearchResult {
        val k = kid ?: return api.search3(query).ok().searchResult3 ?: SearchResult()
        // Most hits won't pass, so ask for more and keep the usual numbers.
        val r = k.search(api.search3(query, 50, 100, 200).ok().searchResult3 ?: SearchResult())
        return SearchResult(r.artist.take(5), r.album.take(10), r.song.take(20))
    }

    suspend fun topSongs(artistName: String): List<Song> {
        val k = kid
        val top = runCatching { api.getTopSongs(artistName, if (k == null) 10 else 50).ok().topSongs?.song.orEmpty() }.getOrDefault(emptyList())
        return k?.songs(top)?.take(10) ?: top
    }

    /** Song radio: [from] and what the server says sounds like it (`Sonic`). Empty if it can't say; throws if it's out of reach. */
    suspend fun songRadio(from: Song): List<Song> {
        val k = kid
        val found = sonic { api.getSonicSimilarTracks(from.id, if (k == null) SonicRules.RADIO else SonicRules.RADIO_KID) }
        return SonicRules.radio(from, k?.songs(found) ?: found)
    }

    /** The songs that lead from one song to another. Empty if there's no way; throws if the server's out of reach. */
    suspend fun journey(from: String, to: String): List<Song> {
        val found = sonic { api.findSonicPath(from, to, SonicRules.JOURNEY) }
        return SonicRules.journey(kid?.songs(found) ?: found)
    }

    /** Navidrome answers for a song that hasn't been analysed with an error of its own. */
    private suspend fun sonic(ask: suspend () -> Envelope): List<Song> = try {
        ask().ok().sonicMatch.mapNotNull { it.entry }
    } catch (_: SubsonicException) { emptyList() }

    /** Those on the server that are like [id], as its agents have it. None is all a failure means. */
    suspend fun similarArtists(id: String): List<Artist> = try {
        val list = SonicRules.artists(id, api.getArtistInfo2(id, 20).ok().artistInfo2?.similarArtist.orEmpty())
        kid?.artists(list) ?: list
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) { emptyList() }

    /** Optimistic: flips the heart, then writes to the server; reverts on failure. */
    suspend fun setSongStarred(id: String, starred: Boolean): Boolean {
        val began = epoch()
        val api = client.strict
        _starredSongs.update { if (starred) it + id else it - id }
        return try {
            val send: suspend () -> Unit = { if (starred) api.star(id).ok() else api.unstar(id).ok() }
            taken()?.heart(id, starred, send) ?: send()
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ifStill(began) { _starredSongs.update { if (starred) it - id else it + id } }
            false
        }
    }

    // Recent lookups, including "none", so reopening Now Playing doesn't refetch.
    private val lyricsCache = object : LinkedHashMap<String, Lyrics?>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lyrics?>?) = size > 50
    }

    /**
     * Lyrics for a song, or null if the server has none. Throws when the server
     * can't be reached and there's no last-seen copy.
     */
    suspend fun lyrics(songId: String, artist: String, title: String): Lyrics? {
        // Kids get lyrics with approved songs only.
        if (kid?.playable(songId) == false) return null
        synchronized(lyricsCache) { if (lyricsCache.containsKey(songId)) return lyricsCache[songId] }
        val began = epoch()
        val result = try {
            Lyrics.from(api.getLyricsBySongId(songId).ok().lyricsList?.structuredLyrics.orEmpty())
        } catch (e: Exception) {
            // A server without the songLyrics extension answers with an error or a 404.
            if (e !is SubsonicException && e !is HttpException) throw e
            Lyrics.from(api.getLyrics(artist, title).ok().lyrics)
        }
        ifStill(began) { synchronized(lyricsCache) { lyricsCache[songId] = result } }
        return result
    }

    /** Signed out, or over to another account: nothing here is theirs. */
    fun clear() = synchronized(this) {
        epoch++
        synchronized(lyricsCache) { lyricsCache.clear() }
        synchronized(seenChanged) { seenChanged.clear() }
        _playlistSongs.value = emptyMap()
        lastWarm = 0
        setAll(null)
        artistsCache = null
        albumsCache = null
        _starredSongs.value = emptySet()
        _lastLoved.value = null
        _stock.value = emptyMap()
        stockDetails.clear()
        lastStock = 0
        _stars.value = emptyList()
        _canStarPlaylists.value = false
    }

    private companion object {
        /** Not an endpoint: the key the built-in playlists' last-seen songs are kept under. */
        const val STOCK_VIEW = "stock.view"
        const val STOCK_MS = 30 * 60_000L
    }

    // Last in the class: this runs at once on other threads, and must find everything above set up.
    init {
        scope.launch { hideKids.collect { publishPlaylists() } }
        scope.launch { hideBad.collect { publishPlaylists() } }
        scope.launch { kids.rules.collect { lastStock = 0; publishPlaylists() } }
        scope.launch { user.collect { publishPlaylists() } }
        scope.launch { showOthersPrivate.collect { publishPlaylists() } }
        scope.launch { listedInFolders.collect { publishPlaylists() } }
        scope.launch { chosenPictures.collect { publishPlaylists() } }
    }
}

/** Something starred that isn't a song (a starred song is Loved). */
sealed interface Star {
    val id: String
    /** When it was starred (ISO 8601), if known. */
    val at: String?

    data class OfAlbum(val album: Album, override val at: String?) : Star { override val id: String get() = album.id }
    data class OfArtist(val artist: Artist, override val at: String?) : Star { override val id: String get() = artist.id }
    /** Just the id: the playlist listing has its name and art. */
    data class OfPlaylist(override val id: String, override val at: String?) : Star
    /** A built-in playlist, starred on this device (see [StockStars]). */
    data class OfStock(val stock: Stock, override val at: String?) : Star { override val id: String get() = stock.sourceId }

    companion object {
        private fun instant(at: String?): java.time.Instant =
            at?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() } ?: java.time.Instant.EPOCH

        /** [StockStars]' stars; any this version doesn't know are left out. */
        fun ofStock(stars: Map<String, String>): List<Star> = stars.mapNotNull { (key, at) -> Stock.of(key)?.let { OfStock(it, at) } }

        /** Newest first. Subsonic and Navidrome's own API write times differently, so compare instants. */
        fun sorted(stars: List<Star>): List<Star> = stars.sortedByDescending { instant(it.at) }
    }
}

/**
 * Playlists whose listing entry changed between two listings, plus any added
 * or gone. Smart (readonly) playlists bump `changed` on every read, so only
 * their contents' size and name count.
 */
internal fun changedPlaylists(before: List<Playlist>, after: List<Playlist>): List<String> {
    val old = before.associateBy { it.id }
    val now = after.associateBy { it.id }
    return (old.keys + now.keys).filter { id ->
        // A status list changes with every song someone plays (Listening now), which is nothing to reload for.
        if ((now[id] ?: old[id])?.name?.let(HiddenLists::isOne) == true) return@filter false
        val a = old[id]
        val b = now[id]
        when {
            a == null || b == null -> true
            a.name != b.name || a.songCount != b.songCount || a.duration != b.duration -> true
            b.readonly -> false
            else -> a.changed != b.changed || a.public != b.public || a.coverArt != b.coverArt
        }
    }
}
