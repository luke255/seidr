package eu.bradshaw.seidr.sync

import eu.bradshaw.seidr.data.Stock
import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.Download
import eu.bradshaw.seidr.data.db.OfflineDao
import eu.bradshaw.seidr.data.db.OfflineSource
import java.io.IOException

fun Song.toServerTrack() = ServerTrack(
    id = id,
    size = size,
    suffix = suffix ?: contentType?.substringAfter('/')?.substringBefore(';') ?: "bin",
    title = title,
    artist = artistLine,
    album = album.orEmpty(),
    albumId = albumId,
    artistId = artistId,
    coverArt = coverArt,
    duration = duration,
)

/** [SyncServer] over the strict API: no cached fallbacks, every failure throws. */
class SubsonicSyncServer(
    /** Works out a built-in playlist (`StockSource`), given what a kid may have. */
    private val stockSongs: suspend (Stock, Set<String>?) -> List<Song> = { _, _ -> throw IOException("no built-in playlists") },
    private val api: () -> SubsonicApi,
) : SyncServer {
    private inline fun <T> notFoundAsGone(what: String, block: () -> T): T = try {
        block()
    } catch (e: SubsonicException) {
        if (e.code == 70) throw GoneException("$what not found") else throw e
    }

    override suspend fun playlistListing(): List<PlaylistInfo> =
        api().getPlaylists().ok().playlists?.playlist.orEmpty()
            .map { PlaylistInfo(it.id, it.name, it.changed, it.songCount, it.coverArt) }

    override suspend fun playlist(id: String): PlaylistFetch = notFoundAsGone("playlist $id") {
        val p = api().getPlaylist(id).ok().playlist ?: throw SubsonicException(0, "no playlist in response")
        PlaylistFetch(p.entry.map { it.toServerTrack() }, p.songCount, p.changed, p.name)
    }

    override suspend fun album(id: String): List<ServerTrack> = notFoundAsGone("album $id") {
        val a = api().getAlbum(id).ok().album ?: throw SubsonicException(0, "no album in response")
        // The album's own count must match, same as playlists.
        if (a.songCount != a.song.size) throw SubsonicException(0, "album response incomplete")
        a.song.map { it.toServerTrack() }
    }

    override suspend fun starredSongs(): List<ServerTrack> {
        val s = api().getStarred2().ok().starred2 ?: throw SubsonicException(0, "no starred list in response")
        return s.song.map { it.toServerTrack() }
    }

    override suspend fun stock(key: String, allowed: Set<String>?): List<ServerTrack> =
        stockSongs(Stock.of(key) ?: throw IOException("unknown built-in playlist $key"), allowed).map { it.toServerTrack() }
}

/** [owner]'s sources and claims (a `Profile`'s id), over the files of their server's [pool]. */
class RoomSyncStore(private val dao: OfflineDao, private val owner: String, private val pool: String) : SyncStore {
    override suspend fun sources() = dao.sources(owner)
    override suspend fun updateSource(source: OfflineSource) {
        // The user may have switched Download off while the fetch ran: never resurrect it.
        if (dao.source(owner, source.id) != null) dao.upsertSource(source)
    }
    override suspend fun removeSource(id: String) = dao.deleteSource(owner, id)
    override suspend fun claimsFor(sourceId: String) = dao.claimsFor(owner, sourceId).toSet()
    override suspend fun applyClaims(sourceId: String, add: Set<String>, remove: Set<String>) = dao.applyClaims(owner, pool, sourceId, add, remove)
    override suspend fun claimedTrackIds() = dao.claimedTrackIds(pool).toSet()
    override suspend fun downloads() = dao.downloads(pool)
    override suspend fun upsertDownloads(rows: List<Download>) {
        // Keep the state of rows that already exist unless they're being re-queued.
        dao.upsertDownloads(rows.map { if (it.pool == pool) it else it.copy(pool = pool) })
    }
    override suspend fun deleteDownload(trackId: String) = dao.deleteDownload(pool, trackId)
    override suspend fun retryFailed() = dao.retryFailed(pool)
}
