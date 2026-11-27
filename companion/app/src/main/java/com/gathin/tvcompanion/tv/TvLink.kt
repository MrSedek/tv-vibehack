package com.gathin.tvcompanion.tv

import android.content.Context
import android.net.Network
import android.util.Log
import com.gathin.tvcompanion.bridge.BridgeClient
import com.gathin.tvcompanion.bridge.Links
import com.gathin.tvcompanion.bridge.ShelfItem
import com.gathin.tvcompanion.player.Mirror
import com.gathin.tvcompanion.player.NowMirror
import com.gathin.tvcompanion.remote.RemoteClient
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Everything the app has to do with the TV: what it remembers, the network, finding it, its Remote
 * service and bridge. Only [com.gathin.tvcompanion.service.TvLinkService] calls [start] and [stop];
 * the Wi-Fi watch runs from the start, since the screens and the receivers ask it too.
 */
class TvLink(ctx: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val store = TvStore(ctx.applicationContext)
    val wifi = WifiWatch(ctx.applicationContext)
    val finder = TvFinder(ctx.applicationContext)
    val remote = RemoteClient(scope) { wifi.sockets() }
    val bridge = BridgeClient(store, remote::link, { wifi.sockets() }, finder, scope)

    /** The shelf item the phone opened last, whose title stands in for a player that names nothing. */
    val openedKey = MutableStateFlow<String?>(null)

    /**
     * What the TV plays, for the card and the player. Idle while the bridge is not in: what it said
     * last may be long over (a TV in standby is off the network), and it says again once it is back.
     */
    val mirror: StateFlow<Mirror> = combine(bridge.link, bridge.now, bridge.shelf, openedKey) { link, now, shelf, key ->
        if (link == BridgeClient.Link.HOME) NowMirror.of(now, shelf, key) else Mirror.IDLE
    }.stateIn(scope, SharingStarted.Eagerly, Mirror.IDLE)

    /**
     * Whether the TV is on, off or out of reach of a power key ([tvPower]); what the bridge says
     * counts only while it is in.
     */
    val power: StateFlow<TvPower> = combine(remote.state, bridge.link, bridge.tvOn) { state, link, on ->
        tvPower(state, if (link == BridgeClient.Link.HOME) on else null)
    }.stateIn(scope, SharingStarted.Eagerly, TvPower.UNAVAILABLE)

    /**
     * The Wi-Fi network the bridge last let the phone in over, as `Network.getNetworkHandle()`; null
     * until it has in this process. See [isHomeWifi].
     */
    @Volatile private var homeNetwork: Long? = null

    /** Browses for the bridge while the TV sleeps; guarded by this. */
    private var wakeWatch: AutoCloseable? = null

    init {
        wifi.start()
        // The bridge looks for the TV at another address when the stored one stops answering, and
        // the Remote service is at the new address too: once the bridge is in, the Remote client
        // follows. The TV is up then, so a Remote client waiting to try again tries now.
        scope.launch {
            bridge.link.collect {
                if (it == BridgeClient.Link.HOME) {
                    tvAsleep(false)
                    followHost()
                    remote.retryNow()
                }
            }
        }
        // Where the bridge lets the phone in is home: that network for as long as it stays up, and
        // what it looks like for after a reconnect or a restart. What it looks like is kept up to
        // date while the bridge is in, since part of it (the router's IPv6 address) can come later;
        // another Wi-Fi coming up meanwhile is not where the connection goes.
        scope.launch {
            val over = BridgeNetwork<Network>()
            combine(bridge.link, wifi.network, wifi.identity) { link, network, identity -> Triple(link, network, identity) }
                .collect { (link, network, identity) ->
                    val home = over.seen(link == BridgeClient.Link.HOME, network) ?: return@collect
                    homeNetwork = home.networkHandle
                    if (identity != null && identity != store.homeWifi) {
                        store.homeWifi = identity
                        Log.i(TAG, "home wifi remembered")
                    }
                }
        }
        // Each now decides whether the opened shelf item still lends its title.
        scope.launch {
            bridge.now.collect { now -> openedKey.update { NowMirror.keepOpenedKey(it, now) } }
        }
    }

    /**
     * Brings up whatever is down; calling it again does no harm. The Remote service is connected
     * again from [RemoteClient.State.Off] and from [RemoteClient.State.Unpaired], after a new pairing;
     * the bridge from anything but a changed certificate. A bridge waiting to try again tries now,
     * and if the stored address does not answer it is looked for at others, even while the TV sleeps.
     */
    @Synchronized
    fun start() {
        store.host?.let(remote::connect)
        bridge.start()
        bridge.retryNow(lookAround = true)
    }

    @Synchronized
    fun stop() {
        tvAsleep(false)
        bridge.stop()
        remote.disconnect()
    }

    /**
     * Whether [network] is the home Wi-Fi, where a bridge that does not answer means a TV in standby
     * rather than a phone that has left: the network the bridge last let the phone in over, while it
     * stays up, or one that looks as that one did ([TvStore.homeWifi]), which is how home is known
     * again after a reconnect or a restart of the phone or the app. A Wi-Fi elsewhere that is set up
     * just like home passes too: only its SSID would tell them apart, and that needs the location
     * permission.
     */
    fun isHomeWifi(network: Network): Boolean {
        if (network.networkHandle == homeNetwork) return true
        val home = store.homeWifi ?: return false
        return wifi.identityOf(network)?.let(home::sameAs) == true
    }

    /**
     * Turns the TV on with [turnOnKey], over HDMI-CEC, and tells the bridge; false while the Remote
     * service is not ready.
     */
    fun turnTvOn(): Boolean {
        val state = remote.state.value as? RemoteClient.State.Ready ?: return false
        if (!remote.key(turnOnKey(state))) return false
        bridge.tvTurnedOn()
        Log.i(TAG, "tv on")
        return true
    }

    /**
     * Turns the TV off with the power key: the stick goes to sleep and takes the TV with it over
     * HDMI-CEC, then its bridge wakes it back up and says the TV is off. False while the Remote
     * service is not ready.
     */
    fun turnTvOff(): Boolean {
        val sent = remote.key(RemoteKeyCode.KEYCODE_POWER)
        if (sent) Log.i(TAG, "tv off")
        return sent
    }

    /** Launches the TV's app [pkg] through the bridge's trampoline; false while the Remote service is not ready. */
    fun openApp(pkg: String): Boolean {
        val opened = remote.link(Links.openApp(pkg))
        Log.i(TAG, if (opened) "open app $pkg" else "open app $pkg dropped: remote not ready")
        return opened
    }

    /**
     * Reopens the shelf [item] on the TV where it was left; false while the Remote service is not
     * ready. The item becomes [openedKey] before the link goes out, so the first now from a player
     * that names nothing finds it; a link that does not go out puts the one before back.
     */
    fun openShelfItem(item: ShelfItem): Boolean {
        val before = openedKey.value
        openedKey.value = item.key
        val opened = remote.link(Links.openKey(item.key))
        if (!opened) openedKey.compareAndSet(item.key, before)
        Log.i(TAG, if (opened) "open shelf ${item.key}" else "open shelf ${item.key} dropped: remote not ready")
        return opened
    }

    /**
     * While the TV sleeps ([asleep]), the bridge is tried once a minute, and a passive mDNS browse
     * tries it at once when the stick announces the bridge again; should the stick have come back
     * at another address, that attempt looks for it there. The bridge letting the phone in ends it,
     * and so does [stop].
     */
    @Synchronized
    fun tvAsleep(asleep: Boolean) {
        bridge.asleep = asleep
        if (asleep && wakeWatch == null) {
            wakeWatch = finder.watchBridges { name ->
                Log.i(TAG, "bridge announced: $name")
                bridge.retryNow(lookAround = true)
            }
        } else if (!asleep) {
            wakeWatch?.close()
            wakeWatch = null
        }
    }

    /** Moves the Remote client to the stored address; [RemoteClient.connect] ignores the one it is on. */
    @Synchronized
    private fun followHost() {
        val host = store.host ?: return
        val state = remote.state.value
        if (state != RemoteClient.State.Off && state != RemoteClient.State.Unpaired) remote.connect(host)
    }

    private companion object {
        const val TAG = "TvCompanion"
    }
}

/**
 * The Wi-Fi network the bridge's connection goes over: the one in use when the bridge let the phone
 * in. Another network that comes up while it is in is not where the connection goes. Kept apart
 * from [TvLink] so it can be tested; [N] is the network.
 */
internal class BridgeNetwork<N : Any> {

    private var over: N? = null

    /** The bridge is in ([home]) or not, with [network] in use: the network that is home now, or null. */
    fun seen(home: Boolean, network: N?): N? {
        if (!home) {
            over = null
            return null
        }
        if (over == null) over = network
        return network?.takeIf { it == over }
    }
}
