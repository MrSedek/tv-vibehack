package com.gathin.tvcompanion.tv

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiNetworksTest {
    // Waits are real time, kept short.
    private val networks = WifiNetworks<String, String>(settleMs = 200)

    @Test fun theOneThatCameUpLastIsUsed() {
        networks.up("home"); networks.up("guest")
        assertEquals("guest", networks.current.value)
    }
    @Test fun losingItFallsBackToTheOneStillUp() {
        networks.up("home"); networks.up("guest"); networks.down("guest")
        assertEquals("home", networks.current.value)
    }
    @Test fun losingTheLastLeavesNone() {
        networks.up("home"); networks.down("home")
        assertNull(networks.current.value)
    }
    @Test fun losingOneNotInUseKeepsTheOneInUse() {
        networks.up("home"); networks.up("guest"); networks.down("home")
        assertEquals("guest", networks.current.value)
    }
    @Test(timeout = 5_000) fun awaitWaitsForWifiAndGivesNothingElse() = runBlocking {
        val got = async(start = CoroutineStart.UNDISPATCHED) { networks.await() }
        delay(300)
        assertFalse(got.isCompleted)
        networks.up("home")
        assertEquals("home", got.await())
    }
    @Test(timeout = 5_000) fun awaitGivesAKnownNetworkAtOnce() = runBlocking {
        networks.up("home")
        assertEquals("home", networks.await())
    }
    @Test fun settledGivesAKnownNetworkWithoutWaiting() = runBlocking {
        networks.up("home")
        assertEquals("home", withTimeoutOrNull(50) { networks.settled() })
    }
    @Test(timeout = 5_000) fun settledTakesANetworkTheSystemReportsAMomentLater() = runBlocking {
        val got = async(start = CoroutineStart.UNDISPATCHED) { networks.settled() }
        assertFalse(got.isCompleted)
        networks.up("home")
        assertEquals("home", got.await())
    }
    @Test(timeout = 5_000) fun settledGivesNoneOnceTheSystemHadItsMoment() = runBlocking {
        val started = System.nanoTime()
        assertNull(networks.settled())
        assertTrue((System.nanoTime() - started) / 1_000_000 >= 150)
    }
    @Test(timeout = 5_000) fun settledGivesNoneAfterWifiWentAway() = runBlocking {
        networks.up("home"); networks.down("home")
        assertNull(networks.settled())
    }

    // What the network in use looks like, from its link properties.
    @Test fun nothingToGoByUntilTheLinkPropertiesCome() {
        networks.up("home")
        assertNull(networks.identity.value)
    }
    @Test fun theNetworkInUseIsIdentified() {
        networks.up("home"); networks.identified("home", "router A")
        assertEquals("router A", networks.identity.value)
    }
    @Test fun aChangeOfTheLinkPropertiesIsFollowed() {
        networks.up("home"); networks.identified("home", "router A"); networks.identified("home", "router A with IPv6")
        assertEquals("router A with IPv6", networks.identity.value)
    }
    @Test fun anotherNetworkComingUpBringsItsOwn() {
        networks.up("home"); networks.identified("home", "router A")
        networks.up("guest")
        assertNull(networks.identity.value)
        networks.identified("guest", "router B")
        assertEquals("router B", networks.identity.value)
    }
    @Test fun aNetworkNotInUseDoesNotChangeIt() {
        networks.up("home"); networks.up("guest"); networks.identified("guest", "router B")
        networks.identified("home", "router A")
        assertEquals("router B", networks.identity.value)
    }
    @Test fun fallingBackBringsBackItsIdentity() {
        networks.up("home"); networks.identified("home", "router A")
        networks.up("guest"); networks.identified("guest", "router B"); networks.down("guest")
        assertEquals("router A", networks.identity.value)
    }
    @Test fun aLostNetworkTakesItsIdentityAlong() {
        networks.up("home"); networks.identified("home", "router A"); networks.down("home")
        assertNull(networks.identity.value)
        networks.up("home")
        assertNull(networks.identity.value)
    }
    @Test fun nothingToGoByClearsIt() {
        networks.up("home"); networks.identified("home", "router A"); networks.identified("home", null)
        assertNull(networks.identity.value)
    }
    @Test fun aNetworkThatIsNotUpIsNotIdentified() {
        networks.identified("home", "router A")
        networks.up("home")
        assertNull(networks.identity.value)
    }
}
