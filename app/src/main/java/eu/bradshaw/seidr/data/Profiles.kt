package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.SubsonicClient
import eu.bradshaw.seidr.data.db.Pools
import kotlinx.serialization.Serializable

/**
 * An account signed in on this device. Several can be; one is active at a time
 * (`Settings.active`), and everyone on the same server shares its [pool] of
 * downloaded files, each with their own claims on them.
 */
@Serializable
data class Profile(
    val pool: String = Pools.MAIN,
    val url: String,
    val username: String,
    val password: String,
    /** A kid's or the guest's account: the grown-up whose lists it goes by (see [ServerConfig.kidOf]). */
    val kidOf: String? = null,
    /** The shared guest account: a kid's rules, and read-only. At most one per grown-up. */
    val guest: Boolean = false,
    val lastUsed: Long = 0,
    /** The username as the server spells it (`Accounts.refresh`); [username] stays as it was typed, which signs in just the same. */
    val spelling: String? = null,
) {
    /** What to call them on screen. */
    val name: String get() = spelling ?: username

    /** Who this is to everything kept per account: the same person on the same server, whatever address it's reached at. */
    val id: String get() = idOf(pool, username)

    /**
     * Whose settings and favourites (`Settings.own`) are whose on this device: the username, as it was before one could
     * have accounts of the same name on two servers. Anyone's on a server added after the first has the server in it.
     */
    val userKey: String get() = if (pool == Pools.MAIN) username.trim().lowercase() else id

    /** [id] as a file name. */
    val key: String get() = keyOf(id)

    val config: ServerConfig get() = ServerConfig(url, username, password, kidOf, guest)

    companion object {
        fun idOf(pool: String, username: String) = pool + "|" + username.trim().lowercase()
        fun keyOf(id: String) = SubsonicClient.md5(id)
    }
}

/** What can be said about a list of profiles without Android: `ProfilesTest` pins it down. */
object ProfileRules {
    /** Adds [p], or updates the account it already is (a new password or address, say). */
    fun put(all: List<Profile>, p: Profile): List<Profile> =
        if (all.any { it.id == p.id }) all.map { if (it.id == p.id) p else it } else all + p

    /** [now], plus those of [before] (accounts that couldn't be read for a while) that nobody has [removed] since. */
    fun recovered(now: List<Profile>, before: List<Profile>, removed: Set<String>): List<Profile> {
        val here = now.mapTo(HashSet()) { it.id }
        return now + before.filter { it.id !in here && it.id !in removed }
    }

    /** The kids and guest [grownUp] looks after here. */
    fun under(all: List<Profile>, grownUp: Profile): List<Profile> =
        if (grownUp.kidOf != null) emptyList()
        else all.filter { it.pool == grownUp.pool && it.kidOf?.trim().equals(grownUp.username.trim(), ignoreCase = true) && it.id != grownUp.id }

    /**
     * Where the pref called [name] belongs now, if it was [p]'s by username alone ("theme:sam", "sam", "sam/<playlist>")
     * and theirs has the server in it ([Profile.userKey]). Null: it stays as it is.
     */
    fun ownName(p: Profile, name: String): String? {
        val was = p.username.trim().lowercase()
        if (p.userKey == was) return null
        val m = Regex("(^|.*?:)${Regex.escape(was)}($|[:/].*)").matchEntire(name) ?: return null
        return m.groupValues[1] + p.userKey + m.groupValues[2]
    }

    /** Grown-ups first, then kids, then the guest; otherwise in the order they were added. */
    fun shown(all: List<Profile>): List<Profile> = all.sortedBy { if (it.guest) 2 else if (it.kidOf != null) 1 else 0 }

    /**
     * Which pool a server at [url] uses, when its address alone can say: one seen
     * before ([known], address to pool). Null: ask the server itself (see `Account.poolFor`).
     */
    fun poolByUrl(known: Map<String, String>, url: String): String? = known[urlKey(url)]

    fun urlKey(url: String) = url.trim().trimEnd('/').lowercase()

    /**
     * The username in use, lowercased: whose playlists are their own. The server says who owns one by name alone, so never
     * compare that with a [Profile.userKey]. [guest]: whose music this device plays, signed out.
     */
    fun nameInUse(signedIn: ServerConfig?, guest: ServerConfig?): String? = (signedIn ?: guest)?.username?.trim()?.lowercase()

    /** An id for a server not seen before. */
    fun newPool(used: Set<String>): String =
        if (Pools.MAIN !in used) Pools.MAIN else generateSequence(2) { it + 1 }.map { "s$it" }.first { it !in used }

    /**
     * Whether a sample of downloaded files is this server's: [found] of [asked]
     * were there with the same id and size. Ids are random on Navidrome but count
     * up from 1 on some servers, so the sizes matter, and one match isn't enough
     * unless it was all there was.
     */
    fun sameServer(asked: Int, found: Int): Boolean = asked > 0 && found * 2 > asked
}
