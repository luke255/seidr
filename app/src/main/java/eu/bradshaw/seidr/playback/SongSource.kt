package eu.bradshaw.seidr.playback

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import eu.bradshaw.seidr.Graph
import java.io.IOException

/** Where a `seidr://song/<id>` really comes from: the downloaded file if there is one, else a stream. */
@OptIn(UnstableApi::class)
object SongSource {
    fun factory(context: Context, graph: Graph): DefaultMediaSourceFactory {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8000)
            .setReadTimeoutMs(30000)
        val resolving = ResolvingDataSource.Factory(DefaultDataSource.Factory(context, http)) { spec ->
            if (spec.uri.scheme != "seidr") return@Factory spec
            val songId = spec.uri.lastPathSegment ?: return@Factory spec
            // A kid's rules, or clean mode's: either way only approved songs play.
            val kid = graph.kids.playing
            val local = if (kid?.playable(songId) == false) null else graph.downloads.localFile(songId)
            val source = KidGate.source(songId, kid, local, graph.status.online.value)
            // One line per open, so a stall can be traced to how the song was reached.
            Log.i("Playback", "open $songId at ${spec.position}: ${source.javaClass.simpleName}")
            when (source) {
                is KidGate.Source.Refused -> throw IOException(source.why)
                is KidGate.Source.Local -> spec.withUri(Uri.fromFile(source.file))
                KidGate.Source.Stream -> when (val kbps = graph.streamQuality.kbpsFor(songId)) {
                    0 -> spec.withUri(Uri.parse(graph.client.streamUrl(songId) ?: throw IOException("Not logged in")))
                    // A lower bitrate on mobile data (StreamQuality): constant-bitrate MP3, so a byte
                    // position is a time. A seek asks the server to start converting from that
                    // second; the bytes that come back carry on from where the extractor asked.
                    else -> spec.buildUpon()
                        .setUri(Uri.parse(graph.client.transcodedUrl(songId, kbps, spec.position * 8 / (kbps * 1000L)) ?: throw IOException("Not logged in")))
                        .setPosition(0)
                        .build()
                }
            }
        }
        // Constant-bitrate seeking: transcoded streams have no seek table, only a length.
        return DefaultMediaSourceFactory(resolving, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true))
    }
}
