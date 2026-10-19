package com.gathin.tvcompanion.tv

import com.gathin.tvcompanion.bridge.Reconnect

/** Where the TV is to the phone, as the link service sees it. */
enum class Presence {
    /** The bridge has let the phone in. */
    HOME,
    /** The bridge is not in, but has been for less than [Reconnect.AWAY_AFTER_MS]: keep trying. */
    SEARCHING,
    /**
     * Silent for longer, while the phone is still on the Wi-Fi it last reached the bridge over: the
     * TV is in standby, which takes its stick off the network. It comes back without a Wi-Fi change.
     */
    ASLEEP,
    /**
     * The bridge showed a certificate other than the pinned one, so the phone no longer tries it:
     * the TV is up, and the phone waits for the user to pair again. In place of searching and asleep.
     */
    CERT_CHANGED,
    /** Silent for longer, and the phone is on another Wi-Fi or none: it has left home. */
    AWAY,
}

/**
 * The [Presence] at [now] of a bridge that is in ([home]) or was last heard from at [lastHomeAt]
 * (the same clock as [now]). [network] is the phone's Wi-Fi network now and [homeNetwork] the one it
 * last reached the bridge over, both as `Network.getNetworkHandle()`; null when there is none.
 * [certChanged]: the bridge showed a certificate other than the pinned one. The phone leaving home
 * still counts then; the TV going quiet does not, since the phone has stopped asking it.
 */
fun presence(
    home: Boolean,
    lastHomeAt: Long,
    now: Long,
    network: Long?,
    homeNetwork: Long?,
    certChanged: Boolean = false,
): Presence {
    val p = when {
        home -> Presence.HOME
        !Reconnect.isAway(lastHomeAt, now) -> Presence.SEARCHING
        network != null && network == homeNetwork -> Presence.ASLEEP
        else -> Presence.AWAY
    }
    return if (certChanged && (p == Presence.SEARCHING || p == Presence.ASLEEP)) Presence.CERT_CHANGED else p
}
