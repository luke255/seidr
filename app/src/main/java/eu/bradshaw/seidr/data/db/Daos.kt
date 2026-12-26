package eu.bradshaw.seidr.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class SourceUsage(val sourceId: String, val tracks: Int, val bytes: Long, val done: Int)

/** What a person's downloads take up, files others want too included. */
data class OwnerUsage(val owner: String, val tracks: Int, val bytes: Long)

/**
 * Sources, claims, edits and scrobbles are each one person's (`owner`, a
 * `Profile`'s id); files are their server's (`pool`), whoever wants them.
 */
@Dao
interface OfflineDao {
    @Query("SELECT * FROM offline_source WHERE owner = :owner") suspend fun sources(owner: String): List<OfflineSource>
    @Query("SELECT * FROM offline_source") suspend fun allSources(): List<OfflineSource>
    @Query("SELECT * FROM offline_source WHERE owner = :owner") fun sourcesFlow(owner: String): Flow<List<OfflineSource>>
    @Query("SELECT * FROM offline_source WHERE owner = :owner AND id = :id") suspend fun source(owner: String, id: String): OfflineSource?
    @Upsert suspend fun upsertSource(source: OfflineSource)
    @Query("DELETE FROM offline_source WHERE owner = :owner AND id = :id") suspend fun deleteSourceRow(owner: String, id: String)
    @Query("DELETE FROM claim WHERE owner = :owner AND sourceId = :id") suspend fun deleteClaimsOf(owner: String, id: String)

    /** Removes a source and all its claims (explicitly, not relying on FK cascade). */
    @Transaction
    suspend fun deleteSource(owner: String, id: String) {
        deleteClaimsOf(owner, id)
        deleteSourceRow(owner, id)
    }

    @Query("SELECT trackId FROM claim WHERE owner = :owner AND sourceId = :sourceId") suspend fun claimsFor(owner: String, sourceId: String): List<String>
    /** Everything anyone on this server wants, whether or not they're signed in now: the only list files may be deleted by. */
    @Query("SELECT DISTINCT trackId FROM claim WHERE pool = :pool") suspend fun claimedTrackIds(pool: String): List<String>
    @Query("SELECT DISTINCT trackId FROM claim WHERE owner = :owner") suspend fun claimedBy(owner: String): List<String>
    @Query("SELECT DISTINCT trackId FROM claim WHERE owner = :owner") fun claimedByFlow(owner: String): Flow<List<String>>
    /** Who wants this track. */
    @Query("SELECT DISTINCT owner FROM claim WHERE pool = :pool AND trackId = :trackId") suspend fun claimants(pool: String, trackId: String): List<String>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertClaims(claims: List<Claim>)
    @Query("DELETE FROM claim WHERE owner = :owner AND sourceId = :sourceId AND trackId IN (:trackIds)")
    suspend fun deleteClaims(owner: String, sourceId: String, trackIds: List<String>)

    @Transaction
    suspend fun applyClaims(owner: String, pool: String, sourceId: String, add: Collection<String>, remove: Collection<String>) {
        // Switched off while the fetch ran: no claims without a source (and the foreign key would refuse them).
        if (source(owner, sourceId) == null) return
        if (add.isNotEmpty()) insertClaims(add.map { Claim(it, sourceId, owner, pool) })
        // SQLite caps bound parameters, so chunk big playlists.
        remove.chunked(500).forEach { deleteClaims(owner, sourceId, it) }
    }

    @Query("SELECT * FROM download WHERE pool = :pool") suspend fun downloads(pool: String): List<Download>
    @Query("SELECT * FROM download") suspend fun allDownloads(): List<Download>
    @Query("SELECT * FROM download") fun downloadsFlow(): Flow<List<Download>>
    @Query("SELECT * FROM download WHERE pool = :pool AND trackId = :id") suspend fun download(pool: String, id: String): Download?
    @Query("SELECT * FROM download WHERE state IN ('queued','downloading','failed') ORDER BY updatedAt")
    suspend fun pendingDownloads(): List<Download>
    @Upsert suspend fun upsertDownload(d: Download)
    @Upsert suspend fun upsertDownloads(d: List<Download>)
    @Query("DELETE FROM download WHERE pool = :pool AND trackId = :id") suspend fun deleteDownload(pool: String, id: String)
    @Query("UPDATE download SET state = 'queued', error = NULL WHERE state = 'failed' AND pool = :pool") suspend fun retryFailed(pool: String)
    @Query("UPDATE download SET state = 'queued', error = NULL WHERE state = 'failed'") suspend fun retryAllFailed()
    @Query("UPDATE download SET state = 'queued' WHERE state = 'downloading'") suspend fun resetInterrupted()
    @Query("UPDATE download SET state = :state, error = :error, updatedAt = :now WHERE pool = :pool AND trackId = :id")
    suspend fun setState(pool: String, id: String, state: String, error: String? = null, now: Long = System.currentTimeMillis())
    @Query("UPDATE download SET bytesDone = :bytes WHERE pool = :pool AND trackId = :id") suspend fun setProgress(pool: String, id: String, bytes: Long)

    @Query("""
        SELECT c.sourceId AS sourceId, COUNT(*) AS tracks,
               COALESCE(SUM(CASE WHEN d.state = 'done' THEN d.size ELSE 0 END), 0) AS bytes,
               COALESCE(SUM(CASE WHEN d.state = 'done' THEN 1 ELSE 0 END), 0) AS done
        FROM claim c LEFT JOIN download d ON d.pool = c.pool AND d.trackId = c.trackId
        WHERE c.owner = :owner
        GROUP BY c.sourceId
    """)
    fun usageFlow(owner: String): Flow<List<SourceUsage>>

    /** Finished files per person, for telling whose the space is. */
    @Query("""
        SELECT c.owner AS owner, COUNT(*) AS tracks, COALESCE(SUM(d.size), 0) AS bytes
        FROM (SELECT DISTINCT owner, pool, trackId FROM claim) c
        JOIN download d ON d.pool = c.pool AND d.trackId = c.trackId
        WHERE d.state = 'done'
        GROUP BY c.owner
    """)
    fun ownerUsageFlow(): Flow<List<OwnerUsage>>

    @Query("SELECT DISTINCT owner FROM offline_source") suspend fun owners(): List<String>

    /** Forgets everything [owner] asked for; their files go in the next file pass, unless someone else wants them. */
    @Transaction
    suspend fun deleteOwner(owner: String) {
        deleteAllClaims(owner)
        deleteAllSources(owner)
    }
    @Query("DELETE FROM claim WHERE owner = :owner") suspend fun deleteAllClaims(owner: String)
    @Query("DELETE FROM offline_source WHERE owner = :owner") suspend fun deleteAllSources(owner: String)

    /** Rows nobody owned (signed out when accounts came in) become [owner]'s, in [pool]. */
    @Transaction
    suspend fun adopt(owner: String) {
        val mine = sources(owner).mapTo(HashSet()) { it.id }
        val sources = sources("")
        if (sources.isEmpty()) return
        for (s in sources) {
            if (s.id !in mine) upsertSource(s.copy(owner = owner))
            insertClaims(claimsFor("", s.id).map { Claim(it, s.id, owner, s.pool) })
        }
        deleteOwner("")
    }

    @Insert suspend fun insertEdit(edit: PendingEdit)
    @Query("SELECT * FROM pending_edit WHERE owner = :owner ORDER BY id") suspend fun edits(owner: String): List<PendingEdit>
    @Query("SELECT COUNT(*) FROM pending_edit WHERE owner = :owner") fun editCount(owner: String): Flow<Int>
    @Query("UPDATE pending_edit SET before = :before WHERE id = :id") suspend fun noteEdit(id: Long, before: Int)
    @Query("DELETE FROM pending_edit WHERE id = :id") suspend fun deleteEdit(id: Long)
    @Query("DELETE FROM pending_edit WHERE owner = :owner") suspend fun deleteEdits(owner: String)

    @Insert suspend fun insertScrobble(s: PendingScrobble)
    @Query("SELECT * FROM pending_scrobble WHERE owner = :owner ORDER BY time") suspend fun scrobbles(owner: String): List<PendingScrobble>
    @Query("DELETE FROM pending_scrobble WHERE id = :id") suspend fun deleteScrobble(id: Long)
    @Query("DELETE FROM pending_scrobble WHERE owner = :owner") suspend fun deleteScrobbles(owner: String)
}

/** Playlist history, each version its owner's: newest first is highest id first. */
@Dao
interface HistoryDao {
    @Insert suspend fun insert(version: PlaylistVersion): Long
    @Query("SELECT * FROM playlist_version WHERE owner = :owner AND playlistId = :playlistId ORDER BY id DESC LIMIT 1")
    suspend fun newest(owner: String, playlistId: String): PlaylistVersion?
    @Query("SELECT * FROM playlist_version WHERE owner = :owner AND playlistId = :playlistId ORDER BY id DESC")
    fun versions(owner: String, playlistId: String): Flow<List<PlaylistVersion>>
    @Query("SELECT DISTINCT playlistId FROM playlist_version WHERE owner = :owner") suspend fun playlistIds(owner: String): List<String>
    @Query("SELECT * FROM playlist_version WHERE owner = :owner AND deletedAt IS NOT NULL ORDER BY deletedAt DESC")
    fun deleted(owner: String): Flow<List<PlaylistVersion>>
    @Query("UPDATE playlist_version SET deletedAt = :at WHERE id = :versionId") suspend fun setDeleted(versionId: Long, at: Long?)
    @Query(
        "DELETE FROM playlist_version WHERE owner = :owner AND playlistId = :playlistId AND id NOT IN " +
            "(SELECT id FROM playlist_version WHERE owner = :owner AND playlistId = :playlistId ORDER BY id DESC LIMIT :keep)"
    )
    suspend fun keepNewest(owner: String, playlistId: String, keep: Int)
    /** Versions older than [before], except each playlist's newest (what it's compared against). */
    @Query("DELETE FROM playlist_version WHERE savedAt < :before AND id NOT IN (SELECT MAX(id) FROM playlist_version GROUP BY owner, playlistId)")
    suspend fun dropOlderThan(before: Long)
    @Query(
        "DELETE FROM playlist_version WHERE owner = :owner AND playlistId IN " +
            "(SELECT playlistId FROM playlist_version WHERE owner = :owner AND deletedAt < :before)"
    )
    suspend fun dropDeletedBefore(owner: String, before: Long)
    @Query("DELETE FROM playlist_version WHERE owner = :owner") suspend fun clear(owner: String)
    /** A deleted playlist came back as [to]: its history goes with it. */
    @Query("UPDATE playlist_version SET playlistId = :to, deletedAt = NULL WHERE owner = :owner AND playlistId = :from")
    suspend fun move(owner: String, from: String, to: String)
}
