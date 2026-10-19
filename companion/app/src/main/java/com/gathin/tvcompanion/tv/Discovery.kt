package com.gathin.tvcompanion.tv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** A service mDNS found: its instance name and its IPv4 address. */
data class Found(val name: String, val host: String)

/** A TV the phone can set up with: it runs both the Remote service and the bridge. */
data class TvCandidate(val name: String, val host: String)

object Discovery {

    const val REMOTE_TYPE = "_androidtvremote2._tcp"
    const val BRIDGE_TYPE = "_gathin-tv._tcp"

    /**
     * The TVs that answer for both services at one address, named as their Remote service calls
     * itself, in alphabetical order. A bridge alone is no use: without the Remote service the
     * phone can neither pair nor open anything.
     */
    fun match(remotes: List<Found>, bridges: List<Found>): List<TvCandidate> {
        val bridged = bridges.mapTo(HashSet()) { it.host }
        return remotes
            .filter { it.host in bridged }
            .distinctBy { it.host }
            .map { TvCandidate(it.name, it.host) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, TvCandidate::name).thenBy(TvCandidate::host))
    }
}

/**
 * Looks for TVs on the local network with [NsdManager]. A search browses for its whole time
 * limit and returns what it has resolved by then; addresses are resolved one at a time, and
 * only IPv4 ones are kept.
 */
class TvFinder(ctx: Context) {

    private val nsd = ctx.getSystemService(NsdManager::class.java)
    /** The legacy resolve call is made for one service at a time. */
    private val resolving = Mutex()

    /** The TVs that run both the Remote service and the bridge. */
    suspend fun find(timeoutMs: Long = 5_000): List<TvCandidate> = coroutineScope {
        val remotes = async { browse(Discovery.REMOTE_TYPE, timeoutMs) }
        val bridges = async { browse(Discovery.BRIDGE_TYPE, timeoutMs) }
        Discovery.match(remotes.await(), bridges.await())
    }

    /** Every bridge on the network, for when the TV's address has changed. */
    suspend fun bridges(timeoutMs: Long = 3_000): List<Found> = browse(Discovery.BRIDGE_TYPE, timeoutMs)

    /**
     * Browses for bridges until the result is closed, without resolving them: [onFound] gets the
     * instance name of each one that shows up, on NsdManager's thread. Meant for a TV in standby,
     * whose stick announces its bridge again when it is back on the network.
     */
    fun watchBridges(onFound: (String) -> Unit): AutoCloseable {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = onFound(info.serviceName)

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.i(TAG, "discovery of $serviceType failed: $errorCode")
            }

            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        nsd.discoverServices(Discovery.BRIDGE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        // Throws when discovery never started, which onStartDiscoveryFailed has already said.
        return AutoCloseable { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    /** Browses for [type] for [timeoutMs], resolving each new service as it shows up. */
    private suspend fun browse(type: String, timeoutMs: Long): List<Found> {
        val seen = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                seen.trySend(info)
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.i(TAG, "discovery of $serviceType failed: $errorCode")
                seen.close()
            }

            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        val found = mutableListOf<Found>()
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            withTimeoutOrNull(timeoutMs) {
                val names = HashSet<String>()
                for (info in seen) {
                    if (names.add(info.serviceName)) resolve(info)?.let(found::add)
                }
            }
        } finally {
            // Throws when discovery never started, which onStartDiscoveryFailed has already said.
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        return found
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(info: NsdServiceInfo): Found? = resolving.withLock {
        suspendCancellableCoroutine { cont ->
            val listener = object : NsdManager.ResolveListener {
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    cont.resume(ipv4(resolved)?.let { Found(resolved.serviceName, it) })
                }

                override fun onResolveFailed(failed: NsdServiceInfo, errorCode: Int) {
                    cont.resume(null)
                }
            }
            nsd.resolveService(info, listener)
            cont.invokeOnCancellation {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) runCatching { nsd.stopServiceResolution(listener) }
            }
        }
    }

    private fun ipv4(info: NsdServiceInfo): String? {
        val addresses: List<InetAddress> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) info.hostAddresses
            else listOfNotNull(@Suppress("DEPRECATION") info.host)
        return addresses.firstOrNull { it is Inet4Address }?.hostAddress
    }

    private companion object {
        const val TAG = "TvCompanion"
    }
}
