package eu.bradshaw.seidr.widget

import eu.bradshaw.seidr.playback.QueueEntry
import eu.bradshaw.seidr.widget.WidgetRules.Playing
import eu.bradshaw.seidr.widget.WidgetRules.Who
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetRulesTest {
    private val now = QueueEntry("a|1", "a", "Now")
    private val left = QueueEntry("b|1", "b", "Left")
    private val me = Who(signedIn = true, asks = false, stopsOnLeaving = false)

    @Test fun `what's playing shows, whoever it's for`() {
        for (who in listOf(me, me.copy(asks = true), me.copy(stopsOnLeaving = true), me.copy(signedIn = false)))
            assertEquals(now, WidgetRules.song(Playing(now, pause = true, ready = true), left, who))
    }

    @Test fun `with the app closed, it's where the queue was left`() {
        assertEquals(left, WidgetRules.song(null, left, me))
        assertNull(WidgetRules.song(null, null, me))
    }

    @Test fun `an emptied queue isn't filled from the saved one`() = assertNull(WidgetRules.song(Playing(null, pause = false, ready = false), left, me))

    @Test fun `a locked account's queue can't be started from the home screen`() {
        val locked = me.copy(asks = true)
        assertNull(WidgetRules.song(null, left, locked))
        assertNull(WidgetRules.song(Playing(now, pause = false, ready = false), left, locked))
        // Paused a moment ago: the notification still has it.
        assertEquals(now, WidgetRules.song(Playing(now, pause = false, ready = true), left, locked))
    }

    @Test fun `nor anything where leaving stops the music`() {
        val stops = me.copy(stopsOnLeaving = true)
        assertNull(WidgetRules.song(null, left, stops))
        assertNull(WidgetRules.song(Playing(now, pause = false, ready = true), left, stops))
    }

    @Test fun `nobody signed in, nothing left`() = assertNull(WidgetRules.song(null, left, me.copy(signedIn = false)))
}
