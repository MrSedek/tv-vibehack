package com.gathin.tvcompanion.tv

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * What tells one Wi-Fi network from another without the location permission an SSID needs: what
 * its router hands out, which stays the same across reconnects and restarts. That is the IPv4
 * subnets, gateways, DHCP server, DNS servers and search domains, and the routers' own link-local
 * IPv6 addresses when they advertise IPv6. The phone's own addresses and the IPv6 prefix the
 * provider hands out are left out: those change. A network set up just like this one looks the
 * same; nothing short of the SSID tells them apart.
 */
data class WifiIdentity(
    /** As "192.168.1.0/24". */
    val subnets: Set<String>,
    val gateways: Set<String>,
    val dhcpServer: String?,
    val dnsServers: Set<String>,
    /** Space-separated, lower case, in order; null when the router gives none. */
    val domains: String?,
    /** The gateways of the IPv6 default routes, which are the routers' link-local addresses. */
    val routers: Set<String>,
) {

    /**
     * Whether [other] is the same network. IPv4 is what reaches the TV, so a network without it is
     * no match. The IPv6 routers count only when both have some: a router's advertisement can come
     * a moment after the network does, and stop while the provider's IPv6 is down.
     */
    fun sameAs(other: WifiIdentity): Boolean =
        subnets.isNotEmpty() && subnets == other.subnets && gateways == other.gateways &&
            dhcpServer == other.dhcpServer && dnsServers == other.dnsServers && domains == other.domains &&
            (routers.isEmpty() || other.routers.isEmpty() || routers.any(other.routers::contains))

    /** As text for the store; [decode] reads it back. */
    fun encode(): String = JSONObject()
        .put(SUBNETS, JSONArray(subnets.sorted()))
        .put(GATEWAYS, JSONArray(gateways.sorted()))
        .put(DHCP, dhcpServer)
        .put(DNS, JSONArray(dnsServers.sorted()))
        .put(DOMAINS, domains)
        .put(ROUTERS, JSONArray(routers.sorted()))
        .toString()

    companion object {
        private const val SUBNETS = "subnets"
        private const val GATEWAYS = "gateways"
        private const val DHCP = "dhcp"
        private const val DNS = "dns"
        private const val DOMAINS = "domains"
        private const val ROUTERS = "routers"
        private val SPACES = Regex("\\s+")

        /**
         * The identity of a network on which the phone has [addresses] (each with its prefix
         * length), whose default routes go through [defaultGateways], and whose router hands out
         * [dhcpServer], [dnsServers] and [domains], space-separated, as Android's link properties
         * have them.
         */
        fun of(
            addresses: List<Pair<InetAddress, Int>>,
            defaultGateways: List<InetAddress>,
            dhcpServer: InetAddress?,
            dnsServers: List<InetAddress>,
            domains: String?,
        ): WifiIdentity = WifiIdentity(
            subnets = addresses
                .mapNotNull { (address, length) -> (address as? Inet4Address)?.takeUnless { it.isLinkLocalAddress }?.let { subnet(it, length) } }
                .toSet(),
            gateways = defaultGateways.filterIsInstance<Inet4Address>().mapTo(HashSet()) { it.hostAddress!! },
            dhcpServer = (dhcpServer as? Inet4Address)?.hostAddress,
            dnsServers = dnsServers.filterIsInstance<Inet4Address>().mapTo(HashSet()) { it.hostAddress!! },
            domains = domains?.trim()?.split(SPACES)?.filter { it.isNotEmpty() }?.map { it.lowercase() }?.sorted()
                ?.joinToString(" ")?.ifEmpty { null },
            routers = defaultGateways.filterIsInstance<Inet6Address>().mapTo(HashSet()) { withoutScope(it) },
        )

        /** What [encode] wrote; null for anything else. */
        fun decode(text: String): WifiIdentity? = try {
            val o = JSONObject(text)
            WifiIdentity(
                subnets = strings(o.getJSONArray(SUBNETS)),
                gateways = strings(o.getJSONArray(GATEWAYS)),
                dhcpServer = if (o.has(DHCP)) o.getString(DHCP) else null,
                dnsServers = strings(o.getJSONArray(DNS)),
                domains = if (o.has(DOMAINS)) o.getString(DOMAINS) else null,
                routers = strings(o.getJSONArray(ROUTERS)),
            )
        } catch (e: JSONException) {
            null
        }

        private fun strings(a: JSONArray): Set<String> = (0 until a.length()).mapTo(HashSet()) { a.getString(it) }

        /** The network [address] is on, with a [length]-bit prefix, as "192.168.1.0/24". */
        private fun subnet(address: Inet4Address, length: Int): String {
            val bits = length.coerceIn(0, 32)
            val mask = if (bits == 0) 0L else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
            val net = address.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) } and mask
            return "${net ushr 24 and 0xFF}.${net ushr 16 and 0xFF}.${net ushr 8 and 0xFF}.${net and 0xFF}/$bits"
        }

        /** A link-local address names its interface ("%wlan0"), which says nothing about the network. */
        private fun withoutScope(address: Inet6Address): String = InetAddress.getByAddress(address.address).hostAddress!!
    }
}
