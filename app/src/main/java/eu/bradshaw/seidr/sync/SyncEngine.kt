package eu.bradshaw.seidr.sync

import eu.bradshaw.seidr.data.db.Download
import eu.bradshaw.seidr.data.db.DownloadState
import eu.bradshaw.seidr.data.db.OfflineSource
import eu.bradshaw.seidr.data.db.SourceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A playlist as seen in the cheap `getPlaylists` listing. */
data class PlaylistInfo(val id: String, val name: String, val changed: String?, val songCount: Int, val coverArt: String? = null)

/** A full playlist fetch: the track list plus the count the server claims it has. */
data class PlaylistFetch(val tracks: List<ServerTrack>, val songCount: Int, val changed: String?, val name: String)

/** Thrown by [SyncServer] when the server says the item doesn't exist (Subsonic error 70). */
class GoneException(message: String) : Exception(message)

/**
 * The server calls the engine makes. Implementations must throw on any
 * network or server error and must never return cached data: the engine treats
 * a returned value as the server's complete, current truth.
 */
interface SyncServer {
    suspend fun playlistListing(): List<PlaylistInfo>
    /** Throws [GoneException] if the playlist doesn't exist. */
    suspend fun playlist(id: String): PlaylistFetch
    /** Throws [GoneException] if the album doesn't exist. */
    suspend fun album(id: String): List<ServerTrack>
    /** Every starred (loved) song. */
    suspend fun starredSongs(): List<ServerTrack>
    /** The songs of the built-in playlist [key] (`Stock`), of [allowed] alone in kid mode. */
    suspend fun stock(key: String, allowed: Set<String>?): List<ServerTrack>
}

/**
 * Storage the engine reads and writes (Room in the app, in-memory in tests).
 * Sources and claims are one person's; files are shared with everyone else on
 * the server, so [claimedTrackIds] is what anyone wants.
 */
interface SyncStore {
    suspend fun sources(): List<OfflineSource>
    suspend fun updateSource(source: OfflineSource)
    /** Deletes the source and, with it, all of its claims. */
    suspend fun removeSource(id: String)
    suspend fun claimsFor(sourceId: String): Set<String>
    suspend fun applyClaims(sourceId: String, add: Set<String>, remove: Set<String>)
    /** Claimed by anyone, not just this store's person: files outside it are deleted. */
    suspend fun claimedTrackIds(): Set<String>
    suspend fun downloads(): List<Download>
    suspend fun upsertDownloads(rows: List<Download>)
    suspend fun deleteDownload(trackId: String)
    suspend fun retryFailed()
}

/**
 * Kid mode: the only tracks any source may claim. [key] tells one gate from
 * the next, so a pass after a change refetches every source in full.
 */
class TrackGate(val allowed: Set<String>, val key: Any = allowed)

/** Removes a track's files from disk (the finished file and any partial). */
fun interface FileDeleter {
    fun delete(trackId: String, path: String?)
}

data class SyncReport(
    val ok: List<String> = emptyList(),
    val unchanged: List<String> = emptyList(),
    val failed: Map<String, String> = emptyMap(),
    val gone: List<String> = emptyList(),
    val queued: Int = 0,
    val redownload: Int = 0,
    val deleted: List<String> = emptyList(),
    val deferred: List<String> = emptyList(),
    /** Songs that would have gone, but it's to be asked first ([DeletionRules]). */
    val held: Int = 0,
) {
    val needsDownloads get() = queued > 0 || redownload > 0
}

/**
 * Runs sync passes: fetch each enabled offline source, update its claims, then
 * delete files nothing claims and queue files that are missing.
 *
 * Safety: claims are only ever removed after a complete, validated fetch (see
 * [SyncPlanner.isTrustworthy]). Any error leaves that source's claims, and so
 * its files, exactly as they were. Deletion happens only in the file pass, and
 * only for files with zero claims. And no pass takes most of somebody's downloads
 * without their say ([DeletionRules]).
 *
 * One engine per account. They share [lock], as they share files: claims and
 * the file pass that follows from them are never interleaved.
 *
 * @param protectedIds track ids that must not be deleted right now (the playing track)
 * @param now clock, injectable for tests
 */
class SyncEngine(
    private val server: SyncServer,
    private val store: SyncStore,
    private val files: FileDeleter,
    private val protectedIds: () -> Set<String> = { emptySet() },
    private val now: () -> Long = System::currentTimeMillis,
    /**
     * Kid mode's allowed tracks, fresh for each pass; null when anything goes.
     * Throws when they can't be fetched, and the pass then changes nothing.
     */
    private val gate: suspend () -> TrackGate? = { null },
    /** What [DeletionRules] goes by. Without it nothing is remembered, so what it would ask about just stays. */
    private val losses: Losses? = null,
    /** Once the lists are here, and before what's gone from them is judged ([Taken.settled]). */
    private val beforeJudging: suspend () -> Unit = {},
    /** Held for a whole pass, and by the downloader while it commits a file, so they never race. */
    val lock: Mutex = Mutex(),
) {
    /** The gate the last clean pass applied in full. */
    private var lastGateKey: Any? = null

    /** This pass's gate. An empty one is asked for twice before it takes anything away: one listing without the list looks just the same. */
    private suspend fun askGate(): TrackGate? {
        val first = gate() ?: return null
        if (first.allowed.isNotEmpty() || store.sources().all { store.claimsFor(it.id).isEmpty() }) return first
        val second = gate() ?: throw IllegalStateException("not a kid's login any more")
        return second.takeIf { it.allowed.isEmpty() } ?: throw IllegalStateException("the approved list came back empty, then not")
    }

    private sealed interface Outcome {
        data class Complete(val tracks: List<ServerTrack>, val updated: OfflineSource) : Outcome
        data object Unchanged : Outcome
        data object Gone : Outcome
        data class Failed(val reason: String) : Outcome
    }

    /**
     * One full pass.
     * @param force source ids to fetch in full even if their timestamp is unchanged
     */
    suspend fun sync(force: Set<String> = emptySet()): SyncReport = lock.withLock {
        val sources = store.sources().filter { it.enabled }
        val gate = try {
            askGate()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = "kids' lists unavailable: ${e.message ?: e.javaClass.simpleName}"
            return@withLock SyncReport(failed = sources.associate { it.id to reason })
        }
        // A new gate can let in tracks of sources whose timestamps haven't moved.
        val forceAll = gate != null && gate.key != lastGateKey
        val ok = mutableListOf<String>()
        val unchanged = mutableListOf<String>()
        val failed = mutableMapOf<String, String>()
        val gone = mutableListOf<String>()
        val known = mutableMapOf<String, ServerTrack>()
        val fetched = mutableListOf<OfflineSource>()
        val lists = mutableMapOf<String, List<String>>()
        // What this pass would change, once it's been judged as a whole.
        val wanted = mutableListOf<DeletionRules.Wanted>()
        // A list that's asked about is fetched whole each time, though its own time hasn't moved: songs can leave the
        // server's library without that, and taken as unchanged it would withdraw the question.
        val asked = losses?.held()?.songs.orEmpty()

        // One cheap call gives every playlist's change timestamp.
        var listingError: String? = null
        val listing: Map<String, PlaylistInfo>? = if (sources.any { it.type == SourceType.PLAYLIST }) {
            try {
                server.playlistListing().associateBy { it.id }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                listingError = e.message ?: e.javaClass.simpleName
                null
            }
        } else emptyMap()

        for (stored in sources) {
            // The playlist's picture, kept for offline (see Companions), follows the listing.
            val listedCover = if (stored.type == SourceType.PLAYLIST) listing?.get(stored.serverId)?.coverArt else null
            val source = if (listedCover != null && listedCover != stored.coverArt) {
                stored.copy(coverArt = listedCover).also { store.updateSource(it) }
            } else stored
            val outcome = try {
                when (source.type) {
                    SourceType.PLAYLIST ->
                        if (listing == null) Outcome.Failed("playlist listing failed: $listingError")
                        else fetchPlaylist(source, listing, forceAll || source.id in force || (asked.isNotEmpty() && store.claimsFor(source.id).any { it in asked }))
                    SourceType.ALBUM -> fetchAlbum(source)
                    SourceType.STARRED -> fetchStarred(source)
                    SourceType.STOCK -> fetchStock(source, gate)
                    else -> Outcome.Failed("unknown source type ${source.type}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Outcome.Failed(e.message ?: e.javaClass.simpleName)
            }

            when (outcome) {
                is Outcome.Failed -> failed[source.id] = outcome.reason
                Outcome.Unchanged -> unchanged += source.id
                Outcome.Gone -> {
                    // Confirmed deleted on the server.
                    wanted += DeletionRules.Wanted.Gone(source.id)
                }
                is Outcome.Complete -> {
                    val tracks = if (gate == null) outcome.tracks else outcome.tracks.filter { it.id in gate.allowed }
                    lists[source.id] = tracks.map { it.id }
                    tracks.associateByTo(known) { it.id }
                    fetched += outcome.updated
                    ok += source.id
                }
            }
        }

        if (wanted.isNotEmpty() || lists.isNotEmpty()) beforeJudging()
        val all = store.sources()
        val claims = all.associate { it.id to store.claimsFor(it.id) }
        // Against the claims as they are by now: one switched off and on again while the rest were fetched has none left.
        for ((id, songs) in lists) claims[id]?.let { had ->
            val diff = SyncPlanner.diffClaims(songs, had)
            wanted += DeletionRules.Wanted.Change(id, diff.add, diff.remove)
        }
        if (gate != null) {
            // Whatever the gate no longer allows loses its claims, fetched this pass or not.
            val settled = wanted.mapTo(HashSet()) { it.source }
            for (s in all) if (s.id !in settled) {
                val drop = claims.getValue(s.id).filterNot { it in gate.allowed }.toSet()
                if (drop.isNotEmpty()) wanted += DeletionRules.Wanted.Change(s.id, emptySet(), drop)
            }
        }
        val at = now()
        val byHand = all.associate { it.id to losses?.byHand(it.id, at).orEmpty() }
        val before = losses?.held()
        val verdict = DeletionRules.judge(wanted, DeletionRules.Theirs(
            claims = claims, names = all.associate { it.id to it.name },
            here = store.downloads().filter { it.path != null }.mapTo(HashSet()) { it.trackId },
            byHand = byHand, lately = losses?.lostSince(at - DeletionRules.DAY_MS).orEmpty(), held = before,
            // A kid's or the guest's: nobody to ask.
            failed = failed.keys, nobodyToAsk = gate != null, now = at,
        ))
        if (verdict.held != before) losses?.setHeld(verdict.held)
        // First: gone and not counted is worse than counted and still here.
        if (verdict.lost.isNotEmpty()) losses?.noteLost(verdict.lost, at)
        for (id in verdict.gone) {
            // The source and its claims.
            store.removeSource(id)
            gone += id
        }
        for (c in verdict.changes) {
            if (c.add.isNotEmpty() || c.remove.isNotEmpty()) store.applyClaims(c.source, c.add, c.remove)
            if (!byHand[c.source].isNullOrEmpty()) losses?.byHandDone(c.source, c.remove, at, seen = c.source in lists)
        }
        // What was kept back is to be fetched again, not to look up to date.
        fetched.removeAll { it.id in verdict.waiting }

        if (gate != null) {
            // Not even the one before if it's incomplete: this one's losses are gone, so going back to it means fetching again.
            if (failed.isEmpty() && verdict.waiting.isEmpty()) lastGateKey = gate.key else if (forceAll) lastGateKey = null
        } else lastGateKey = null

        // A full pass is a good moment to give failed downloads another go.
        store.retryFailed()
        val report = filePass(known).copy(ok = ok, unchanged = unchanged, failed = failed, gone = gone,
            held = if (verdict.waiting.isEmpty()) 0 else verdict.held?.songs?.size ?: 0)
        // Only now: a pass cut short before its downloads were queued has to fetch these again, or they'd look up to date.
        fetched.forEach { store.updateSource(it) }
        report
    }

    /**
     * Deletes zero-claim files without fetching anything. Run when the playing
     * track changes, so a track removed while playing goes once it's finished.
     */
    suspend fun sweep(): SyncReport = lock.withLock { filePass(emptyMap()) }

    private suspend fun filePass(known: Map<String, ServerTrack>): SyncReport {
        val rows = store.downloads()
        val plan = SyncPlanner.planFiles(
            claimed = store.claimedTrackIds(),
            files = rows.map { LocalFile(it.trackId, it.state == DownloadState.DONE, it.size, it.suffix) },
            known = known,
            protected = protectedIds(),
        )
        val rowsById = rows.associateBy { it.trackId }
        for (id in plan.delete) {
            files.delete(id, rowsById[id]?.path)
            store.deleteDownload(id)
        }
        // A re-download keeps the old file, which plays on until the new one
        // replaces it (DownloadWorker): a re-tag mustn't leave a downloaded song
        // streaming, or unplayable offline, until the next Wi-Fi.
        val queueRows = plan.queue.map { it.toQueuedRow() } +
            plan.redownload.map { it.toQueuedRow().copy(path = rowsById[it.id]?.path) }
        // Kept files take the server's latest metadata, so their cover art follows
        // the server's (Navidrome's cover ids change whenever the album does).
        val requeued = queueRows.mapTo(HashSet()) { it.trackId }
        val refreshed = rows.mapNotNull { row ->
            val t = known[row.trackId]
            if (t == null || row.state != DownloadState.DONE || row.trackId in requeued || row.trackId in plan.delete) null
            else row.withMetadata(t).takeIf { it != row }
        }
        if (queueRows.isNotEmpty() || refreshed.isNotEmpty()) store.upsertDownloads(queueRows + refreshed)
        return SyncReport(
            queued = plan.queue.size,
            redownload = plan.redownload.size,
            deleted = plan.delete,
            deferred = plan.deferred,
        )
    }

    private suspend fun fetchPlaylist(source: OfflineSource, listing: Map<String, PlaylistInfo>, force: Boolean): Outcome {
        val info = listing[source.serverId]
        if (info == null) {
            // Missing from the listing. Only a direct "not found" confirms deletion;
            // anything else (it loads fine, or errors) leaves everything alone.
            return try {
                server.playlist(source.serverId)
                Outcome.Failed("playlist missing from listing but still loads")
            } catch (e: GoneException) {
                Outcome.Gone
            }
        }
        // One in the future means the clock was wrong then: it says nothing about how old it is.
        val stale = now() - source.lastFullFetch !in 0..FULL_RECHECK_MS
        if (!force && !stale && info.changed != null && info.changed == source.changed) return Outcome.Unchanged

        val fetch = try {
            server.playlist(source.serverId)
        } catch (e: GoneException) {
            // It's in the listing, so a not-found here is an inconsistency, not a deletion.
            return Outcome.Failed("playlist listed but not found")
        }
        val claims = store.claimsFor(source.id).size
        // An empty playlist is confirmed by the listing independently saying 0.
        val trusted = SyncPlanner.isTrustworthy(
            fetched = fetch.tracks.size,
            reportedCount = fetch.songCount,
            currentClaims = claims,
            emptyConfirmed = info.songCount == 0 && fetch.songCount == 0,
        )
        if (!trusted) return Outcome.Failed("incomplete playlist response (${fetch.tracks.size} of ${fetch.songCount}, listing ${info.songCount})")
        // Empty with nothing to lose is let through. If the listing says otherwise, or is of another moment, the
        // next pass asks again, rather than in a day.
        val odd = fetch.tracks.isEmpty() && (info.songCount != 0 || fetch.changed != info.changed)
        return Outcome.Complete(
            fetch.tracks,
            source.copy(changed = (fetch.changed ?: info.changed).takeIf { !odd }, name = fetch.name, lastFullFetch = now()),
        )
    }

    private suspend fun fetchAlbum(source: OfflineSource): Outcome {
        val tracks = try {
            server.album(source.serverId)
        } catch (e: GoneException) {
            // Ask twice: album ids are stable, and a one-off glitch must not wipe an album.
            try {
                server.album(source.serverId)
                return Outcome.Failed("album not-found was not repeatable")
            } catch (e2: GoneException) {
                return Outcome.Gone
            }
        }
        // An album with no songs isn't a real state on the server: never trust it.
        if (!SyncPlanner.isTrustworthy(tracks.size, null, store.claimsFor(source.id).size, emptyConfirmed = false) || tracks.isEmpty()) {
            return Outcome.Failed("album returned no songs")
        }
        return Outcome.Complete(tracks, source.copy(lastFullFetch = now()))
    }

    private suspend fun fetchStarred(source: OfflineSource): Outcome {
        val tracks = server.starredSongs()
        val claims = store.claimsFor(source.id).size
        var confirmed = false
        if (tracks.isEmpty() && claims > 0) {
            // Unloving everything is possible but rare: require a second empty answer.
            confirmed = server.starredSongs().isEmpty()
        }
        if (!SyncPlanner.isTrustworthy(tracks.size, null, claims, confirmed)) {
            return Outcome.Failed("loved list came back empty")
        }
        return Outcome.Complete(tracks, source.copy(lastFullFetch = now()))
    }

    /**
     * A built-in playlist worked out from plays. An empty one never takes anything away: a server that
     * has lost its play counts looks just like someone who hasn't listened for a while, and nobody
     * asked for their downloads to go. It changes by songs replacing others.
     */
    private suspend fun fetchStock(source: OfflineSource, gate: TrackGate?): Outcome {
        val tracks = server.stock(source.serverId, gate?.allowed)
        if (tracks.isEmpty() && store.claimsFor(source.id).isNotEmpty()) return Outcome.Unchanged
        return Outcome.Complete(tracks, source.copy(lastFullFetch = now()))
    }

    companion object {
        /** Timestamps don't move on re-tags, so re-fetch everything at least this often. */
        const val FULL_RECHECK_MS = 24L * 60 * 60 * 1000
    }
}

fun ServerTrack.toQueuedRow() = Download(
    trackId = id, state = DownloadState.QUEUED, size = size, suffix = suffix,
    title = title, artist = artist, album = album, albumId = albumId, artistId = artistId,
    coverArt = coverArt, duration = duration,
)

private fun Download.withMetadata(t: ServerTrack) = copy(
    title = t.title, artist = t.artist, album = t.album, albumId = t.albumId,
    artistId = t.artistId, coverArt = t.coverArt, duration = t.duration,
)
