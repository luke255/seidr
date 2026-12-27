package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.data.api.Playlist
import eu.bradshaw.seidr.share.ShareRules

/**
 * Who may take a forgotten code's lock off from another device (pure, tested): one in use as the same account, or as the
 * grown-up who added it. Whose a device is, only the server's lists say ([DeviceKeys]).
 */
object LockReset {
    /** Who can take [locked]'s lock off from elsewhere, by username, the account itself first. [here]: everyone signed in on the device it's locked on. */
    fun who(locked: Profile, here: List<Profile>): List<String> {
        val grownUp = locked.kidOf?.trim()?.takeIf { it.isNotEmpty() }
        // The guest account keeps no list, so the only one that can vouch for a device it's on is the grown-up's, if they're on it too.
        if (locked.guest) return listOfNotNull(grownUp?.takeIf { g -> here.any { it.pool == locked.pool && ShareRules.same(it.username, g) } })
        return listOfNotNull(locked.username.trim(), grownUp)
    }

    /** The locked device: whether somebody in use as [user], on the device whose key is [key], may take [locked]'s lock off. */
    fun mayOpen(locked: Profile, user: String, key: ByteArray, lists: List<Playlist>, now: Long): Boolean {
        val theirs = !locked.guest && ShareRules.same(user, locked.username)
        val grownUps = locked.kidOf != null && ShareRules.same(user, locked.kidOf)
        return (theirs || grownUps) && DeviceKeys.isTheirs(lists, user, null, key, now)
    }

    /** The other device. */
    enum class May {
        YES,
        /** Nobody's in use, or the picker or a lock is up, or it's the guest account. */
        NO,
        /** It asks who's listening, and anyone could say they're this account: it has no lock here. */
        LOCK_FIRST,
    }

    /** Whether this device may take locks off elsewhere for [me], who's using it. [asks]: `Accounts.asks`; [locked]: [me] has a lock here. */
    fun mayAllow(me: Profile?, asking: Boolean, asks: Boolean, locked: Boolean): May = when {
        me == null || me.guest || asking -> May.NO
        asks && !locked -> May.LOCK_FIRST
        else -> May.YES
    }

    /** The other device: whether [key] is one the server knows at all. If not, it isn't told who's asking. */
    fun isKnown(lists: List<Playlist>, key: ByteArray, now: Long): Boolean = DeviceKeys.owners(lists, key, now).isNotEmpty()

    /**
     * The other device, in use as [me]: whether the device with [key] can be the one [account] is locked on. The guest
     * account keeps no list, so being one of [me]'s own does as well.
     */
    fun isWhere(lists: List<Playlist>, account: String, me: String, key: ByteArray, now: Long): Boolean =
        DeviceKeys.isTheirs(lists, account, null, key, now) || DeviceKeys.isTheirs(lists, me, null, key, now)
}
