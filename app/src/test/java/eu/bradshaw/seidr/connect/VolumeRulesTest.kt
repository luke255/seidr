package eu.bradshaw.seidr.connect

import eu.bradshaw.seidr.connect.VolumeRules.Action
import eu.bradshaw.seidr.connect.VolumeRules.Link
import eu.bradshaw.seidr.connect.VolumeRules.Output
import eu.bradshaw.seidr.connect.VolumeRules.Shown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VolumeRulesTest {
    private val rules = VolumeRules()
    private val speaker = Output(2, Link.OTHER)
    private val arc = Output(10, Link.ARC)
    private val hdmi = Output(9, Link.HDMI)
    private val standIn = Shown(50, 100, stepsOnly = true)

    @Test
    fun ordinaryDevicesKeepTheirLevels() {
        assertEquals(Shown(7, 15, stepsOnly = false), rules.shown(speaker, 7, 15, 0))
        assertEquals(Action.Level(12), rules.ask(speaker, 12, 0, told = 7, level = 7, max = 15))
        assertEquals(Action.Level(8), rules.ask(speaker, 8, 1, told = 7, level = 7, max = 15))
        assertEquals(Action.Level(15), rules.ask(speaker, 99, 0, told = 7, level = 7, max = 15))
        assertEquals(Action.Level(15), rules.ask(speaker, 15, 0, told = 15, level = 15, max = 15))
        // A safe-volume warning can hold a level back: that's no reason to start stepping.
        assertNull(rules.didSet(speaker, 12, before = 7, after = 7))
    }

    @Test
    fun aReceiverTakesOneStepHoweverFarIsAsked() {
        assertEquals(standIn, rules.shown(arc, 15, 15, 0))
        // As a volume key on the phone asks, and as dragging an older version's slider does.
        assertEquals(Action.Step(up = true), rules.ask(arc, 51, 0, told = 50, level = 15, max = 15))
        assertEquals(Action.Step(up = false), rules.ask(arc, 49, 0, told = 50, level = 15, max = 15))
        assertEquals(Action.Step(up = true), rules.ask(arc, 100, 0, told = 50, level = 15, max = 15))
        assertEquals(Action.Step(up = false), rules.ask(arc, 0, 0, told = 50, level = 15, max = 15))
    }

    @Test
    fun aReceiverThatReportsItsLevelShowsIt() {
        rules.shown(arc, 20, 100, 0)
        assertEquals(standIn, rules.shown(arc, 20, 100, 10_000))
        assertEquals(Shown(21, 100, stepsOnly = true), rules.shown(arc, 21, 100, 11_000))
        assertEquals(Shown(21, 100, stepsOnly = true), rules.shown(arc, 21, 100, 60_000))
        // Its ends still take a press: Android's level may lag the receiver's.
        assertEquals(Action.Step(up = true), rules.ask(arc, 100, 0, told = 100, level = 100, max = 100))
        assertEquals(Action.Step(up = false), rules.ask(arc, 0, 0, told = 0, level = 0, max = 100))
        // A press that crossed a new level on the way: 1.16's doesn't say which way it meant.
        assertEquals(Action.None, rules.ask(arc, 21, 0, told = 21, level = 21, max = 100))
        assertEquals(Action.Step(up = true), rules.ask(arc, 21, 1, told = 21, level = 21, max = 100))
        assertEquals(Action.Step(up = false), rules.ask(arc, 21, -1, told = 21, level = 21, max = 100))
    }

    @Test
    fun switchingOutputsIsNotTheReceiverReporting() {
        rules.shown(speaker, 7, 15, 0)
        rules.shown(arc, 7, 15, 10_000) // read a moment before Android's level switched too
        assertEquals(standIn, rules.shown(arc, 15, 15, 11_000))
        assertEquals(standIn, rules.shown(arc, 15, 15, 20_000))
        rules.shown(arc, 14, 15, 21_000)
        // And a receiver that has reported its level once is believed from then on, only there.
        assertEquals(Shown(7, 15, stepsOnly = false), rules.shown(speaker, 7, 15, 22_000))
        assertEquals(Shown(14, 15, stepsOnly = true), rules.shown(arc, 14, 15, 23_000))
    }

    @Test
    fun aReceiverKnownToReportIsBelievedAfterARestart() {
        var told = 0
        VolumeRules { told++ }.run { shown(arc, 20, 100, 0); shown(arc, 21, 100, 10_000); shown(arc, 22, 100, 11_000) }
        assertEquals(1, told)
        assertEquals(Shown(32, 100, stepsOnly = true), VolumeRules(followed = true).shown(arc, 32, 100, 0))
    }

    @Test
    fun anHdmiBoxWhoseLevelIsIgnoredStepsInstead() {
        assertEquals(Shown(15, 15, stepsOnly = false), rules.shown(hdmi, 15, 15, 0))
        assertEquals(Action.Level(14), rules.ask(hdmi, 14, 0, told = 15, level = 15, max = 15))
        assertEquals(false, rules.didSet(hdmi, 14, before = 15, after = 15))
        assertEquals(standIn, rules.shown(hdmi, 15, 15, 5_000))
        assertEquals(Action.Step(up = true), rules.ask(hdmi, 51, 0, told = 50, level = 15, max = 15))
    }

    @Test
    fun anHdmiBoxThatTakesLevelsKeepsThem() {
        rules.shown(hdmi, 10, 15, 0)
        assertNull(rules.didSet(hdmi, 14, before = 10, after = 14))
        assertEquals(Shown(14, 15, stepsOnly = false), rules.shown(hdmi, 14, 15, 5_000))
        // Up at the top would otherwise never reach a receiver that only takes steps.
        assertEquals(Action.Step(up = true), rules.ask(hdmi, 15, 0, told = 15, level = 15, max = 15))
    }

    @Test
    fun aHeldKeyGoesAtTheReceiversPace() {
        val pacer = StepPacer()
        // 13 presses a second for 2 s, as a phone sends them.
        var due: Long? = null
        var sent = 0
        for (now in 0L..2_000L) {
            if (now % 75 == 0L && now < 2_000) pacer.press(true, now)?.let { due = now + it }
            if (due == now) { due = null; assertEquals(true, pacer.take(0, now)); sent++ }
        }
        assertEquals(10, sent, 1)
        // Let go: at most the one that was waiting.
        val late = due
        if (late != null) pacer.take(0, late)
        assertNull(pacer.take(0, 9_000))
    }

    private fun assertEquals(want: Int, got: Int, give: Int) = org.junit.Assert.assertTrue("$got", got in want - give..want + give)

    @Test
    fun theLatestPressIsTheOneThatCounts() {
        val pacer = StepPacer()
        assertEquals(0L, pacer.press(true, 1_000))
        assertEquals(true, pacer.take(20, 1_000))
        assertEquals(150L, pacer.press(true, 1_050))
        assertNull(pacer.press(false, 1_100))
        assertEquals(false, pacer.take(20, 1_200))
    }

    @Test
    fun theLevelIsTheLastThatSettled() {
        val pacer = StepPacer()
        assertEquals(20, pacer.level(20, 1_000))
        pacer.press(true, 1_000); pacer.take(20, 1_000)
        assertEquals(20, pacer.level(21, 1_050)) // Android's guess
        assertEquals(20, pacer.level(20, 1_300))
        pacer.press(true, 1_400); pacer.take(20, 1_400)
        assertEquals(21, pacer.level(21, 1_400 + StepPacer.SETTLE_MS))
    }
}
