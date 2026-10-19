package com.gathin.tvcompanion.tv

import android.content.Context
import com.gathin.tvcompanion.remote.RemoteClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Everything the app has to do with the TV: what it remembers, the network, finding it, its Remote service. */
class TvLink(ctx: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val store = TvStore(ctx.applicationContext)
    val wifi = WifiWatch(ctx.applicationContext)
    val finder = TvFinder(ctx.applicationContext)
    val remote = RemoteClient(scope) { wifi.sockets() }

    /**
     * Brings up whatever is down; calling it again does no harm. The Remote service is connected
     * again from [RemoteClient.State.Off] and from [RemoteClient.State.Unpaired], after a new pairing.
     */
    @Synchronized
    fun start() {
        wifi.start()
        store.host?.let(remote::connect)
    }

    @Synchronized
    fun stop() {
        remote.disconnect()
        wifi.stop()
    }
}
