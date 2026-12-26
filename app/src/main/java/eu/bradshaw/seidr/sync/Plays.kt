package eu.bradshaw.seidr.sync

import android.util.Log
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.PendingScrobble
import kotlinx.coroutines.CancellationException

/** Reporting plays. One is only ever given up when the server itself turns it down, never for any other failure. */
object Plays {
    enum class Sent { DONE, REFUSED, LATER }

    suspend fun send(api: SubsonicApi, songId: String, timeMs: Long): Sent = try {
        api.scrobble(songId, timeMs, true).ok()
        Sent.DONE
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Turned down for good (the song's gone, say) goes. A login that needs putting right
        // (40 to 50), no answer, or anyone else's (a proxy, a captive portal) waits.
        val refused = e is SubsonicException && e.code !in 40..50
        Log.w("Scrobble", "${if (refused) "refused" else "kept for later"}: $e")
        if (refused) Sent.REFUSED else Sent.LATER
    }

    /** Sends waiting [plays] in order, up to the first that has to wait: the rest would too. */
    suspend fun replay(api: SubsonicApi, plays: List<PendingScrobble>, delete: suspend (id: Long) -> Unit) {
        for (p in plays) {
            if (send(api, p.songId, p.time) == Sent.LATER) return
            delete(p.id)
        }
    }
}
