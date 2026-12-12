package eu.bradshaw.seidr.ui

import eu.bradshaw.seidr.data.api.Song
import eu.bradshaw.seidr.ui.components.TopSong
import eu.bradshaw.seidr.ui.components.topSongs
import org.junit.Assert.assertEquals
import org.junit.Test

class TopSongsTest {
    private fun song(id: String, plays: Long?, artist: String = "Someone") =
        Song(id = id, title = "Song $id", artist = artist, playCount = plays)

    private fun List<TopSong>.titles() = map { it.title.removePrefix("Song ") }

    @Test fun mostPlayedFirstAndFiveAtMost() {
        val songs = listOf(song("a", 1), song("b", 9), song("c", 4), song("d", 4), song("e", 7), song("f", 2), song("g", null))
        assertEquals(listOf("b", "e", "c", "d", "f"), topSongs(songs).titles())
    }

    @Test fun nothingWhenTooFewHavePlays() {
        assertEquals(emptyList<TopSong>(), topSongs(listOf(song("a", 3), song("b", 1), song("c", 0), song("d", null))))
    }

    @Test fun aSongInThePlaylistTwiceCountsOnce() {
        val songs = listOf(song("a", 5), song("a", 5), song("b", 2), song("c", 1))
        assertEquals(listOf("a", "b", "c"), topSongs(songs).titles())
    }

    @Test fun onlySongsAKidMaySeeByTitle() {
        val songs = listOf(song("a", 9), song("b", 8), song("c", 7), song("d", 6))
        assertEquals(listOf("b", "c", "d"), topSongs(songs, shows = { it != "a" }).titles())
        assertEquals(emptyList<TopSong>(), topSongs(songs, shows = { it == "b" || it == "c" }))
    }

    @Test fun anAlbumsOwnArtistIsLeftOut() {
        val songs = listOf(song("a", 3, "The Band"), song("b", 2, "the band"), song("c", 1, "The Band feat. A Guest"))
        assertEquals(listOf(null, null, "The Band feat. A Guest"), topSongs(songs, by = "The Band").map { it.artist })
    }
}
