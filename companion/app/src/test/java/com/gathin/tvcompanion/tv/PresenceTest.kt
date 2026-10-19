package com.gathin.tvcompanion.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class PresenceTest {
    // The bridge last spoke at 1 s; it counts as gone from 121 s on.
    private val heard = 1_000L
    private val quiet = 60_000L
    private val gone = 121_000L

    @Test fun connectedIsHomeWhateverTheClockSays() =
        assertEquals(Presence.HOME, presence(home = true, lastHomeAt = heard, now = gone, onHomeWifi = false))
    @Test fun underTwoMinutesOfSilenceIsSearching() =
        assertEquals(Presence.SEARCHING, presence(home = false, lastHomeAt = heard, now = gone - 1, onHomeWifi = true))
    @Test fun searchingDoesNotLookAtTheNetwork() =
        assertEquals(Presence.SEARCHING, presence(home = false, lastHomeAt = heard, now = quiet, onHomeWifi = false))
    @Test fun silentOnTheHomeWifiIsAsleep() =
        assertEquals(Presence.ASLEEP, presence(home = false, lastHomeAt = heard, now = gone, onHomeWifi = true))
    @Test fun silentElsewhereOrWithoutWifiIsAway() =
        assertEquals(Presence.AWAY, presence(home = false, lastHomeAt = heard, now = gone, onHomeWifi = false))

    // Started because the receiver's probe found the bridge silent on the home Wi-Fi.
    @Test fun probedAsleepOnTheHomeWifiIsAsleepAtOnce() =
        assertEquals(Presence.ASLEEP, presence(home = false, lastHomeAt = heard, now = heard, onHomeWifi = true, probedAsleep = true))
    @Test fun probedAsleepOffTheHomeWifiStillGetsItsTwoMinutes() =
        assertEquals(Presence.SEARCHING, presence(home = false, lastHomeAt = heard, now = quiet, onHomeWifi = false, probedAsleep = true))
    @Test fun probedAsleepOffTheHomeWifiIsAwayAfterThem() =
        assertEquals(Presence.AWAY, presence(home = false, lastHomeAt = heard, now = gone, onHomeWifi = false, probedAsleep = true))
    @Test fun probedAsleepButConnectedIsHome() =
        assertEquals(Presence.HOME, presence(home = true, lastHomeAt = heard, now = heard, onHomeWifi = true, probedAsleep = true))

    // The bridge showed a certificate other than the pinned one, and the phone stopped trying it.
    @Test fun certificateChangedShowsAtOnce() =
        assertEquals(Presence.CERT_CHANGED, presence(home = false, lastHomeAt = heard, now = quiet, onHomeWifi = true, certChanged = true))
    @Test fun certificateChangedOnTheHomeWifiIsNotAsleep() =
        assertEquals(Presence.CERT_CHANGED, presence(home = false, lastHomeAt = heard, now = gone, onHomeWifi = true, certChanged = true))
    @Test fun certificateChangedElsewhereIsStillAway() =
        assertEquals(Presence.AWAY, presence(home = false, lastHomeAt = heard, now = gone, onHomeWifi = false, certChanged = true))

    // What a receiver does when Wi-Fi comes up or the phone has started.
    @Test fun bridgeAnsweringIsHome() = assertEquals(Presence.HOME, probed(answered = true, onHomeWifi = false))
    @Test fun silentBridgeOnTheHomeWifiStartsTheLinkAsleep() = assertEquals(Presence.ASLEEP, probed(answered = false, onHomeWifi = true))
    @Test fun silentBridgeElsewhereIsAway() = assertEquals(Presence.AWAY, probed(answered = false, onHomeWifi = false))
}
