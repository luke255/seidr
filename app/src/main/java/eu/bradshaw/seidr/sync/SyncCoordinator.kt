package eu.bradshaw.seidr.sync

import android.content.Context
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.data.Settings
import eu.bradshaw.seidr.data.db.OfflineDao
import eu.bradshaw.seidr.data.db.OfflineSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

data class SyncStatus(
    val running: Boolean = false,
    val lastRunAt: Long = 0,
    val lastReport: SyncReport? = null,
)

/**
 * Decides when sync runs and wires its results to the download worker. All
 * triggers (app start, foreground, opening a playlist, after edits, periodic
 * work, reconnect) funnel through [request] or [runNow], which sync the
 * account in use. The periodic work also does everyone else's ([runOthers]).
 */
class SyncCoordinator(
    private val context: Context,
    private val logins: Logins,
    private val losses: LossStore,
    private val dao: OfflineDao,
    private val companions: Companions,
    private val settings: Settings,
    private val scope: CoroutineScope,
    private val beforeSync: suspend () -> Unit,
    private val afterSync: suspend () -> Unit = {},
    /** What else each of the others is due once a pass ([runOthers]). */
    private val afterOther: suspend (Profile) -> Unit = {},
) {
    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val runLock = Mutex()
    private val work get() = WorkManager.getInstance(context)

    /** Fire-and-forget sync. Forced sources are fetched in full even if unchanged. */
    fun request(force: Set<String> = emptySet()) {
        scope.launch { runNow(force) }
    }

    suspend fun runNow(force: Set<String> = emptySet()): SyncReport? = runLock.withLock {
        val me = settings.active.value ?: return null
        _status.value = _status.value.copy(running = true)
        try {
            // Signing out does this at once; this is for when it was cut short.
            logins.letGo()
            // Replay offline playlist edits first so the mirror reflects them.
            runCatching { logins.catchUp(me); beforeSync() }.onFailure { Log.w("Sync", "pending replay failed: $it") }
            val was = losses.load(me.id)
            val report = logins.engine(me).sync(force)
            tell(me, was)
            Log.i("Sync", "pass: ok=${report.ok.size} unchanged=${report.unchanged.size} failed=${report.failed} " +
                "gone=${report.gone} queued=${report.queued} redl=${report.redownload} deleted=${report.deleted.size} deferred=${report.deferred} held=${report.held}")
            // The download run also catches up on downloads' covers and lyrics.
            val reached = report.ok.isNotEmpty() || report.unchanged.isNotEmpty()
            if (downloadable() || (reached && companions.missing())) enqueueDownloads()
            if (report.failed.isNotEmpty()) enqueueRetryOnReconnect()
            _status.value = SyncStatus(false, System.currentTimeMillis(), report)
            scope.launch { runCatching { afterSync() }.onFailure { Log.w("Sync", "after-sync failed: $it") } }
            report
        } catch (e: Exception) {
            Log.w("Sync", "pass crashed: $e")
            _status.value = _status.value.copy(running = false)
            null
        }
    }

    /** Anything queued that someone signed in here wants. */
    private suspend fun downloadable(): Boolean =
        dao.pendingDownloads().any { logins.oneOf(dao.claimants(it.pool, it.trackId)) != null }

    /** What the last pass would have deleted is asked about on screen, or here while there's nobody looking. Once for each question. */
    private suspend fun tell(me: Profile, was: DeletionRules.Held?) {
        val held = losses.load(me.id)?.takeIf { it.answer == null && !me.config.isKid } ?: return Notifications.clearDeleteAsk(context)
        val asked = was != null && was.answer == null && was.songs.containsAll(held.songs)
        val looking = withContext(Dispatchers.Main) { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        if (!asked && !looking) Notifications.deleteAsk(context, held.songs.size)
    }

    /** What the account in use says to [asked]: done, or not, by the pass that follows. */
    fun answer(asked: DeletionRules.Held, answer: DeletionRules.Answer) {
        val me = settings.active.value ?: return
        Notifications.clearDeleteAsk(context)
        scope.launch {
            losses.answer(me.id, asked, answer)
            if (settings.active.value?.id == me.id) runNow()
        }
    }

    /**
     * A pass for every other account signed in here, each as itself: their
     * waiting edits and plays go to the server, and their downloads follow
     * their playlists, so nobody has to switch to them for that.
     */
    suspend fun runOthers() = runLock.withLock {
        for (p in settings.profiles.value) {
            if (p.id == settings.active.value?.id) continue
            runCatching { logins.catchUp(p) }.onFailure { Log.w("Sync", "pending replay failed for another account: $it") }
            runCatching { afterOther(p) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("Sync", "after another account: $it") }
            if (dao.sources(p.id).isEmpty()) continue
            runCatching { logins.engine(p).sync() }
                .onSuccess { r -> Log.i("Sync", "other account: ok=${r.ok.size} unchanged=${r.unchanged.size} failed=${r.failed.size} queued=${r.queued} deleted=${r.deleted.size}") }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("Sync", "other account's pass crashed: $it") }
        }
        if (downloadable()) enqueueDownloads()
    }

    /** Deletes files nobody wants any more, on the account in use's server or [pool]'s. */
    fun sweep(pool: String? = settings.active.value?.pool) {
        if (pool != null) scope.launch { runCatching { logins.sweep(pool) } }
    }

    private val switches = Mutex()

    /**
     * The Download toggle. Switching on fetches straight away; switching off removes now-unclaimed files.
     * The source comes or goes at once, in the order it was asked for (a pass under way puts up with that):
     * if off waited for a slow server and on didn't, off would be done last. Only the files wait.
     */
    fun setOffline(source: OfflineSource, enabled: Boolean) {
        val me = settings.active.value ?: return
        // Undispatched: in line for [switches] before this returns.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            switches.withLock {
                if (enabled) dao.upsertSource(source.copy(owner = me.id, pool = me.pool)) else dao.deleteSource(me.id, source.id)
            }
            if (!enabled) {
                logins.sweep(me.pool)
                // It may have been what's being asked about.
                if (losses.load(me.id) != null && settings.active.value?.id == me.id) runNow()
            }
            else if (settings.active.value?.id == me.id) runNow(setOf(source.id))
        }
    }

    fun retryFailed() {
        scope.launch {
            dao.retryAllFailed()
            enqueueDownloads()
        }
    }

    fun enqueueDownloads() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (settings.wifiOnly.value) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // APPEND_OR_REPLACE: if a run is in progress, queue one more after it so
        // rows added mid-run are never missed.
        work.enqueueUniqueWork("downloads", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    /** Called when the Wi-Fi-only setting changes, so the queued work picks up the new constraint. */
    fun requeueDownloads() {
        work.cancelUniqueWork("downloads")
        scope.launch { if (downloadable()) enqueueDownloads() }
    }

    private fun enqueueRetryOnReconnect() {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(1, TimeUnit.MINUTES)
            .build()
        work.enqueueUniqueWork("sync-retry", ExistingWorkPolicy.KEEP, req)
    }

    fun schedulePeriodic() {
        val req = PeriodicWorkRequestBuilder<SyncWorker>(45, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniquePeriodicWork("sync-periodic", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun cancelAll() {
        work.cancelUniqueWork("sync-periodic")
        work.cancelUniqueWork("sync-retry")
        work.cancelUniqueWork("downloads")
    }
}
