package com.gathin.tvcompanion.service

import com.gathin.tvcompanion.R
import com.gathin.tvcompanion.tv.Presence
import com.gathin.tvcompanion.tv.presence
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationsTest {
    // The bridge last spoke at 1 s; it counts as gone from 121 s on, on the Wi-Fi it was reached over.
    private val heard = 1_000L
    private val gone = 121_000L
    private val homeWifi = 42L

    @Test fun certificateChangedOnTheHomeWifiSaysSoNotAsleep() {
        val p = presence(home = false, lastHomeAt = heard, now = gone, network = homeWifi, homeNetwork = homeWifi, certChanged = true)
        assertEquals(R.string.setup_cert_changed, Notifications.quietTitle(p))
    }

    @Test fun silentOnTheHomeWifiIsAsleep() {
        val p = presence(home = false, lastHomeAt = heard, now = gone, network = homeWifi, homeNetwork = homeWifi)
        assertEquals(R.string.notif_asleep, Notifications.quietTitle(p))
    }

    @Test fun eachPresenceHasItsTitle() {
        assertEquals(R.string.notif_link, Notifications.quietTitle(Presence.HOME))
        assertEquals(R.string.notif_searching, Notifications.quietTitle(Presence.SEARCHING))
        assertEquals(R.string.notif_asleep, Notifications.quietTitle(Presence.ASLEEP))
        assertEquals(R.string.setup_cert_changed, Notifications.quietTitle(Presence.CERT_CHANGED))
    }
}
