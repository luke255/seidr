package eu.bradshaw.seidr.share

import eu.bradshaw.seidr.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * One queue per person, as the screens see it (how it works: `OwnRules.kt`; who does
 * it: [OwnSession], in PlaybackService). Where it plays is `Connect.active`.
 */
class Own(private val graph: Graph) {
    /** Something's been picked here while the music's on [device]. */
    data class Question(val device: String, internal val then: () -> Unit)

    internal val _question = MutableStateFlow<Question?>(null)
    val question: StateFlow<Question?> = _question.asStateFlow()

    internal val _earlier = MutableStateFlow(false)
    /** This device had a queue of its own before the one it has now, and it can be played again. */
    val earlier: StateFlow<Boolean> = _earlier.asStateFlow()

    internal val _following = MutableStateFlow(false)
    /** This device shows another's queue. */
    val following: StateFlow<Boolean> = _following.asStateFlow()

    /** Null until PlaybackService is up. */
    @Volatile internal var session: OwnSession? = null

    /** Whether [then], which plays something new, has to wait for an answer: here, or where the music is? Main thread. */
    fun asksFirst(then: () -> Unit): Boolean {
        val device = session?.asksAbout() ?: return false
        _question.value = Question(device, then)
        return true
    }

    /** [here]: null to forget it. Main thread. */
    fun answer(here: Boolean?) {
        val q = _question.value ?: return
        _question.value = null
        if (here == null) return
        session?.answered(here)
        q.then()
    }

    /** Something new is about to play. Main thread. */
    fun picked() { session?.picked() }

    fun playEarlier() { graph.scope.launch(Dispatchers.Main) { session?.playEarlier() } }

    /** Something changed on the server (`LiveEvents`). False if it can't matter here. */
    fun nudged(): Boolean = session?.nudged() == true
}
