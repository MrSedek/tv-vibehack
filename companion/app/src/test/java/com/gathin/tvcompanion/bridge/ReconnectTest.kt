package com.gathin.tvcompanion.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectTest {
    @Test fun backsOffOneTwoFiveTenThenThirty() =
        assertEquals(listOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L, 30_000L), (0..5).map(Reconnect::delayMs))
    @Test fun awayAfterTwoMinutes() {
        assertFalse(Reconnect.isAway(lastHomeAt = 1_000, now = 120_999)); assertTrue(Reconnect.isAway(lastHomeAt = 1_000, now = 121_000))
    }
}
