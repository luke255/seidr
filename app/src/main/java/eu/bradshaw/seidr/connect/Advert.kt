package eu.bradshaw.seidr.connect

/** What a device's advert says of whose it is, both ways (pure, tested). Anyone near can read one, and write one. */
internal object Advert {
    /**
     * [own]: of the account in use. [lent]: of the one that was, while this plays for somebody else: whoever it belongs to
     * still finds it, and can have it back. [open]: anyone may play here. [welcoming]: nobody's using it, the account picker's up.
     * [forgot]: somebody at its lock has forgotten the code (`LockCall`), which only ever goes with [open].
     */
    fun of(own: OwnKeys?, lent: OwnKeys?, signedIn: Boolean, open: Boolean, welcoming: Boolean, forgot: Boolean = false): Map<String, String> = buildMap {
        (own ?: lent.takeIf { !signedIn })?.let { put("a", it.tag) }
        if (open) put("g", "1")
        if (signedIn && !welcoming) put("u", "1")
        if (forgot && open) put("f", "1")
    }

    /** [OLD]: this person's own, from before [OwnKeys] ([Peer.old]). */
    enum class Whose { OWN, GUEST, OLD }

    /** Whose the device saying [a] and [g] is to someone with [own] and [oldTag]; null: nothing to do with them. */
    fun whose(a: String?, g: String?, own: OwnKeys?, oldTag: String): Whose? = when {
        a != null && a == own?.tag -> Whose.OWN
        g == "1" -> Whose.GUEST
        a != null && a == oldTag -> Whose.OLD
        else -> null
    }
}
