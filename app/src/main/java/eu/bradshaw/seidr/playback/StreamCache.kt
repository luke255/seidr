package eu.bradshaw.seidr.playback

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Original files streamed lately, kept in the cache folder (Android may clear it), so skipping
 * back or playing a song again doesn't fetch it twice. Only requests with a [DataSpec.key] are
 * kept: `SongSource` gives one to originals, not to anything converted for mobile data. It sits
 * under the kids' and clean mode's rules, which look before anything's opened.
 *
 * A song's id stays when its file is replaced (a bad one fixed, say), so before a kept one plays,
 * the server is asked how big the file is now.
 */
@OptIn(UnstableApi::class)
class StreamCache(context: Context, http: OkHttpClient) {
    private val quick = http.newBuilder().callTimeout(2, TimeUnit.SECONDS).build()
    private val checked = ConcurrentHashMap<String, Long>()

    private val cache: SimpleCache? = run {
        val dir = File(context.cacheDir, "streams")
        val size = minOf(MAX_BYTES, context.cacheDir.usableSpace / 10)
        if (size < LEAST_BYTES) { dir.deleteRecursively(); null }
        else SimpleCache(dir, LeastRecentlyUsedCacheEvictor(size), StandaloneDatabaseProvider(context))
    }

    /** [upstream], through the cache for whatever has a key. */
    fun over(upstream: DataSource.Factory): DataSource.Factory {
        val c = cache ?: return upstream
        val kept = CacheDataSource.Factory().setCache(c).setUpstreamDataSourceFactory(upstream).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return DataSource.Factory { Either(upstream.createDataSource(), kept.createDataSource()) }
    }

    /** Lets go of [key] if the server's file isn't the size it was. Can't tell: keeps it. */
    private fun refresh(key: String, uri: Uri) {
        val c = cache ?: return
        val had = ContentMetadata.getContentLength(c.getContentMetadata(key))
        if (had <= 0 || c.getCachedSpans(key).isEmpty()) return
        val now = System.currentTimeMillis()
        if (now - (checked[key] ?: 0) < RECHECK_MS) return
        runCatching {
            quick.newCall(Request.Builder().url(uri.toString()).header("Range", "bytes=0-0").build()).execute().use { r ->
                val size = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: return
                checked[key] = now
                if (size != had) { Log.i("Playback", "a kept stream is out of date"); c.removeResource(key) }
            }
        }
    }

    private inner class Either(private val plain: DataSource, private val kept: DataSource) : DataSource {
        private var open: DataSource? = null
        override fun addTransferListener(listener: TransferListener) { plain.addTransferListener(listener); kept.addTransferListener(listener) }
        override fun open(spec: DataSpec): Long {
            val key = spec.key
            if (key != null) refresh(key, spec.uri)
            return (if (key == null) plain else kept).also { open = it }.open(spec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = open!!.read(buffer, offset, length)
        override fun getUri(): Uri? = open?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = open?.responseHeaders.orEmpty()
        override fun close() { try { open?.close() } finally { open = null } }
    }

    private companion object {
        /** About fifteen songs of FLAC, or a tenth of what's free if that's less. */
        const val MAX_BYTES = 512L * 1024 * 1024
        /** Not worth having below this. */
        const val LEAST_BYTES = 100L * 1024 * 1024
        const val RECHECK_MS = 10 * 60_000L
    }
}
