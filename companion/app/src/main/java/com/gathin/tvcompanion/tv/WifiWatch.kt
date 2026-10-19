package com.gathin.tvcompanion.tv

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.gathin.tvcompanion.service.WifiUpReceiver
import javax.net.SocketFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The Wi-Fi network the TV is reached over. Sockets from [sockets] are bound to it, so they stay on
 * Wi-Fi when the phone routes everything else over mobile data (a Wi-Fi without internet, say).
 */
class WifiWatch(ctx: Context) {

    private val connectivity = ctx.getSystemService(ConnectivityManager::class.java)

    private val _network = MutableStateFlow<Network?>(null)
    /** The Wi-Fi network that came up last and is still there; null without Wi-Fi or before [start]. */
    val network: StateFlow<Network?> = _network.asStateFlow()

    /** Available Wi-Fi networks in the order they came up; guarded by this. */
    private val available = LinkedHashSet<Network>()
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun start() {
        if (callback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed(this) { available += network }
            override fun onLost(network: Network) = changed(this) { available -= network }
        }
        connectivity.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
        callback = cb
    }

    @Synchronized
    fun stop() {
        callback?.let(connectivity::unregisterNetworkCallback)
        callback = null
        available.clear()
        _network.value = null
    }

    /** Makes sockets on the Wi-Fi network; without one, the default factory. */
    fun sockets(): SocketFactory = _network.value?.socketFactory ?: SocketFactory.getDefault()

    /** Applies a change [from] the registered callback; one that comes after [stop] is dropped. */
    @Synchronized
    private fun changed(from: ConnectivityManager.NetworkCallback, change: () -> Unit) {
        if (callback !== from) return
        change()
        _network.value = available.lastOrNull()
    }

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
            app.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), intent)
        }
    }
}
