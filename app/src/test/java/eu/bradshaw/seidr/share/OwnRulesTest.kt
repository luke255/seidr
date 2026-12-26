package eu.bradshaw.seidr.share

import eu.bradshaw.seidr.data.ListeningRules
import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.playback.QueueEntry
import eu.bradshaw.seidr.share.OwnRules.Mine
import eu.bradshaw.seidr.share.OwnRules.Verdict
import eu.bradshaw.seidr.share.OwnRules.Where
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnRulesTest {
    private val now = 1_000_000_000L
    private fun hold(chosen: Long, play: Boolean, until: Long = now + 60_000) =
        Hold(chosen, SharedState(listOf(QueueEntry("a|1", "a", "a")), play = play, playback = 3, positionMs = 10_000, at = now - 5_000, durationMs = 12_000), until)
    private fun note(device: String, hold: Hold? = null, ask: OwnAsk? = null, rev: Long = 1) = OwnNote(device, device, "phone", rev, hold, ask)
    private fun decide(chosen: Long, playing: Boolean, where: Where, vararg notes: OwnNote) = OwnRules.decide(Mine("me", chosen, playing, where), notes.toList(), now)

    @Test fun aloneItLeads() {
        assertEquals(Verdict.Lead, decide(0, false, Where.SCREEN))
        // Its own note, and devices that only look on, are nobody to follow.
        assertEquals(Verdict.Lead, decide(5, false, Where.SCREEN, note("me", hold(9, true)), note("tv", ask = OwnAsk("me", "s"))))
    }

    @Test fun openingAnotherDeviceShowsWhatsPlaying() {
        val tv = note("tv", hold(5, true))
        assertEquals(Verdict.Follow(tv), decide(9, false, Where.SCREEN, tv))
        assertEquals(Verdict.Quiet, decide(9, false, Where.AWAY, tv))
        assertEquals(Verdict.Copy(tv), decide(9, false, Where.CAR, tv))
    }

    @Test fun ofTwoPlayingTheLaterWins() {
        val tv = note("tv", hold(5, true))
        assertEquals(Verdict.Lead, decide(6, true, Where.AWAY, tv))
        assertEquals(Verdict.Quiet, decide(4, true, Where.AWAY, tv))
        assertEquals(Verdict.Follow(tv), decide(4, true, Where.SCREEN, tv))
    }

    @Test fun playingBeatsPausedWhateverTheTimes() {
        assertEquals(Verdict.Lead, decide(1, true, Where.SCREEN, note("tv", hold(9, false))))
        val fold = note("fold", hold(2, true))
        assertEquals(Verdict.Follow(fold), decide(1, false, Where.SCREEN, note("tv", hold(9, false)), fold))
    }

    @Test fun pausedLongAgoItsOnlyWhereTheyLeftOff() {
        val lately = note("tv", hold(9, false))
        assertEquals(Verdict.Follow(lately), decide(1, false, Where.SCREEN, lately))
        val old = note("tv", hold(9, false, until = now - 1))
        assertEquals(Verdict.Copy(old), decide(1, false, Where.SCREEN, old))
        // Copied already: it's here as much as there.
        assertEquals(Verdict.Lead, decide(9, false, Where.SCREEN, old))
        // Said to be playing, but the song ended long ago and it's said nothing since.
        val lost = note("tv", hold(9, true, until = now - 1))
        assertEquals(Verdict.Copy(lost), decide(1, false, Where.SCREEN, lost))
        assertEquals(Verdict.Lead, decide(1, true, Where.SCREEN, lost))
    }

    @Test fun everyDeviceComesToTheSameAnswer() {
        for (a in listOf(3L, 5L)) for (b in listOf(3L, 5L)) for (pa in listOf(true, false)) for (pb in listOf(true, false)) {
            val here = OwnRules.decide(Mine("a", a, pa, Where.SCREEN), listOf(note("b", hold(b, pb))), now)
            val there = OwnRules.decide(Mine("b", b, pb, Where.SCREEN), listOf(note("a", hold(a, pa))), now)
            // Paused and equal, one's a copy of the other, which says nothing of it.
            if (a == b && !pa && !pb) continue
            assertEquals("$a $pa, $b $pb", 1, listOf(here, there).count { it == Verdict.Lead })
        }
    }

    @Test fun itsPlaceMovesOnOnlyWhilePlaying() {
        assertEquals(12_000, hold(1, true).positionAt(now)) // no further than the end
        assertEquals(11_000, hold(1, true).positionAt(now - 4_000))
        assertEquals(10_000, hold(1, false).positionAt(now))
        assertEquals(now + 20_000 + ListeningRules.GRACE_MS, OwnRules.until(true, 0, now, 10_000, 30_000))
        assertTrue(OwnRules.until(false, now - ListeningRules.PAUSED_MS, now, 0, 0) <= now)
    }

    @Test fun readsBackWhatItWritesAndOnlyThisPersons() {
        val n = note("tv", hold(5, true), rev = 7)
        assertEquals(n, OwnRules.decode(OwnRules.encode(n)))
        assertNull(OwnRules.decode(ShareRules.encode(ShareNote())))
        // Someone sharing their queue, and older versions, take no notice of it.
        assertNull(ShareRules.decode(OwnRules.encode(n)))
        fun list(id: String, owner: String, name: String = ShareRules.NAME) = Playlist(id, name, owner = owner, comment = OwnRules.encode(n))
        assertEquals(listOf("1"), OwnRules.notes(listOf(list("1", "Luke"), list("2", "jake"), list("3", "luke", "Mine")), "luke").map { it.first })
    }

    @Test fun aLongQueueStaysReasonable() {
        val r = java.util.Random(1)
        fun id() = (1..22).map { "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"[r.nextInt(62)] }.joinToString("")
        val long = (0 until 8000).map { i -> id().let { QueueEntry("$it|abc$i", it, "A fairly long song title $i", "Some Artist $i", "An Album $i", id(), id(), "mf-${it}_0", 200) } }
        val (w, i) = ShareRules.window(long, 4000, OwnRules.BEFORE, OwnRules.AFTER)
        assertEquals(long[4000], w[i])
        assertTrue(OwnRules.encode(OwnNote("d", "d", "tv", 1, Hold(1, SharedState(w, i), 1))).length < 70_000)
    }

    @Test fun peopleGoWithTheMusic() {
        val m = Member("s", "holly", "moto")
        assertTrue(OwnRules.took(listOf(m), hold(1, true).copy(members = listOf(m.copy(ack = 4)))))
        assertFalse(OwnRules.took(listOf(m), hold(1, true)))
        assertFalse(OwnRules.took(emptyList(), hold(1, true)))
    }

    @Test fun aPauseLeavesTheMusicWhereItWasSent() {
        // The phone sent it here; its last note, from before that, still says it's playing.
        val phone = listOf(note("phone", hold(5, true)))
        fun here(chosen: Long) = OwnRules.decide(Mine("tv", chosen, playing = false, where = Where.AWAY), OwnRules.rivals(chosen, true, phone), now)
        assertEquals(Verdict.Lead, here(6))
        // Played there since: that's another matter.
        assertEquals(Verdict.Quiet, here(4))
        assertEquals(phone, OwnRules.rivals(6, false, phone))
    }
}
