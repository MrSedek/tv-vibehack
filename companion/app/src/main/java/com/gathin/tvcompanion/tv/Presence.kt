package com.gathin.tvcompanion.tv

import com.gathin.tvcompanion.bridge.Reconnect

/** Where the TV is to the phone, as the link service sees it. */
enum class Presence {
    /** The bridge has let the phone in. */
    HOME,
    /** The bridge is not in, but has been for less than [Reconnect.AWAY_AFTER_MS]: keep trying. */
    SEARCHING,
    /**
     * Silent for longer, or found silent before the link started, while the phone is on the home
     * Wi-Fi ([TvLink.isHomeWifi]): the TV is in standby, which takes its stick off the network. It
     * comes back without a Wi-Fi change.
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
 * (the same clock as [now]). [onHomeWifi]: the phone is on the home Wi-Fi now. [probedAsleep]: the
 * link was started because a probe had just found the bridge silent on the home Wi-Fi, so it is
 * asleep at once rather than given two minutes to answer; off the home Wi-Fi those two minutes
 * still count. [certChanged]: the bridge showed a certificate other than the pinned one. The phone
 * leaving home still counts then; the TV going quiet does not, since the phone has stopped asking it.
 */
fun presence(
    home: Boolean,
    lastHomeAt: Long,
    now: Long,
    onHomeWifi: Boolean,
    certChanged: Boolean = false,
    probedAsleep: Boolean = false,
): Presence {
    val p = when {
        home -> Presence.HOME
        probedAsleep && onHomeWifi -> Presence.ASLEEP
        !Reconnect.isAway(lastHomeAt, now) -> Presence.SEARCHING
        onHomeWifi -> Presence.ASLEEP
        else -> Presence.AWAY
    }
    return if (certChanged && (p == Presence.SEARCHING || p == Presence.ASLEEP)) Presence.CERT_CHANGED else p
}

/**
 * What a probe before the link starts makes of where the phone is: [Presence.HOME] when the bridge
 * [answered]; when it did not, [Presence.ASLEEP] on the home Wi-Fi ([onHomeWifi]), where the TV is
 * in standby and the link waits for it, so its card still comes by itself once the TV plays; and
 * [Presence.AWAY] anywhere else.
 */
fun probed(answered: Boolean, onHomeWifi: Boolean): Presence = when {
    answered -> Presence.HOME
    onHomeWifi -> Presence.ASLEEP
    else -> Presence.AWAY
}
