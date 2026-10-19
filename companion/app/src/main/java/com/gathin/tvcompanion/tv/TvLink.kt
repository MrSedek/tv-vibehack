package com.gathin.tvcompanion.tv

import android.content.Context
import com.gathin.tvcompanion.bridge.BridgeClient
import com.gathin.tvcompanion.remote.RemoteClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Everything the app has to do with the TV: what it remembers, the network, finding it, its Remote service and bridge. */
class TvLink(ctx: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val store = TvStore(ctx.applicationContext)
    val wifi = WifiWatch(ctx.applicationContext)
    val finder = TvFinder(ctx.applicationContext)
    val remote = RemoteClient(scope) { wifi.sockets() }
    val bridge = BridgeClient(store, remote::link, { wifi.sockets() }, finder, scope)

    init {
        // The bridge looks for the TV at another address when the stored one stops answering, and
        // the Remote service is at the new address too: once the bridge is in, the Remote client follows.
        scope.launch {
            bridge.link.collect { if (it == BridgeClient.Link.HOME) followHost() }
        }
    }

    /**
     * Brings up whatever is down; calling it again does no harm. The Remote service is connected
     * again from [RemoteClient.State.Off] and from [RemoteClient.State.Unpaired], after a new pairing;
     * the bridge from anything but a changed certificate.
     */
    @Synchronized
    fun start() {
        wifi.start()
        store.host?.let(remote::connect)
        bridge.start()
    }

    @Synchronized
    fun stop() {
        bridge.stop()
        remote.disconnect()
        wifi.stop()
    }

    /** Moves the Remote client to the stored address; [RemoteClient.connect] ignores the one it is on. */
    @Synchronized
    private fun followHost() {
        val host = store.host ?: return
        val state = remote.state.value
        if (state != RemoteClient.State.Off && state != RemoteClient.State.Unpaired) remote.connect(host)
    }
}
