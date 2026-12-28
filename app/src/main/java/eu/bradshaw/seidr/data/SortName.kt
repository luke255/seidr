package eu.bradshaw.seidr.data

/**
 * What a name is sorted by (pure, tested): without a "The" in front, so The Beatles are under B.
 * What's shown never changes. Linux has the same rules (`sort_name.rs`).
 */
object SortName {
    /** Navidrome's own list, until the server has said its ([listen]). */
    const val DEFAULT = "The El La Los Las Le Les Os As O A"

    @Volatile private var articles: Set<String> = read(DEFAULT)

    /** The server's list of words not to sort by (`ignoredArticles`, spaces between). Null: it didn't say. An empty one means none. */
    fun listen(said: String?) { articles = read(said ?: DEFAULT) }

    private fun read(words: String) = words.split(' ').filter { it.isNotBlank() }.mapTo(HashSet()) { it.lowercase() }

    /** An album's, artist's or song's: nor by any punctuation it starts with ("...And Justice for All"). */
    fun title(name: String): String = bare(playlist(bare(name)))

    /** A playlist's. People put a "!" or "_" in front of those to have them first, so that counts. */
    fun playlist(name: String): String {
        val trimmed = name.trimStart()
        val word = trimmed.takeWhile { !it.isWhitespace() }
        if (word.lowercase() !in articles) return name
        // "The The" is under T, and a band called just "A" under A.
        return trimmed.drop(word.length).trimStart().ifEmpty { name }
    }

    /** All punctuation ("!!!") stays as it is. Symbols aren't punctuation: "$" may well be an S. */
    private fun bare(name: String): String = name.dropWhile { it.isWhitespace() || it.category in PUNCTUATION }.ifEmpty { name }

    private val PUNCTUATION = setOf(
        CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION,
        CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION, CharCategory.OTHER_PUNCTUATION,
    )
}

/** [nameOrder] for albums, artists and songs, going by [SortName.title]. */
fun <T> titleOrder(name: (T) -> String): Comparator<T> = remembering(name, SortName::title)

/** [nameOrder] for playlists, going by [SortName.playlist]. */
fun <T> playlistOrder(name: (T) -> String): Comparator<T> = remembering(name, SortName::playlist)

/** A sort asks for each name many times over. */
private fun <T> remembering(name: (T) -> String, by: (String) -> String): Comparator<T> {
    val known = HashMap<String, String>()
    return nameOrder { t -> name(t).let { n -> known.getOrPut(n) { by(n) } } }
}
