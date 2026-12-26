package eu.bradshaw.seidr.share

/**
 * Tells getting into the car from Android Auto coming and going during a drive: it connects more than
 * once, and drops out for a moment. Someone who joins a queue while in the car meant to, and stays in it.
 */
class GettingIn {
    private var inCar = false
    private var goneAt: Long? = null

    /** One of the car's controllers is here; whether they've just got in. */
    fun connected(now: Long): Boolean {
        val back = goneAt?.let { now - it < BACK_MS } == true
        return (!inCar && !back).also { inCar = true; goneAt = null }
    }

    /** The last of them has gone. */
    fun gone(now: Long) { inCar = false; goneAt = now }

    private companion object {
        const val BACK_MS = 60_000L
    }
}
