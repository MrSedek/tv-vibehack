package com.gathin.tvcompanion.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class DiscoveryTest {
    @Test fun pairsServicesByAddress() = assertEquals(
        listOf(TvCandidate("ТВ-приставка Mi TV Stick", "192.168.1.155")),
        Discovery.match(
            remotes = listOf(Found("ТВ-приставка Mi TV Stick", "192.168.1.155"), Found("Living room", "192.168.1.20")),
            bridges = listOf(Found("ТВ-приставка Mi TV Stick", "192.168.1.155"))))
    @Test fun bridgeWithoutRemoteServiceIsSkipped() =
        assertEquals(emptyList<TvCandidate>(), Discovery.match(emptyList(), listOf(Found("x", "192.168.1.155"))))
}
