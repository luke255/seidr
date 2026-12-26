package eu.bradshaw.seidr.connect

/**
 * The keys other devices are known by, as fingerprints under their ids. An id is in its device's
 * advert, for anything near to copy, so a login only goes unasked to the key that goes with it.
 */
internal class HostKeys(private val read: (id: String) -> String?, private val write: (id: String, fingerprint: String) -> Unit) {
    fun knows(id: String) = read(id) != null

    /** It's the device it says it is. One never met can't show that. */
    fun isIt(id: String, hostKey: ByteArray) = read(id) == ConnectKeys.fingerprint(hostKey)

    /**
     * It isn't who it was, so something may be posing as it to be sent a login. One never met
     * isn't: picked by hand it's taken on trust, as a code to compare every time anyone plays on a new TV was more than it's worth.
     */
    fun changed(id: String, hostKey: ByteArray) = knows(id) && !isIt(id, hostKey)

    fun remember(id: String, hostKey: ByteArray) = write(id, ConnectKeys.fingerprint(hostKey))

    /** [remember], unless it's known by another: for that, someone compares a code. */
    fun learn(id: String, hostKey: ByteArray) { if (!knows(id)) remember(id, hostKey) }
}
