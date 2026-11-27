package com.gathin.tvcompanion.service

import android.content.Context
import android.net.Network
import com.gathin.tvcompanion.CompanionApp
import com.gathin.tvcompanion.bridge.BridgeClient
import com.gathin.tvcompanion.tv.Presence
import com.gathin.tvcompanion.tv.probed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where the phone is, which a receiver asks before it starts the link service from the background:
 * home when the bridge answers with its pinned certificate over Wi-Fi, at the stored address or at
 * one mDNS finds; asleep when it does not, but the Wi-Fi is the home one.
 */
object HomeProbe {

    /** How long the stored address gets; then mDNS looks for the bridge for [SEARCH_MS]. */
    private const val STORED_MS = 5_000L
    private const val SEARCH_MS = 3_000L

    /**
     * Where the phone is over [network], a Wi-Fi network (when null, the one the phone is on): see
     * [probed]. The bridge gets [limitMs] to answer. Without Wi-Fi the phone is away, and nothing
     * goes out over mobile data. What the phone remembers, the Wi-Fi watch and the mDNS finder come
     * from [CompanionApp.link], which [ctx]'s application made.
     */
    suspend fun probe(ctx: Context, network: Network?, limitMs: Long): Presence {
        if (withTimeoutOrNull(limitMs) { isHome(ctx, network) } == true) return Presence.HOME
        val link = CompanionApp.link
        // Looked for by isHome already, so the watch has had its moment to report it.
        val wifi = network ?: link.wifi.network.value ?: return Presence.AWAY
        return probed(answered = false, onHomeWifi = link.isHomeWifi(wifi))
    }

    /** Whether the bridge answers over [network], or over the Wi-Fi network the phone is on when null. */
    private suspend fun isHome(ctx: Context, network: Network?): Boolean {
        val link = CompanionApp.link
        val pin = link.store.bridgeFingerprint ?: return false
        val wifi = network ?: link.wifi.settled() ?: return false
        val sockets = wifi.socketFactory
        val stored = link.store.host
        if (stored != null && withTimeoutOrNull(STORED_MS) { BridgeClient.answers(sockets, stored, pin) } == true) return true
        val found = try {
            link.finder.bridges(SEARCH_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return false
        }
        return found.map { it.host }.distinct().any { it != stored && BridgeClient.answers(sockets, it, pin) }
    }
}
