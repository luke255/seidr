package eu.bradshaw.seidr.sync

import android.content.Context
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.ServerConfig
import eu.bradshaw.seidr.data.db.Download
import eu.bradshaw.seidr.data.db.DownloadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

private const val TAG = "Downloads"

/** Periodic and on-reconnect sync, so offline playlists stay mirrored while the app is closed. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val g = Graph.get(applicationContext)
        if (g.settings.profiles.value.isEmpty()) return Result.success()
        val report = g.sync.runNow()
        // Everyone else signed in here: their downloads follow their playlists too.
        g.sync.runOthers()
        g.accounts.refreshAll()
        Log.i("Sync", "worker pass: $report")
        return Result.success()
    }
}

/**
 * Works through the download queue one file at a time, each as someone signed
 * in here who wants it. Resumes partial files
 * with a Range request, pauses (with a notification) when storage runs low,
 * and re-checks claims before committing so a track un-claimed mid-download
 * is thrown away rather than kept.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val g = Graph.get(context)

    override suspend fun getForegroundInfo() = foregroundInfo(applicationContext.getString(R.string.notif_preparing), 0, -1)

    private fun foregroundInfo(title: String, remaining: Int, progress: Int) = ForegroundInfo(
        Notifications.DOWNLOAD_ID,
        Notifications.downloading(applicationContext, title, remaining, progress),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val dao = g.db.offline()
        dao.resetInterrupted()
        Notifications.clearStorageFull(applicationContext)
        val attempted = mutableSetOf<Pair<String, String>>()
        var networkTrouble = false
        // Bytes of the files finished this run: the notification's bar covers the whole
        // run, not each file (a FLAC over the LAN takes about a second, so a per-file bar
        // just flickered from empty to done).
        var doneBytes = 0L

        while (true) {
            ensureActive()
            val pending = dao.pendingDownloads().filter { it.state != DownloadState.FAILED && (it.pool to it.trackId) !in attempted }
            val next = pending.firstOrNull() ?: break
            attempted += next.pool to next.trackId

            val claimants = dao.claimants(next.pool, next.trackId)
            if (claimants.isEmpty()) {
                g.logins.lock.withLock { if (dao.claimants(next.pool, next.trackId).isEmpty()) discard(next) }
                continue
            }
            // Wanted only by someone who has signed out: it waits for them.
            val login = g.logins.oneOf(claimants)?.config ?: continue

            // Long runs get a foreground service; if Android refuses (background start
            // limits), carry on — WorkManager will reschedule if we're stopped.
            val title = "${next.artist} – ${next.title}"
            val runTotal = doneBytes + pending.sumOf { it.size.coerceAtLeast(0) }
            fun percent(written: Long) = if (runTotal > 0) ((doneBytes + written) * 100 / runTotal).toInt().coerceIn(0, 100) else -1
            runCatching { setForeground(foregroundInfo(title, pending.size, percent(0))) }

            val part = g.files.partFile(next.pool, next.trackId)
            val need = (next.size - part.length()).coerceAtLeast(0) + RESERVE_BYTES
            if (g.files.freeBytes() < need) {
                Log.w(TAG, "storage full, pausing (need ${need / 1_000_000} MB)")
                Notifications.storageFull(applicationContext, need / 1_000_000)
                return@withContext Result.success()
            }

            dao.setState(next.pool, next.trackId, DownloadState.DOWNLOADING)
            try {
                val file = fetch(next, login, part) { written ->
                    runCatching { setForeground(foregroundInfo(title, pending.size, percent(written))) }
                }
                g.logins.lock.withLock {
                    val row = dao.download(next.pool, next.trackId)
                    if (row == null || dao.claimants(next.pool, next.trackId).isEmpty()) {
                        // Un-claimed while downloading: don't keep it (nor the version it replaced).
                        file.delete()
                        row?.path?.let { File(it).delete() }
                        dao.deleteDownload(next.pool, next.trackId)
                    } else {
                        // A re-download in another format leaves the old file behind; the same
                        // name was replaced by the rename (a player reading it keeps the old one).
                        row.path?.takeIf { it != file.absolutePath }?.let { File(it).delete() }
                        dao.upsertDownload(row.copy(
                            state = DownloadState.DONE, path = file.absolutePath,
                            bytesDone = file.length(), error = null, updatedAt = System.currentTimeMillis(),
                        ))
                    }
                }
                doneBytes += next.size.coerceAtLeast(0)
                if (login == g.settings.server.value) runCatching { g.companions.fillFor(next) }
            } catch (e: IOException) {
                Log.w(TAG, "download ${next.trackId} failed: $e")
                val noSpace = e.message?.contains("ENOSPC") == true || e.message?.contains("No space") == true
                dao.setState(next.pool, next.trackId, DownloadState.FAILED, if (noSpace) "Storage full" else e.message)
                if (noSpace) {
                    Notifications.storageFull(applicationContext, need / 1_000_000)
                    return@withContext Result.success()
                }
                if (!g.status.online.value && login == g.settings.server.value) { networkTrouble = true; break }
            }
        }
        // Network dropped mid-run: WorkManager retries once the constraint is met again.
        if (networkTrouble) {
            dao.retryAllFailed()
            Result.retry()
        } else {
            // Covers and lyrics for older downloads, or covers that changed on the server.
            g.companions.fill()
            Result.success()
        }
    }

    private suspend fun discard(d: Download) {
        g.files.delete(d.pool, d.trackId, d.path)
        g.db.offline().deleteDownload(d.pool, d.trackId)
    }

    /** Downloads [d] as [login] into [part], then moves it into place. [progress] gets the bytes so far, now and then. */
    private suspend fun fetch(d: Download, login: ServerConfig, part: File, progress: suspend (Long) -> Unit): File {
        val url = g.client.downloadUrl(d.trackId, login)
        // The first response's Last-Modified/ETag, so a resume only continues the same file.
        val since = File(part.path + ".since")
        if (!part.exists()) since.delete()
        val have = part.length()
        val validator = if (have > 0) since.takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() } else null
        val req = Request.Builder().url(url).apply {
            if (have > 0) header("Range", "bytes=$have-")
            if (validator != null) header("If-Range", validator)
        }.build()
        g.client.mediaHttpFor(login).newCall(req).execute().use { resp ->
            val append = when (val start = DownloadRules.start(resp.code, resp.header("Content-Type"), have)) {
                DownloadRules.Start.Restart -> null
                is DownloadRules.Start.Fail -> {
                    if (!DownloadRules.isEnvelope(resp.header("Content-Type"))) throw IOException(start.message)
                    // The server answered, but with an error: the part is no use either.
                    part.delete(); since.delete()
                    val why = runCatching { resp.body.string() }.getOrNull()?.let(DownloadRules::envelopeMessage)
                    throw IOException(why ?: start.message)
                }
                is DownloadRules.Start.Write -> start.append
            }
            if (append == null) {
                // A part at or past full size: throw it away and start again (have is 0 next time).
                part.delete(); since.delete()
                return fetch(d, login, part, progress)
            }
            if (!append) (resp.header("ETag") ?: resp.header("Last-Modified"))
                ?.let { since.writeText(it) } ?: since.delete()
            val total = if (append) have + resp.body.contentLength() else resp.body.contentLength()
            var written = if (append) have else 0L
            // Not straight away: the first chunk alone isn't news.
            var lastUpdate = System.currentTimeMillis()
            FileOutputStream(part, append).use { out ->
                resp.body.byteStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        val now = System.currentTimeMillis()
                        if (now - lastUpdate > PROGRESS_MS) {
                            lastUpdate = now
                            g.db.offline().setProgress(d.pool, d.trackId, written)
                            progress(written)
                        }
                    }
                }
                out.fd.sync()
            }
            DownloadRules.finish(d.size, total, part.length())?.let { why ->
                // A short read can resume; anything else (wrong size, wrong body) starts clean.
                val len = part.length()
                if (len >= total || (d.size > 0 && len >= d.size)) { part.delete(); since.delete() }
                throw IOException(why)
            }
        }
        since.delete()
        val dest = g.files.trackFile(d.pool, d.trackId, d.suffix)
        if (!part.renameTo(dest)) throw IOException("could not move ${part.name} into place")
        return dest
    }

    companion object {
        /** Always leave this much free for the system and other apps. */
        const val RESERVE_BYTES = 300L * 1024 * 1024
        /** How often progress is written for the UI and the notification. */
        private const val PROGRESS_MS = 400L
    }
}
