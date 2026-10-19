package com.gathin.tvcompanion.service

import android.content.Context
import android.net.Network
import com.gathin.tvcompanion.CompanionApp
import com.gathin.tvcompanion.bridge.BridgeClient
import javax.net.SocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whether the phone is home: the bridge answers with its pinned certificate, at the stored address
 * or at one mDNS finds. A receiver asks before it starts the link service from the background.
 */
object HomeProbe {

    /** How long the stored address gets; then mDNS looks for the bridge for [SEARCH_MS]. */
    private const val STORED_MS = 5_000L
    private const val SEARCH_MS = 3_000L

    /**
     * Whether the bridge answers over [network] (the default network when null). What the phone
     * remembers and the mDNS finder come from [CompanionApp.link], which [ctx]'s application made.
     */
    suspend fun isHome(ctx: Context, network: Network?): Boolean {
        val link = CompanionApp.link
        val pin = link.store.bridgeFingerprint ?: return false
        val sockets = network?.socketFactory ?: SocketFactory.getDefault()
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
