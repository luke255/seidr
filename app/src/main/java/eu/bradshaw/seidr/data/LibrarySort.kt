package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Album
import eu.bradshaw.seidr.data.api.Artist
import eu.bradshaw.seidr.data.api.Playlist

// Library's and Home's orders, each remembered (see Settings). Ties fall
// through artist, then album (then track, for songs: see TrackSort).

/** Playlists, the same on Home's shelf and in Library. */
enum class PlaylistSort(val key: String) {
    /** Last played (or made) on this device; never-played ones after, A–Z. */
    RECENT("recent"),
    NAME("name"),
    /** Last changed on the server. */
    UPDATED("updated"),
    /** The server's own order. */
    CUSTOM("custom");

    /** [playlists] in this order. */
    fun sort(playlists: List<Playlist>, lastPlayed: Map<String, Long>): List<Playlist> {
        val byName = playlistOrder<Playlist> { it.name }
        return when (this) {
            RECENT -> playlists.sortedWith(compareByDescending<Playlist> { recency(it, lastPlayed) }.then(byName))
            NAME -> playlists.sortedWith(byName)
            UPDATED -> playlists.sortedWith(compareByDescending<Playlist> { epochMs(it.changed) }.then(byName))
            CUSTOM -> playlists
        }
    }

    /**
     * [playlists] in this order, with the built-in [stock] put in: first by name or the server's
     * order, else by when each was last played or changed. [lastLoved] (ISO) is when Loved last did;
     * the others change with every play, so by that they come first.
     */
    fun sort(playlists: List<Playlist>, lastPlayed: Map<String, Long>, stock: Collection<Stock>, lastLoved: String?): List<Listed> {
        val sorted = sort(playlists, lastPlayed).map { Listed.Server(it) }
        val built = stock.sorted().map { Listed.BuiltIn(it) }
        val loved = epochMs(lastLoved)
        return when (this) {
            NAME, CUSTOM -> built + sorted
            // Stable, so the built-in ones come before any level with them, and the rest keep their order.
            RECENT -> (built + sorted).sortedByDescending {
                when (it) {
                    is Listed.Server -> recency(it.playlist, lastPlayed)
                    is Listed.BuiltIn -> maxOf(lastPlayed[it.stock.key] ?: 0L, if (it.stock == Stock.LOVED) loved else 0L)
                }
            }
            UPDATED -> (built + sorted).sortedByDescending {
                when (it) {
                    is Listed.Server -> epochMs(it.playlist.changed)
                    is Listed.BuiltIn -> if (it.stock == Stock.LOVED) loved else Long.MAX_VALUE
                }
            }
        }
    }

    companion object {
        fun of(key: String?, default: PlaylistSort = RECENT) = entries.firstOrNull { it.key == key } ?: default
    }
}

/** A playlist in a list of them: the server's, or a built-in one. */
sealed interface Listed {
    /** Unique among both kinds. */
    val key: String
    data class Server(val playlist: Playlist) : Listed { override val key: String get() = playlist.id }
    data class BuiltIn(val stock: Stock) : Listed { override val key: String get() = stock.key }
}

enum class AlbumSort(val key: String) {
    NAME("name"), ARTIST("artist"), ADDED("added"), YEAR("year"), PLAYS("plays");

    fun sort(albums: List<Album>): List<Album> {
        val artist = titleOrder<Album> { it.artistLine }
        val name = titleOrder<Album> { it.name }
        val rest = artist.then(name)
        return albums.sortedWith(
            when (this) {
                NAME -> name.then(artist)
                ARTIST -> rest
                ADDED -> compareByDescending<Album> { it.created.orEmpty() }.then(rest)
                YEAR -> compareByDescending<Album> { it.year ?: 0 }.then(rest)
                PLAYS -> compareByDescending<Album> { it.playCount ?: 0L }.then(rest)
            }
        )
    }

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: NAME
    }
}

enum class ArtistSort(val key: String) {
    NAME("name"), ALBUMS("albums"), PLAYS("plays");

    /** [plays]: each artist's plays, by id (Navidrome counts per album, so it's the sum of theirs). */
    fun sort(artists: List<Artist>, plays: () -> Map<String?, Long>): List<Artist> {
        val name = titleOrder<Artist> { it.name }
        return when (this) {
            NAME -> artists.sortedWith(name)
            ALBUMS -> artists.sortedWith(compareByDescending<Artist> { it.albumCount }.then(name))
            PLAYS -> plays().let { p -> artists.sortedWith(compareByDescending<Artist> { p[it.id] ?: 0L }.then(name)) }
        }
    }

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: NAME

        /** Each album artist's plays: the sum of their albums'. */
        fun plays(albums: List<Album>): Map<String?, Long> =
            albums.groupBy { it.artistId }.mapValues { (_, a) -> a.sumOf { it.playCount ?: 0L } }
    }
}

private fun recency(p: Playlist, lastPlayed: Map<String, Long>): Long = lastPlayed[p.id] ?: 0L

internal fun epochMs(iso: String?): Long = iso?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
