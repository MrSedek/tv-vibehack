package com.gathin.tvcompanion.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BridgeNetworkTest {
    private val bridge = BridgeNetwork<String>()

    @Test fun nothingIsHomeWhileTheBridgeIsNotIn() = assertNull(bridge.seen(home = false, network = "home"))
    @Test fun theNetworkInUseWhenTheBridgeLetsThePhoneInIsHome() = assertEquals("home", bridge.seen(home = true, network = "home"))
    @Test fun itStaysHomeWhileTheBridgeIsIn() {
        bridge.seen(home = true, network = "home")
        assertEquals("home", bridge.seen(home = true, network = "home"))
    }
    @Test fun anotherWifiComingUpMeanwhileIsNotHome() {
        bridge.seen(home = true, network = "home")
        assertNull(bridge.seen(home = true, network = "guest"))
        assertEquals("home", bridge.seen(home = true, network = "home"))
    }
    @Test fun nextTimeTheBridgeLetsThePhoneInItCountsAfresh() {
        bridge.seen(home = true, network = "home")
        bridge.seen(home = false, network = "home")
        assertEquals("guest", bridge.seen(home = true, network = "guest"))
    }
    @Test fun withoutWifiItWaitsForTheFirstNetwork() {
        assertNull(bridge.seen(home = true, network = null))
        assertEquals("home", bridge.seen(home = true, network = "home"))
    }
}
