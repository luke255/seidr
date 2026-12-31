package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Playlist
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Playlist folders. A folder is a smart playlist matching any of the playlists in
 * it, with [FolderRules.MARK] as its comment, so it plays (and downloads) as all
 * of them together in any app. Its rules are the only record of what's in it.
 *
 * One marked [FolderRules.PLAIN] is the same thing on the server, but only there to keep
 * playlists together: Seiðr doesn't play it, or show its songs.
 *
 * On the server a playlist in a folder is named with its path ("Decades - 90s - Alt"),
 * for other apps' sake. That's only a label: Seiðr takes off the folder's own name
 * where it's there, and a playlist renamed elsewhere is still in its folder.
 */

/** Reading and changing one folder's rules. Pure, so it's unit-tested. */
object FolderRules {
    /** A folder's comment. A smart playlist of playlists without it is just that. */
    const val MARK = "Seidr: folder"
    /** The comment of one that isn't played as a whole. */
    const val PLAIN = "Seidr: plain folder"
    fun mark(combined: Boolean) = if (combined) MARK else PLAIN
    /** Between a folder's name and its playlists' in the server's names. */
    const val SEPARATOR = " - "

    private fun rule(id: String) = Rule(SmartOp.IN_PLAYLIST.key, SmartField.PLAYLIST.key, JsonPrimitive(id))

    private fun idOf(n: RuleNode): String? = (n as? Rule)
        ?.takeIf { it.op == SmartOp.IN_PLAYLIST.key && it.field.equals(SmartField.PLAYLIST.key, ignoreCase = true) }
        ?.let { (it.value as? JsonPrimitive)?.takeIf { v -> v.isString }?.content }

    /** The ids of what's in the folder [p], or null if it isn't one. */
    fun children(p: NdPlaylist): List<String>? =
        if (p.comment?.trim().let { it == MARK || it == PLAIN }) p.rules?.let(::children) else null

    fun children(rules: JsonObject): List<String>? =
        SmartRules.parse(rules)?.root?.takeIf { it.any }?.items?.mapNotNull(::idOf)?.distinct()

    /** A new folder's rules. Navidrome refuses an empty one, so [ids] can't be. */
    fun of(ids: List<String>): JsonObject = SmartCriteria(RuleGroup(true, ids.map(::rule))).toJson()

    /** [rules] with [old] (if given, and there) replaced by [ids], those already there left where they are. */
    fun replace(rules: JsonObject, old: String?, ids: List<String>): JsonObject {
        val c = SmartRules.parse(rules)?.takeIf { it.root.any } ?: return rules
        val items = c.root.items
        val have = items.mapNotNull(::idOf).toSet() - setOfNotNull(old)
        val new = ids.filter { it !in have }.map(::rule)
        val at = items.indexOfFirst { old != null && idOf(it) == old }.let { if (it < 0) items.size else it }
        val next = items.take(at) + new + items.drop(at).filter { old == null || idOf(it) != old }
        // Never empty: the folder itself goes first (see FolderTree.emptied).
        return if (next.isEmpty()) rules else c.copy(root = c.root.copy(items = next)).toJson()
    }

    /**
     * The playlists [id]'s songs come from: itself, unless its rules only name others. [rules]: every playlist's that's there,
     * none for an ordinary one. Null if what's in it now doesn't say what will be: rules that go by playlists in some other
     * way, a limit, or chance.
     */
    fun madeOf(rules: Map<String, JsonObject?>, id: String): Set<String>? {
        val all = HashSet<String>()
        val seen = HashSet<String>()
        val next = ArrayDeque(listOf(id))
        while (next.isNotEmpty()) {
            val one = next.removeLast()
            if (!seen.add(one)) continue
            val own = rules[one]
            val named = own?.let(::onlyNames)
            if (named != null) { next += named; continue }
            if (own != null) {
                val text = own.toString().lowercase()
                if ("inplaylist" in text || "random" in text) return null
            }
            all += one
        }
        return all
    }

    private fun onlyNames(rules: JsonObject): List<String>? {
        val c = SmartRules.parse(rules)?.takeIf { it.root.any && it.limit == null } ?: return null
        if (c.extra.keys.any { it !in setOf("order", "sort", "name", "comment") }) return null
        return c.root.items.map { idOf(it) ?: return null }
    }

    fun add(rules: JsonObject, id: String): JsonObject = replace(rules, null, listOf(id))
    fun remove(rules: JsonObject, id: String): JsonObject = replace(rules, id, emptyList())
}

/**
 * Which playlist is in which folder, among [lists] (as the server names them), going by
 * each folder's [listed] ids. Every playlist has one folder at most and there are no
 * loops, whatever the rules say: other apps can write those too. [chosen]: those with a
 * picture somebody gave them, rather than the server's mosaic.
 */
class FolderTree(lists: List<Playlist>, listed: Map<String, List<String>>, private val chosen: Set<String> = emptySet()) {
    private val byId = lists.associateBy { it.id }
    /** What each folder's rules name that's really there. */
    private val named: Map<String, List<String>> = listed.filterKeys { it in byId }.mapValues { (f, ids) ->
        ids.filter { it != f && byId[it]?.owner?.lowercase() == byId.getValue(f).owner?.lowercase() && it in byId }
    }
    private val parents = HashMap<String, String>()
    private val inside: Map<String, List<String>>

    init {
        val order = lists.map { it.id }.filter { it in named }
        for (p in lists) {
            // In several: the one it's named after, else the first.
            val f = holders(p.id).sortedBy { order.indexOf(it) }.sortedByDescending { p.name.startsWith(prefix(it)) }
                .firstOrNull { it != p.id && p.id !in chain(it) } ?: continue
            parents[p.id] = f
        }
        inside = named.mapValues { (f, ids) -> ids.filter { parents[it] == f } }
    }

    val isEmpty: Boolean get() = named.isEmpty()
    val folders: Set<String> get() = named.keys
    fun isFolder(id: String) = id in named
    /** The picture chosen for [id], or for the nearest folder it's in that has one. Null: its mosaic will do. */
    fun picture(id: String): String? = chain(id).firstOrNull { it in chosen }?.let { byId[it]?.coverArt }
    /** Every playlist with a [picture]. */
    val pictured: Set<String> by lazy { byId.keys.filterTo(HashSet()) { picture(it) != null } }

    /**
     * Its [picture] or cover, or for a folder without either, that of the first thing in it that has one.
     * Navidrome 0.66 can look for a new folder's before it has worked out its songs, and then
     * says for good that it has none.
     */
    fun cover(id: String): String? = picture(id) ?: byId[id]?.coverArt ?: descendants(id).firstNotNullOfOrNull { byId[it]?.coverArt }

    /** A folder that's only for keeping playlists together: not played, and its songs not shown. */
    fun isPlain(id: String) = isFolder(id) && byId[id]?.comment?.trim() == FolderRules.PLAIN
    operator fun get(id: String): Playlist? = byId[id]

    /** The folder [id] is in, or null at the top. */
    fun parent(id: String): String? = parents[id]
    fun children(folder: String): List<String> = inside[folder].orEmpty()
    /** Every folder whose rules name [id], which other apps can make more than one. */
    fun holders(id: String): List<String> = named.filterValues { id in it }.keys.toList()

    private fun chain(id: String): List<String> = generateSequence(id) { parents[it] }.toList()
    /** The folders [id] is in, innermost first. */
    fun ancestors(id: String): List<String> = chain(id).drop(1)
    /** Everything under [id], each folder before what's in it. */
    fun descendants(id: String): List<String> = children(id).flatMap { listOf(it) + descendants(it) }

    private fun prefix(folder: String) = byId[folder]?.name.orEmpty() + FolderRules.SEPARATOR
    /** What [id]'s name starts with on the server in [folder] (null: the top). */
    fun prefixIn(folder: String?): String = folder?.let(::prefix).orEmpty()

    /** [id]'s own name, without its folder's. */
    fun short(id: String): String {
        val name = byId[id]?.name.orEmpty()
        val folder = parents[id] ?: return name
        return name.removePrefix(prefix(folder)).ifBlank { name }
    }

    /**
     * Rows for picking from [choices]: what's [listed] at the top, in that order, and under each folder in
     * [open] what's in it. A folder with none of them in it isn't there.
     */
    fun rows(listed: List<String>, choices: Set<String>, open: Set<String>): List<FolderRow> {
        fun under(ids: List<String>, depth: Int): List<FolderRow> = ids.flatMap { id ->
            when {
                isFolder(id) -> if (descendants(id).none { it in choices }) emptyList()
                    else listOf(FolderRow(id, depth, folder = true)) + if (id in open) under(children(id), depth + 1) else emptyList()
                id in choices -> listOf(FolderRow(id, depth, folder = false))
                else -> emptyList()
            }
        }
        return under(listed.filter { parent(it) == null }, 0)
    }

    /** The folders [id] is in, outermost first ("Decades › 90s"), or null at the top. */
    fun path(id: String): String? = ancestors(id).ifEmpty { null }?.reversed()?.joinToString(" › ") { short(it) }

    /** The server names to write, so [id] is called [name] there and everything under it follows. */
    fun renames(id: String, name: String): List<Pair<String, String>> =
        listOfNotNull((id to name).takeIf { byId[id]?.name != name }) +
            children(id).flatMap { renames(it, name + FolderRules.SEPARATOR + short(it)) }

    /**
     * The folders with nothing left in them once [id] goes from [folder] (to [to]), innermost
     * first: a folder can't be empty, so they go too.
     */
    fun emptied(id: String, folder: String? = parent(id), to: String? = null): List<String> {
        val gone = mutableListOf<String>()
        var last = id
        var f = folder
        while (f != null && f != to && f !in gone && named[f].orEmpty().all { it == last }) {
            gone += f
            last = f
            f = parents[f]
        }
        return gone
    }

    /** Whether [id] can go in [folder]: not into itself, nor anything under it. */
    fun canMove(id: String, folder: String): Boolean = isFolder(folder) && folder != id && id !in ancestors(folder)

    /** Of [lists], those for a row of what was [last] played: what's in a folder counts once it's been played itself. */
    fun shelf(lists: List<Playlist>, last: Map<String, Long>): List<Playlist> = lists.filter { parent(it.id) == null || it.id in last }

    /** [last] played, with a folder as recent as the latest thing in it. */
    fun lastPlayed(last: Map<String, Long>): Map<String, Long> {
        if (isEmpty) return last
        val out = last.toMutableMap()
        for ((id, at) in last) ancestors(id).forEach { f -> out[f] = maxOf(out[f] ?: 0L, at) }
        return out
    }

    companion object {
        val NONE = FolderTree(emptyList(), emptyMap())
    }
}

/** One of [FolderTree.rows]: how many folders deep it is, and whether it's one itself. */
data class FolderRow(val id: String, val depth: Int, val folder: Boolean)
