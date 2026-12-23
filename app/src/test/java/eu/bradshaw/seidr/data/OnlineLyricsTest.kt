package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.OnlineLyricsRules.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class OnlineLyricsTest {
    private val song = OnlineLyrics.Song("Tide", "The Gulls", "Harbour", 200)

    @Test fun `timed lines are read, in order, however they're written`() {
        val l = OnlineLyricsRules.synced("[ar:The Gulls]\n[00:12.50] second\n[00:01.234]first\n[01:00][02:00.5] again\n")!!
        assertTrue(l.synced)
        assertEquals(listOf(1_234L to "first", 12_500L to "second", 60_000L to "again", 120_500L to "again"), l.lines.map { it.startMs to it.text })
    }

    @Test fun `nothing to sing is no lyrics`() {
        assertNull(OnlineLyricsRules.synced("[00:01.00]\n"))
        assertNull(OnlineLyricsRules.lyrics(Entry(plainLyrics = " ")))
        assertNull(OnlineLyricsRules.lyrics(OnlineLyricsRules.one("""{"instrumental":true,"plainLyrics":null,"syncedLyrics":null}""")))
    }

    @Test fun `plain lyrics do when there are no timed ones`() {
        val l = OnlineLyricsRules.lyrics(Entry(plainLyrics = "a\n\nb"))!!
        assertFalse(l.synced)
        assertEquals(listOf("a", "", "b"), l.lines.map { it.text })
    }

    @Test fun `only the same song will do, timed if there is one`() {
        val plain = Entry("tide", "The Gulls", 200.4, plainLyrics = "a")
        val timed = Entry("Tide", "The Gulls, Guest", 202.0, syncedLyrics = "[00:01.00]a")
        val live = Entry("Tide", "The Gulls", 260.0, syncedLyrics = "[00:01.00]a")
        val other = Entry("Tide", "Someone Else", 200.0, syncedLyrics = "[00:01.00]a")
        assertEquals(timed, OnlineLyricsRules.pick(listOf(other, live, plain, timed), song))
        assertEquals(plain, OnlineLyricsRules.pick(listOf(other, live, plain), song))
        assertNull(OnlineLyricsRules.pick(listOf(other, live), song))
    }

    @Test(expected = IOException::class) fun `a reply that isn't one is a failure`() { OnlineLyricsRules.one("<html>") }

    @Test fun `what's kept reads back`() {
        val e = Entry("Tide", "The Gulls", 200.0, syncedLyrics = "[00:01.00]a")
        assertEquals(e, OnlineLyricsRules.one(OnlineLyricsRules.text(e)))
    }
}
