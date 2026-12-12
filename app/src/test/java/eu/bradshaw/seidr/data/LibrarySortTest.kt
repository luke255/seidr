package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Album
import eu.bradshaw.seidr.data.api.Artist
import eu.bradshaw.seidr.data.api.Playlist
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySortTest {
    private val playlists = listOf(
        Playlist("old", name = "Zed", created = "2020-01-01T00:00:00Z", changed = "2026-01-01T00:00:00Z"),
        Playlist("new", name = "alpha", created = "2026-06-01T00:00:00Z", changed = "2026-06-01T00:00:00Z"),
        Playlist("mid", name = "Mid", created = "2024-01-01T00:00:00Z", changed = "2024-01-01T00:00:00Z"),
    )
    private fun ms(iso: String) = java.time.Instant.parse(iso).toEpochMilli()
    private fun ids(l: List<Playlist>) = l.map { it.id }
    private fun keys(l: List<Listed>) = l.map { it.key }
    private val loved = listOf(Stock.LOVED)

    @Test fun recentIsLastPlayedThenNeverPlayedByName() {
        val played = mapOf("old" to ms("2026-11-01T00:00:00Z"))
        assertEquals(listOf("old", "new", "mid"), ids(PlaylistSort.RECENT.sort(playlists, played)))
        // Never played: A–Z, not by creation date.
        assertEquals(listOf("new", "mid", "old"), ids(PlaylistSort.RECENT.sort(playlists, emptyMap())))
    }

    @Test fun lovedGoesWhereItsNewestPlayOrLovePlacesIt() {
        val last = "2025-01-01T00:00:00Z"
        val played = mapOf("new" to ms("2026-06-01T00:00:00Z"), "mid" to ms("2024-01-01T00:00:00Z"))
        assertEquals(listOf("new", "loved", "mid", "old"), keys(PlaylistSort.RECENT.sort(playlists, played, loved, last)))
        assertEquals(listOf("new", "old", "loved", "mid"), keys(PlaylistSort.UPDATED.sort(playlists, emptyMap(), loved, last)))
    }

    @Test fun builtInOnesHeadNameAndCustomInTheirOwnOrder() {
        val some = setOf(Stock.HOT, Stock.LOVED, Stock.ANTHEMS)
        assertEquals(listOf("loved", "anthems", "hot", "new", "mid", "old"), keys(PlaylistSort.NAME.sort(playlists, emptyMap(), some, null)))
        assertEquals(listOf("loved", "old", "new", "mid"), keys(PlaylistSort.CUSTOM.sort(playlists, emptyMap(), loved, null)))
    }

    @Test fun builtInOnesMadeFromPlaysGoByTheirOwnLastPlay() {
        val played = mapOf("hot" to ms("2026-07-01T00:00:00Z"), "new" to ms("2026-06-01T00:00:00Z"), "mid" to ms("2024-01-01T00:00:00Z"))
        // Never played: after what has been, before the rest.
        assertEquals(
            listOf("hot", "new", "loved", "mid", "anthems", "old"),
            keys(PlaylistSort.RECENT.sort(playlists, played, setOf(Stock.LOVED, Stock.ANTHEMS, Stock.HOT), "2025-01-01T00:00:00Z")),
        )
        // Every play changes them.
        assertEquals(listOf("hot", "new", "old", "mid"), keys(PlaylistSort.UPDATED.sort(playlists, emptyMap(), setOf(Stock.HOT), null)))
    }

    private val albums = listOf(
        Album("b2", name = "Second", artist = "Beta", year = 2001, playCount = 5),
        Album("a1", name = "Only", artist = "alpha", year = 2001, playCount = 5),
        Album("b1", name = "First", artist = "Beta", year = 2001),
    )

    @Test fun albumTiesFallThroughArtistThenAlbum() {
        assertEquals(listOf("a1", "b1", "b2"), AlbumSort.YEAR.sort(albums).map { it.id })
        assertEquals(listOf("a1", "b2", "b1"), AlbumSort.PLAYS.sort(albums).map { it.id })
        assertEquals(listOf("a1", "b1", "b2"), AlbumSort.ARTIST.sort(albums).map { it.id })
    }

    @Test fun artistPlaysAreTheirAlbums() {
        val artists = listOf(Artist("x", name = "X"), Artist("y", name = "Y"))
        val plays = ArtistSort.plays(listOf(Album("1", artistId = "y", playCount = 2), Album("2", artistId = "y", playCount = 2), Album("3", artistId = "x", playCount = 3)))
        assertEquals(listOf("y", "x"), ArtistSort.PLAYS.sort(artists) { plays }.map { it.id })
    }

    @Test fun oldHomeChoiceCarriesOver() {
        assertEquals(PlaylistSort.NAME, PlaylistSort.of(null, PlaylistSort.NAME))
        assertEquals(PlaylistSort.UPDATED, PlaylistSort.of("updated", PlaylistSort.NAME))
    }
}
