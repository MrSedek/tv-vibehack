package com.gathin.tvcompanion.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class PresenceTest {
    // The bridge last spoke at 1 s; it counts as gone from 121 s on.
    private val heard = 1_000L
    private val quiet = 60_000L
    private val gone = 121_000L
    private val homeWifi = 42L
    private val otherWifi = 43L

    @Test fun connectedIsHomeWhateverTheClockSays() =
        assertEquals(Presence.HOME, presence(home = true, lastHomeAt = heard, now = gone, network = otherWifi, homeNetwork = homeWifi))
    @Test fun connectedWithoutWifiIsHomeToo() =
        assertEquals(Presence.HOME, presence(home = true, lastHomeAt = heard, now = quiet, network = null, homeNetwork = null))
    @Test fun underTwoMinutesOfSilenceIsSearching() =
        assertEquals(Presence.SEARCHING, presence(home = false, lastHomeAt = heard, now = gone - 1, network = homeWifi, homeNetwork = homeWifi))
    @Test fun searchingDoesNotLookAtTheNetwork() =
        assertEquals(Presence.SEARCHING, presence(home = false, lastHomeAt = heard, now = quiet, network = null, homeNetwork = homeWifi))
    @Test fun silentOnTheWifiWhereTheTvWasIsAsleep() =
        assertEquals(Presence.ASLEEP, presence(home = false, lastHomeAt = heard, now = gone, network = homeWifi, homeNetwork = homeWifi))
    @Test fun silentOnAnotherWifiIsAway() =
        assertEquals(Presence.AWAY, presence(home = false, lastHomeAt = heard, now = gone, network = otherWifi, homeNetwork = homeWifi))
    @Test fun silentWithoutWifiIsAway() =
        assertEquals(Presence.AWAY, presence(home = false, lastHomeAt = heard, now = gone, network = null, homeNetwork = homeWifi))
    @Test fun silentBeforeTheTvWasEverReachedIsAway() =
        assertEquals(Presence.AWAY, presence(home = false, lastHomeAt = heard, now = gone, network = homeWifi, homeNetwork = null))
    @Test fun noWifiAndNoHomeNetworkIsAwayNotAsleep() =
        assertEquals(Presence.AWAY, presence(home = false, lastHomeAt = heard, now = gone, network = null, homeNetwork = null))

    // The bridge showed a certificate other than the pinned one, and the phone stopped trying it.
    @Test fun certificateChangedShowsAtOnce() =
        assertEquals(Presence.CERT_CHANGED, presence(home = false, lastHomeAt = heard, now = quiet, network = homeWifi, homeNetwork = homeWifi, certChanged = true))
    @Test fun certificateChangedOnTheHomeWifiIsNotAsleep() =
        assertEquals(Presence.CERT_CHANGED, presence(home = false, lastHomeAt = heard, now = gone, network = homeWifi, homeNetwork = homeWifi, certChanged = true))
    @Test fun certificateChangedOnAnotherWifiIsStillAway() =
        assertEquals(Presence.AWAY, presence(home = false, lastHomeAt = heard, now = gone, network = otherWifi, homeNetwork = homeWifi, certChanged = true))
    @Test fun certificateChangedWithoutWifiIsStillAway() =
        assertEquals(Presence.AWAY, presence(home = false, lastHomeAt = heard, now = gone, network = null, homeNetwork = homeWifi, certChanged = true))
}
