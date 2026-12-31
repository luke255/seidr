package eu.bradshaw.seidr.connect

import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.data.ServerConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnMusicTest {
    private val alice = Profile(url = "http://home", username = "alice", password = "x")
    private fun from(name: String, kidOf: String? = null, once: Boolean = false, open: Boolean = false) =
        GuestLogin(ServerConfig("http://away", name, "x", kidOf), "Phone", null, "s", once = once, open = open)
    private fun stays(now: Profile, login: GuestLogin, asking: Boolean = false, locked: Boolean = false) = OwnMusic.staysInUse(now, login, asking, locked)

    @Test fun `their own music puts nobody away, whichever address it came with`() {
        assertTrue(stays(alice, from("alice")))
        assertTrue(stays(alice, from(" Alice ")))
        val kid = alice.copy(username = "robin", kidOf = "alice")
        assertTrue(stays(kid, from("robin", kidOf = "alice")))
    }

    @Test fun `someone else's does`() {
        assertFalse(stays(alice, from("bob")))
        assertFalse(stays(alice, from("alice", kidOf = "bob")))
        assertFalse(stays(alice.copy(guest = true, kidOf = "bob"), from("alice", kidOf = "bob")))
    }

    @Test fun `nor is anyone's library opened behind the picker or a code`() {
        assertFalse(stays(alice, from("alice"), asking = true))
        assertFalse(stays(alice, from("alice"), locked = true))
    }

    @Test fun `Home Assistant's keeps to itself`() {
        assertFalse(stays(alice, from("alice", open = true)))
        assertFalse(stays(alice, from("alice", once = true)))
    }
}
