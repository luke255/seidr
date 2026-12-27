package eu.bradshaw.seidr.data

import eu.bradshaw.seidr.connect.ConnectKeys
import eu.bradshaw.seidr.data.LockReset.May
import eu.bradshaw.seidr.data.api.Playlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The table in the design, row by row: who might try to take a lock off, and what stops them. */
class LockResetTest {
    private val day = 24 * 60 * 60_000L
    private val now = 1_800_000_000_000L
    private fun key() = ConnectKeys.newKeyPair().public.encoded
    private val tv = key()
    private val lukesPhone = key()
    private val hollysTablet = key()
    private val samsTablet = key()
    private val malloryPhone = key()

    private fun list(owner: String, vararg devices: ByteArray, at: Long = now) = Playlist(
        id = "p-$owner", name = "Seidr: Profile", owner = owner, public = true,
        comment = SyncedRules.encode(SyncedComment(SyncedDoc(set = devices.foldIndexed(emptyMap()) { i, set, k -> DeviceKeys.put(set, "$owner$i", ConnectKeys.fingerprint(k), at) }))),
    )
    private val lists = listOf(list("Luke", tv, lukesPhone), list("holly", tv, hollysTablet), list("sam", tv, samsTablet), list("mallory", malloryPhone))

    private fun profile(user: String, kidOf: String? = null, guest: Boolean = false) = Profile(url = "http://nd", username = user, password = "pw", kidOf = kidOf, guest = guest)
    private val luke = profile("luke")
    private val holly = profile("Holly", kidOf = "luke")
    private val sam = profile("sam", kidOf = "luke")
    private val guest = profile("guest", kidOf = "luke", guest = true)

    private fun opens(locked: Profile, user: String, key: ByteArray, at: Long = now) = LockReset.mayOpen(locked, user, key, lists, at)

    @Test fun `your own device, or the grown-up's who added you`() {
        assertTrue(opens(luke, "Luke", lukesPhone))
        assertTrue(opens(holly, "holly ", hollysTablet))
        assertTrue(opens(holly, "luke", lukesPhone))
    }

    @Test fun `somebody on the Wi-Fi is in nobody's list`() {
        val stranger = key()
        for (user in listOf("luke", "holly", "mallory", "")) for (who in listOf(luke, holly)) assertFalse(opens(who, user, stranger))
        // Nor would this device say a word to one that only claims to be the TV.
        assertFalse(LockReset.isKnown(lists, stranger, now))
        assertTrue(LockReset.isKnown(lists, tv, now))
    }

    @Test fun `somebody else on the server is only in their own list`() {
        assertFalse(opens(luke, "mallory", malloryPhone))
        assertFalse(opens(luke, "luke", malloryPhone))
        assertFalse(opens(holly, "luke", malloryPhone))
    }

    @Test fun `a kid's second device opens the kid's lock and nobody else's`() {
        assertTrue(opens(holly, "holly", hollysTablet))
        assertFalse(opens(luke, "holly", hollysTablet))
        assertFalse(opens(luke, "luke", hollysTablet))
        assertFalse(opens(sam, "holly", hollysTablet))
        assertFalse(opens(sam, "sam", hollysTablet))
    }

    @Test fun `a grown-up who isn't the one who added them can't`() {
        assertFalse(opens(profile("holly", kidOf = "anna"), "luke", lukesPhone))
        // Where they signed in themselves, nobody here knows whose kid they are.
        assertFalse(opens(profile("holly"), "luke", lukesPhone))
        assertTrue(opens(profile("holly"), "holly", hollysTablet))
    }

    @Test fun `a device not heard of for three months doesn't count`() {
        assertTrue(opens(luke, "luke", lukesPhone, now + 89 * day))
        assertFalse(opens(luke, "luke", lukesPhone, now + 90 * day))
        assertFalse(LockReset.isKnown(lists, tv, now + 90 * day))
    }

    @Test fun `the guest account allows nothing, and its own lock is for the grown-up`() {
        assertTrue(opens(guest, "luke", lukesPhone))
        // A list somebody wrote for it by hand: everyone has its login.
        assertFalse(LockReset.mayOpen(guest, "guest", malloryPhone, lists + list("guest", malloryPhone), now))
        for (anyones in listOf(true, false)) assertEquals(May.NO, LockReset.mayAllow(guest, asking = false, anyones))
    }

    @Test fun `only who's using a device can allow anything from it`() {
        assertEquals(May.YES, LockReset.mayAllow(luke, asking = false, anyones = false))
        assertEquals(May.YES, LockReset.mayAllow(holly, asking = false, anyones = false))
        assertEquals(May.NO, LockReset.mayAllow(null, asking = false, anyones = false))
        // At a lock, or the picker.
        assertEquals(May.NO, LockReset.mayAllow(holly, asking = true, anyones = false))
    }

    @Test fun `where anyone can say they're Luke, it takes Luke's password`() {
        assertEquals(May.PASSWORD, LockReset.mayAllow(luke, asking = false, anyones = true))
        assertEquals(May.NO, LockReset.mayAllow(luke, asking = true, anyones = true))
        // A TV asks unless told not to, and a phone or tablet once it's told to.
        assertTrue(LockReset.anyones(asksByItself = true, choice = null))
        assertTrue(LockReset.anyones(asksByItself = false, choice = true))
        // Told not to by a kid who picked Luke, for all this device knows.
        assertTrue(LockReset.anyones(asksByItself = true, choice = false))
        assertTrue(LockReset.anyones(asksByItself = false, choice = false))
        assertFalse(LockReset.anyones(asksByItself = false, choice = null))
    }

    @Test fun `the locked device has to be one the account's on`() {
        assertTrue(LockReset.isWhere(lists, "holly", "luke", "holly0", tv, now))
        assertFalse(LockReset.isWhere(lists, "holly", "luke", "holly0", malloryPhone, now))
        // The guest account keeps no list.
        assertTrue(LockReset.isWhere(lists, "guest", "luke", "Luke0", tv, now))
        assertFalse(LockReset.isWhere(lists, "guest", "luke", "Luke0", hollysTablet, now))
        // Its key, by another device's id.
        assertFalse(LockReset.isWhere(lists, "holly", "luke", "holly1", tv, now))
    }

    @Test fun `who it says can help`() {
        assertEquals(listOf("luke"), LockReset.who(luke, listOf(luke)))
        assertEquals(listOf("Holly", "luke"), LockReset.who(holly, listOf(holly)))
        assertEquals(listOf("luke"), LockReset.who(guest, listOf(guest, luke)))
        // Nobody could vouch for this one.
        assertEquals(emptyList<String>(), LockReset.who(guest, listOf(guest)))
        assertEquals(emptyList<String>(), LockReset.who(guest, listOf(guest, luke.copy(pool = "other"))))
    }
}
