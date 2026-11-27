package com.gathin.tvcompanion.tv

import java.net.Inet6Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiIdentityTest {
    private fun ip(literal: String): InetAddress = InetAddress.getByName(literal)

    /** The home Wi-Fi as the phone's link properties show it, changed where a test says. */
    private fun wifi(
        own: String = "192.168.1.37",
        prefix: Int = 24,
        gateway: String = "192.168.1.1",
        dhcp: String? = "192.168.1.1",
        dns: List<String> = listOf("192.168.1.2"),
        domains: String? = "home.example",
        ownV6: List<String> = emptyList(),
        routers: List<InetAddress> = emptyList(),
    ) = WifiIdentity.of(
        addresses = listOf(ip(own) to prefix) + ownV6.map { ip(it) to 64 },
        defaultGateways = listOf(ip(gateway)) + routers,
        dhcpServer = dhcp?.let(::ip),
        dnsServers = dns.map(::ip),
        domains = domains,
    )

    private val home = wifi()

    @Test fun theSameNetworkIsTheSame() = assertTrue(home.sameAs(wifi()))
    @Test fun theSubnetIsTheNetworkPartOfThePhonesAddress() = assertEquals(setOf("192.168.1.0/24"), home.subnets)
    @Test fun aWiderSubnetIsCutAtItsPrefix() = assertEquals(setOf("10.0.0.0/8"), wifi(own = "10.1.2.3", prefix = 8).subnets)

    // What changes from one connection to the next does not count.
    @Test fun anotherAddressForThePhoneIsTheSameNetwork() = assertEquals(home, wifi(own = "192.168.1.201"))
    @Test fun theProvidersIpv6PrefixDoesNotCount() =
        assertEquals(wifi(ownV6 = listOf("2001:db8:1::5", "fe80::5")), wifi(ownV6 = listOf("2001:db8:2::7", "fe80::7")))
    @Test fun ipv6DnsServersDoNotCount() = assertEquals(home, wifi(dns = listOf("192.168.1.2", "2001:db8:1::1")))
    @Test fun dnsServersCompareInAnyOrder() =
        assertEquals(wifi(dns = listOf("192.168.1.2", "8.8.8.8")), wifi(dns = listOf("8.8.8.8", "192.168.1.2")))
    @Test fun domainsCompareInAnyOrderAndCase() =
        assertEquals(wifi(domains = "Home.Example lan"), wifi(domains = "  lan home.example "))
    @Test fun blankDomainsAreNone() = assertNull(wifi(domains = " ").domains)

    // What the router hands out does.
    @Test fun anotherSubnetIsAnotherNetwork() =
        assertFalse(home.sameAs(wifi(own = "192.168.0.37", gateway = "192.168.0.1", dhcp = "192.168.0.1")))
    @Test fun anotherGatewayIsAnotherNetwork() = assertFalse(home.sameAs(wifi(gateway = "192.168.1.254")))
    @Test fun anotherDhcpServerIsAnotherNetwork() = assertFalse(home.sameAs(wifi(dhcp = "192.168.1.254")))
    @Test fun anotherDnsServerIsAnotherNetwork() = assertFalse(home.sameAs(wifi(dns = listOf("192.168.1.1"))))
    @Test fun anotherSearchDomainIsAnotherNetwork() = assertFalse(home.sameAs(wifi(domains = "lan")))
    @Test fun noSearchDomainIsAnotherNetwork() = assertFalse(home.sameAs(wifi(domains = null)))

    // The routers' IPv6 addresses, when both sides have them.
    @Test fun anotherIpv6RouterIsAnotherNetwork() =
        assertFalse(wifi(routers = listOf(ip("fe80::1"))).sameAs(wifi(routers = listOf(ip("fe80::2")))))
    @Test fun aRouterNotAdvertisedYetStillMatches() {
        assertTrue(wifi(routers = listOf(ip("fe80::1"))).sameAs(home))
        assertTrue(home.sameAs(wifi(routers = listOf(ip("fe80::1")))))
    }
    @Test fun oneRouterInCommonIsEnough() =
        assertTrue(wifi(routers = listOf(ip("fe80::1"), ip("fe80::2"))).sameAs(wifi(routers = listOf(ip("fe80::2")))))
    @Test fun theInterfaceARouterIsSeenOnDoesNotCount() {
        val scoped = Inet6Address.getByAddress(null, ip("fe80::1").address, 7)
        assertEquals(wifi(routers = listOf(ip("fe80::1"))), wifi(routers = listOf(scoped)))
    }

    // IPv4 is what reaches the TV.
    @Test fun withoutIpv4NothingMatches() {
        val v6only = WifiIdentity.of(listOf(ip("2001:db8::5") to 64), listOf(ip("fe80::1")), null, emptyList(), null)
        assertFalse(v6only.sameAs(v6only))
    }
    @Test fun anIpv4LinkLocalAddressIsNoSubnet() =
        assertEquals(emptySet<String>(), WifiIdentity.of(listOf(ip("169.254.3.4") to 16), emptyList(), null, emptyList(), null).subnets)

    // The cost of going without the SSID: a network elsewhere handing out all the same looks like home.
    @Test fun aNetworkSetUpExactlyLikeHomeCannotBeToldApart() = assertTrue(home.sameAs(wifi(own = "192.168.1.88")))

    @Test fun itReadsBackWhatItWrote() {
        val examples = listOf(
            home,
            wifi(dhcp = null, dns = emptyList(), domains = null),
            wifi(routers = listOf(ip("fe80::1"), ip("fe80::2")), dns = listOf("192.168.1.2", "1.1.1.1")),
        )
        for (identity in examples) assertEquals(identity, WifiIdentity.decode(identity.encode()))
    }
    @Test fun anythingElseReadsAsNothing() {
        assertNull(WifiIdentity.decode(""))
        assertNull(WifiIdentity.decode("{}"))
        assertNull(WifiIdentity.decode("192.168.1.0/24"))
    }
}
