package eu.bradshaw.seidr.share

/**
 * This device's place in someone else's queue: none, asked for ([asking]), or taken ([guest]). Every way in goes
 * through here, and none is open while a car's connected ([inCar]): what plays there is this device's own queue.
 * Pure (`SeatTest`); [A] and [G] are [ShareSession]'s.
 */
class Seat<A : Any, G : Any>(private val inCar: () -> Boolean, private val onAsking: (A?) -> Unit = {}) {
    var asking: A? = null
        private set(value) { field = value; onAsking(value) }
    var guest: G? = null
        private set

    /** Nobody's queue can be joined for now. */
    val closed: Boolean get() = inCar()
    val free: Boolean get() = asking == null && guest == null

    /** False: it's closed, or there's one already. */
    fun ask(a: A): Boolean {
        if (closed || !free) return false
        asking = a
        return true
    }

    /** Let in, however the answer to [a] came. Null, with [make] not run: it's closed by now, or [a] was withdrawn. */
    fun take(a: A, make: () -> G): G? {
        if (closed || asking !== a) return null
        val g = make()
        guest = g
        asking = null
        return g
    }

    /** What was asked for, if anything was. */
    fun withdraw(): A? = asking?.also { asking = null }

    /** Whose guest this was, if anyone's. There's no going back without asking again. */
    fun leave(): G? = guest?.also { guest = null }
}
