package eu.bradshaw.seidr.connect

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostKeysTest {
    private val kept = mutableMapOf<String, String>()
    private val keys = HostKeys(kept::get, kept::put)
    private val tv = ConnectKeys.newKeyPair().public.encoded
    private val impostor = ConnectKeys.newKeyPair().public.encoded

    @Test
    fun anIdAloneShowsNothing() {
        // Picked by hand it's trusted the first time, but nothing's sent to it unasked.
        assertFalse(keys.changed("tv", impostor))
        assertFalse(keys.isIt("tv", impostor))
    }

    @Test
    fun onceKnownOnlyItsKeyWillDo() {
        keys.learn("tv", tv)
        assertTrue(keys.isIt("tv", tv))
        assertFalse(keys.isIt("tv", impostor))
        assertTrue(keys.changed("tv", impostor))
        // What answers later can't take its place without a code compared.
        keys.learn("tv", impostor)
        assertTrue(keys.isIt("tv", tv))
        keys.remember("tv", impostor)
        assertTrue(keys.isIt("tv", impostor))
    }
}
