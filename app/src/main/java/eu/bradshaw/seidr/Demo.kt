package eu.bradshaw.seidr

import eu.bradshaw.seidr.connect.Peer
import kotlin.random.Random

/**
 * What the filming build (scripts/showcase.sh, `src/demo`) stands in for, so the website's
 * clips come out the same each time. Nothing sets any of it in another build.
 */
object Demo {
    /** The song position to show. */
    @Volatile var position: (() -> Long)? = null
    /** How long the progress bar's wave has been moving, in nanoseconds, at a frame's time. */
    @Volatile var wave: ((Long) -> Long)? = null
    /** The devices Play on lists, this one first, in place of whoever's real ones. */
    @Volatile var devices: List<Peer>? = null
    /** The server address to show. */
    @Volatile var host: String? = null
    /** The visualiser's presets, in order, for [presetSeconds] each. */
    @Volatile var presets: List<String>? = null
    @Volatile var presetSeconds = 10.0
    /** What the queue's shuffled with. */
    @Volatile var random: Random = Random.Default
}
