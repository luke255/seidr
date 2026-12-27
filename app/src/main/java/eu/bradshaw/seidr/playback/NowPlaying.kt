package eu.bradshaw.seidr.playback

import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.data.api.ok
import eu.bradshaw.seidr.data.db.PendingScrobble
import eu.bradshaw.seidr.sync.Plays

/** Process-wide facts about playback that non-UI code needs (the sync engine, mostly). */
object NowPlaying {
    /** The song the player is on; its file must not be deleted until playback moves on. */
    @Volatile var currentSongId: String? = null

    /** Reports a play to the server, or (with [keepForLater]) keeps it for later unless the server itself turned it down. */
    suspend fun scrobble(graph: Graph, songId: String, timeMs: Long, keepForLater: Boolean = true) {
        // Whoever it was playing for, even if they switch before the server answers.
        val owner = graph.settings.active.value?.id
        if (Plays.send(graph.client.strict, songId, timeMs, owner?.let(graph::takenBy)) == Plays.Sent.LATER && keepForLater && owner != null)
            graph.db.offline().insertScrobble(PendingScrobble(songId = songId, time = timeMs, owner = owner))
    }

    /** Tells the server what's playing now, unless the user has opted out of sharing it (`Listening`). */
    suspend fun nowPlaying(graph: Graph, songId: String) {
        if (!graph.listening.reportsNowPlaying()) return
        runCatching { graph.client.strict.scrobble(songId, System.currentTimeMillis(), false).ok() }
    }
}
