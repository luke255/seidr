package eu.bradshaw.seidr.connect

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.Closeable

/**
 * Whoever has called ([ConnectSession]) and not been let in yet (tested). Anyone near can call and then say nothing, and
 * each one holds a thread while it's listened to: so they have threads of their own, away from the app's work, only so
 * many may wait at once, and each has a time to be done by, however slowly it talks. With too many, whoever has called
 * most often goes first, oldest first: a real call takes a moment, and one address can't use up everybody's places.
 */
internal class Door(private val scope: CoroutineScope, private val most: Int = 24, private val each: Int = 8) {
    /** One for everybody who may be here, and one for each who's just been hung up on. */
    val threads: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(most * 2)
    private val here = ArrayList<Caller>()

    inner class Caller internal constructor(internal val from: Any?, private val line: Closeable) {
        private var due: Job? = null

        /** Hung up on in [ms], rather than when it would have been, unless it's [in][letIn] by then. */
        fun within(ms: Long) = synchronized(here) {
            if (this !in here) return
            due?.cancel()
            due = scope.launch { delay(ms); hangUp() }
        }

        /** They're no stranger any more (or they've gone). */
        fun letIn() = synchronized(here) { here -= this; due?.cancel(); Unit }

        internal fun hangUp() { letIn(); runCatching { line.close() } }
    }

    /** Somebody at the address [from], on [line], has [ms] to be let in. */
    fun come(from: Any?, line: Closeable, ms: Long): Caller {
        val one = Caller(from, line)
        val out = synchronized(here) {
            here += one
            val by = here.groupBy { it.from }
            if (by.getValue(from).size > each) by.getValue(from).first() else if (here.size > most) by.values.maxBy { it.size }.first() else null
        }
        out?.hangUp()
        one.within(ms)
        return one
    }
}
