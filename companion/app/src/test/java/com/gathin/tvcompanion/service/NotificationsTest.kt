package com.gathin.tvcompanion.service

import com.gathin.tvcompanion.R
import com.gathin.tvcompanion.tv.Presence
import com.gathin.tvcompanion.tv.presence
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationsTest {
    // The bridge last spoke at 1 s; it counts as gone from 121 s on, on the home Wi-Fi.
    private val heard = 1_000L
    private val gone = 121_000L

    @Test fun certificateChangedOnTheHomeWifiSaysSoNotAsleep() {
        val p = presence(home = false, lastHomeAt = heard, now = gone, onHomeWifi = true, certChanged = true)
        assertEquals(R.string.setup_cert_changed, Notifications.quietTitle(p))
    }

    @Test fun silentOnTheHomeWifiIsAsleep() {
        val p = presence(home = false, lastHomeAt = heard, now = gone, onHomeWifi = true)
        assertEquals(R.string.notif_asleep, Notifications.quietTitle(p))
    }

    // Home with the TV in standby when Wi-Fi came up: the service says so from the start.
    @Test fun startedAsleepSaysAsleepAtOnce() {
        val p = presence(home = false, lastHomeAt = heard, now = heard, onHomeWifi = true, probedAsleep = true)
        assertEquals(R.string.notif_asleep, Notifications.quietTitle(p))
    }

    @Test fun homeWithTheTvOffSaysSo() {
        assertEquals(R.string.notif_tv_off, Notifications.quietTitle(Presence.HOME, tvOff = true))
        assertEquals(R.string.notif_asleep, Notifications.quietTitle(Presence.ASLEEP, tvOff = true))
    }

    @Test fun eachPresenceHasItsTitle() {
        assertEquals(R.string.notif_link, Notifications.quietTitle(Presence.HOME))
        assertEquals(R.string.notif_searching, Notifications.quietTitle(Presence.SEARCHING))
        assertEquals(R.string.notif_asleep, Notifications.quietTitle(Presence.ASLEEP))
        assertEquals(R.string.setup_cert_changed, Notifications.quietTitle(Presence.CERT_CHANGED))
    }
}
