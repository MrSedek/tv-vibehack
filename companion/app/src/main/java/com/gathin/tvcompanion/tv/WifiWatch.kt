package com.gathin.tvcompanion.tv

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.gathin.tvcompanion.service.WifiUpReceiver
import javax.net.SocketFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The Wi-Fi network the TV is reached over, watched from [start] for as long as the process lives,
 * and what it looks like ([identity]), by which the home Wi-Fi is known again after a reconnect.
 * Sockets from [sockets] are bound to it, so they stay on Wi-Fi when the phone routes everything
 * else over mobile data (a Wi-Fi without internet, say), and there are none without Wi-Fi: the TV
 * is out of reach then, and nothing goes out over mobile data instead.
 */
class WifiWatch(ctx: Context) {

    private val connectivity = ctx.getSystemService(ConnectivityManager::class.java)

    private val networks = WifiNetworks<Network, WifiIdentity>()

    /**
     * The Wi-Fi network that came up last and is still there; null without Wi-Fi, before [start],
     * and for a moment after it, until the system has answered ([settled] allows for that).
     */
    val network: StateFlow<Network?> = networks.current

    /**
     * What [network] looks like ([WifiIdentity]), kept up to date as its link properties change:
     * the router's IPv6 address, say, can come a moment after the network. Null without Wi-Fi,
     * until the system has said, and for a network without IPv4.
     */
    val identity: StateFlow<WifiIdentity?> = networks.identity

    private var started = false

    /** Starts watching; the app's one [TvLink] does it once, and the watch is never stopped. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        connectivity.registerNetworkCallback(wifiRequest(), object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = networks.up(network)
            override fun onLost(network: Network) = networks.down(network)
            // The system follows onAvailable with this at once, and calls it again on every change.
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = networks.identified(network, identify(lp))
        })
    }

    /** What [network] looks like now, as the system says; null when it is gone or has no IPv4. */
    fun identityOf(network: Network): WifiIdentity? = identify(connectivity.getLinkProperties(network))

    /** Makes sockets on the Wi-Fi network, waiting for one; never on the default network. */
    suspend fun sockets(): SocketFactory = networks.await().socketFactory

    /** The Wi-Fi network now, or null without one; see [WifiNetworks.settled]. */
    suspend fun settled(): Network? = networks.settled()

    companion object {

        /**
         * Asks the system to wake [WifiUpReceiver] whenever a Wi-Fi network comes up, with the app not
         * running. A restart drops the request, and an update or a force stop may, so it is made
         * again after those and whenever the app opens; the same PendingIntent replaces the last one.
         * It is mutable so the system can add the network, and explicit because it is mutable.
         */
        fun registerWakeups(ctx: Context) {
            val app = ctx.applicationContext
            val intent = PendingIntent.getBroadcast(
                app, 0, Intent(app, WifiUpReceiver::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            app.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(wifiRequest(), intent)
        }

        private fun wifiRequest() = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()

        /** [lp] as a [WifiIdentity]; null without it, or without IPv4, which is what reaches the TV. */
        private fun identify(lp: LinkProperties?): WifiIdentity? {
            if (lp == null) return null
            val identity = WifiIdentity.of(
                addresses = lp.linkAddresses.map { it.address to it.prefixLength },
                // A route straight onto the link has the unspecified address for its gateway.
                defaultGateways = lp.routes.filter { it.isDefaultRoute }.mapNotNull { r -> r.gateway?.takeUnless { it.isAnyLocalAddress } },
                dhcpServer = lp.dhcpServerAddress,
                dnsServers = lp.dnsServers,
                domains = lp.domains,
            )
            return identity.takeIf { it.subnets.isNotEmpty() }
        }
    }
}

/**
 * The Wi-Fi networks a watch has seen come up and not yet go, the one in use (the last of them to
 * come up), and what that one looks like. Kept apart from [ConnectivityManager] so it can be
 * tested; [N] is the network and [I] what it looks like.
 */
internal class WifiNetworks<N : Any, I : Any>(private val settleMs: Long = SETTLE_MS) {

    /** In the order they came up; guarded by this. */
    private val available = LinkedHashSet<N>()
    /** What each of [available] looks like, once its link properties have said; guarded by this. */
    private val identities = HashMap<N, I>()

    private val _current = MutableStateFlow<N?>(null)
    /** The network in use; null while there is none. */
    val current: StateFlow<N?> = _current.asStateFlow()

    private val _identity = MutableStateFlow<I?>(null)
    /** What [current] looks like; null while there is none, and until its link properties say. */
    val identity: StateFlow<I?> = _identity.asStateFlow()

    @Synchronized
    fun up(network: N) {
        available += network
        publish()
    }

    @Synchronized
    fun down(network: N) {
        available -= network
        identities -= network
        publish()
    }

    /** [network]'s link properties came or changed, and it looks like [identity] (null: nothing to go by). */
    @Synchronized
    fun identified(network: N, identity: I?) {
        if (network !in available) return
        if (identity == null) identities -= network else identities[network] = identity
        publish()
    }

    private fun publish() {
        val inUse = available.lastOrNull()
        _current.value = inUse
        _identity.value = inUse?.let(identities::get)
    }

    /** The network in use, once there is one: waits as long as it takes, and gives nothing else. */
    suspend fun await(): N = current.filterNotNull().first()

    /**
     * The network in use, or null when there is none. None may only mean the system's word has
     * not come through yet: it answers a new watch a moment after it is made, and a process the
     * system had frozen gets what it missed a moment after it thaws. So without a network this
     * waits [settleMs] for one before it says there is none.
     */
    suspend fun settled(): N? = current.value ?: withTimeoutOrNull(settleMs) { await() }

    companion object {
        /** Ample for the system's word to come through, which takes milliseconds. */
        const val SETTLE_MS = 1_000L
    }
}
