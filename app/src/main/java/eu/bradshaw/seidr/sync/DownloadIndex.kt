package eu.bradshaw.seidr.sync

import eu.bradshaw.seidr.data.db.Download
import eu.bradshaw.seidr.data.db.DownloadState
import eu.bradshaw.seidr.data.db.OfflineDao
import eu.bradshaw.seidr.data.db.OfflineSource
import eu.bradshaw.seidr.data.db.OwnerUsage
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.data.db.SourceUsage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import java.io.File

/**
 * Live view of the download table for the UI, plus a lock-free lookup of
 * finished files for the player's data source (which runs on a loader thread).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DownloadIndex(dao: OfflineDao, private val active: StateFlow<Profile?>, scope: CoroutineScope) {
    /** Each server's files on the device, by pool then track. */
    @Volatile private var doneFiles: Map<String, Map<String, File>> = emptyMap()

    /**
     * Every file of the account in use's server, whoever downloaded it: it plays
     * from disk either way. [mine] is the part of it they asked for.
     */
    val all: StateFlow<Map<String, Download>> = dao.downloadsFlow()
        .onEach { rows ->
            // Any row with a path: a done one, or one being re-downloaded, whose
            // previous version plays until the new one is in.
            doneFiles = rows.filter { it.path != null }.groupBy { it.pool }
                .mapValues { (_, l) -> l.associate { it.trackId to File(it.path!!) } }
        }
        .combine(active) { rows, p -> if (p == null) emptyMap() else rows.filter { it.pool == p.pool }.associateBy { it.trackId } }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private fun <T> perOwner(none: T, flow: (Profile) -> Flow<T>): Flow<T> =
        active.distinctUntilChangedBy { it?.id }.flatMapLatest { p -> if (p == null) flowOf(none) else flow(p) }

    /** The account in use's own downloads. */
    val mine: StateFlow<Map<String, Download>> = perOwner(emptySet()) { p -> dao.claimedByFlow(p.id).map { it.toSet() } }
        .combine(all) { ids, rows -> rows.filterKeys { it in ids } }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** What each account's finished downloads take up (shared files count for everyone who wants them). */
    val byOwner: Flow<List<OwnerUsage>> = dao.ownerUsageFlow()

    /**
     * Their downloads under way, as one batch: from the first queued until the
     * queue empties, including those finished meanwhile. Null when idle.
     */
    val batch: StateFlow<DownloadBatch?> = mine
        .map(BatchTracker()::update)
        .stateIn(scope, SharingStarted.Eagerly, null)

    val sources: StateFlow<Map<String, OfflineSource>> = perOwner(emptyList()) { dao.sourcesFlow(it.id) }
        .map { list -> list.associateBy { it.id } }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Per-source track counts and bytes on disk, for Download toggles and the Downloads screen. */
    val usage: StateFlow<Map<String, SourceUsage>> = perOwner(emptyList()) { dao.usageFlow(it.id) }
        .map { list -> list.associateBy { it.sourceId } }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** The finished local file for a track, if it is on the phone. */
    fun localFile(trackId: String): File? = doneFiles[active.value?.pool]?.get(trackId)?.takeIf { it.isFile }

    fun isDownloaded(trackId: String) = doneFiles[active.value?.pool]?.containsKey(trackId) == true
}

/** [left] still to come; [fraction] of the batch's bytes on the phone. */
data class DownloadBatch(val left: Int, val fraction: Float)

/**
 * Remembers which tracks belong to the batch running now, so the progress
 * covers it all rather than restarting with each file. Pure; one per flow.
 */
internal class BatchTracker {
    private val members = mutableSetOf<String>()

    fun update(rows: Map<String, Download>): DownloadBatch? {
        val pending = rows.values.filter { it.state == DownloadState.QUEUED || it.state == DownloadState.DOWNLOADING }
        if (pending.isEmpty()) { members.clear(); return null }
        pending.mapTo(members) { it.trackId }
        // Gone (unclaimed) or failed: no longer part of it.
        members.retainAll { id -> rows[id]?.state.let { it != null && it != DownloadState.FAILED } }
        var total = 0L
        var have = 0L
        for (id in members) {
            val d = rows.getValue(id)
            val size = d.size.coerceAtLeast(0)
            total += size
            have += when (d.state) {
                DownloadState.DONE -> size
                DownloadState.DOWNLOADING -> d.bytesDone.coerceIn(0, size)
                else -> 0
            }
        }
        val fraction = if (total > 0) have.toFloat() / total else (members.size - pending.size).toFloat() / members.size
        return DownloadBatch(pending.size, fraction.coerceIn(0f, 1f))
    }
}
