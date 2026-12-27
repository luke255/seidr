package eu.bradshaw.seidr.sync

import android.util.Log
import eu.bradshaw.seidr.data.StockRules.Play
import eu.bradshaw.seidr.data.api.SubsonicApi
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.PendingScrobble
import kotlinx.coroutines.CancellationException

/** Reporting plays. One is only ever given up when the server itself turns it down, never for any other failure. */
object Plays {
    enum class Sent { DONE, REFUSED, LATER }

    /** [taken]: whose play it is. Rules can go by plays, so what's played may be in a smart playlist again. */
    suspend fun send(api: SubsonicApi, songId: String, timeMs: Long, taken: Taken? = null): Sent = try {
        val report: suspend () -> Unit = { api.scrobble(songId, timeMs, true).ok() }
        taken?.moving(listOf(songId), report) ?: report()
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

    /**
     * Sends waiting [plays] in order, up to the first that has to wait: the rest would too. The server may have had one
     * already, if only its answer was lost: [logged] says what it has from a time on (null: it can't), so none counts twice.
     */
    suspend fun replay(api: SubsonicApi, plays: List<PendingScrobble>, logged: suspend (since: Long) -> List<Play>? = { null }, taken: Taken? = null, delete: suspend (id: Long) -> Unit) {
        if (plays.isEmpty()) return
        val has = logged(plays.minOf { it.time } - SAME_MS)?.groupBy({ it.songId }, { it.at }).orEmpty()
        for (p in plays) {
            // The log's times are in whole seconds.
            if (has[p.songId]?.any { kotlin.math.abs(it - p.time) < SAME_MS } == true) { delete(p.id); continue }
            if (send(api, p.songId, p.time, taken) == Sent.LATER) return
            delete(p.id)
        }
    }

    private const val SAME_MS = 2_000L
}
