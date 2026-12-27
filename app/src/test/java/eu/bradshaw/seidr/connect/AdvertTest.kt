package eu.bradshaw.seidr.connect

import eu.bradshaw.seidr.connect.Advert.Whose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdvertTest {
    private val account = ConnectKeys.account("robin", "pw")
    private val robin = ConnectKeys.own(account, ByteArray(32) { 1 })
    private val holly = ConnectKeys.own(ConnectKeys.account("holly", "pw"), ByteArray(32) { 2 })
    private val oldTag = ConnectKeys.oldTag(account)

    private fun seen(ad: Map<String, String>, by: OwnKeys?) = Advert.whose(ad["a"], ad["g"], by, if (by === holly) "" else oldTag)

    @Test
    fun oneInUseIsItsOwnersOnly() {
        val ad = Advert.of(robin, null, signedIn = true, open = false, welcoming = false)
        assertEquals(mapOf("a" to robin.tag, "u" to "1"), ad)
        assertEquals(Whose.OWN, seen(ad, robin))
        assertNull(seen(ad, holly))
    }

    /** A TV that's playing for a guest: its owner could neither see it nor take it back. */
    @Test
    fun onePlayingForSomebodyElseStaysInItsOwnersList() {
        val ad = Advert.of(null, robin, signedIn = false, open = false, welcoming = false)
        assertEquals(mapOf("a" to robin.tag), ad)
        assertEquals(Whose.OWN, seen(ad, robin))
        assertNull(seen(ad, holly))
    }

    /** Not known yet what the account's devices share: it says nothing, rather than less. */
    @Test
    fun oneThatDoesntKnowTheSecretYetIsNobodysOwn() {
        assertEquals(mapOf("u" to "1"), Advert.of(null, robin, signedIn = true, open = false, welcoming = false))
        val ad = Advert.of(robin, null, signedIn = true, open = true, welcoming = false)
        assertEquals(Whose.GUEST, seen(ad, null))
    }

    @Test
    fun atThePickerItsAnyones() {
        val ad = Advert.of(robin, null, signedIn = true, open = true, welcoming = true)
        assertEquals(mapOf("a" to robin.tag, "g" to "1"), ad)
        assertEquals(Whose.OWN, seen(ad, robin))
        assertEquals(Whose.GUEST, seen(ad, holly))
    }

    @Test
    fun aForgottenCodeShowsOnlyAtTheLock() {
        assertEquals("1", Advert.of(robin, null, signedIn = true, open = true, welcoming = true, forgot = true)["f"])
        assertNull(Advert.of(robin, null, signedIn = true, open = true, welcoming = true)["f"])
        assertNull(Advert.of(robin, null, signedIn = true, open = false, welcoming = false, forgot = true)["f"])
    }

    @Test
    fun oneFromBeforeIsSaidToNeedUpdating() {
        assertEquals(Whose.OLD, Advert.whose(oldTag, null, robin, oldTag))
        assertEquals(Whose.OLD, Advert.whose(oldTag, null, null, oldTag))
        // Open to anyone, it's played on as anyone's is.
        assertEquals(Whose.GUEST, Advert.whose(oldTag, "1", robin, oldTag))
        assertNull(Advert.whose(null, null, robin, oldTag))
    }
}
