package eu.bradshaw.seidr.connect

import eu.bradshaw.seidr.data.Profile

/** Music sent here by another device of the account that's in use: it needn't put anyone away. Pure. */
object OwnMusic {
    /**
     * Whether [now], who's using this device, stays while [login]'s music plays. Only for their own, on a line under the
     * account's own key. Not while it's [asking] who's there, or would for a code ([locked]): then it plays without anyone's
     * library behind it. Nor for a sender that isn't a person with a device (Home Assistant's `open`, or `once`).
     */
    fun staysInUse(now: Profile, login: GuestLogin, asking: Boolean, locked: Boolean): Boolean =
        !asking && !locked && !login.open && !login.once && !now.guest && login.config.kidOf == now.kidOf &&
            login.config.username.trim().equals(now.username.trim(), ignoreCase = true)
}
