package eu.bradshaw.seidr.widget

import eu.bradshaw.seidr.playback.QueueEntry

/** What the widget shows. [song] null: nothing playing, or nothing it may say. */
data class WidgetState(
    val song: QueueEntry? = null,
    val pause: Boolean = false,
    val loved: Boolean = false,
    /** False for the guest account, which is read-only. */
    val canLove: Boolean = false,
)

/** When the widget may show a song, and play it. Pure, for the tests. */
object WidgetRules {
    /** The player as `PlaybackService` has it. */
    data class Playing(val song: QueueEntry?, val pause: Boolean, /** Loaded and ready to go on: what the notification shows too. */ val ready: Boolean)

    /** Who's using the device. */
    data class Who(
        val signedIn: Boolean,
        /** Opening the app asks for a PIN, or who it is. */
        val asks: Boolean,
        /** Leaving the app stops the music (`Settings.playsInBackground` off). */
        val stopsOnLeaving: Boolean,
    )

    /**
     * The song to show: what's playing, whoever it's for (the notification shows it as well), or
     * else where the queue was left ([saved]). That one can be started by whoever holds the
     * phone, so not if the app would first ask who they are, nor if music isn't to play
     * with the app closed.
     */
    fun song(playing: Playing?, saved: QueueEntry?, who: Who): QueueEntry? {
        if (playing?.song != null && playing.pause) return playing.song
        if (who.stopsOnLeaving) return null
        if (playing?.song != null && playing.ready) return playing.song
        if (!who.signedIn || who.asks) return null
        return if (playing != null) playing.song else saved
    }
}
