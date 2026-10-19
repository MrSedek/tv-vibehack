package com.gathin.tvcompanion.bridge

import android.util.Log

/**
 * The protocol of one bridge connection, phone side: one hello, pairing through the TV's Remote
 * service when the phone has no token, then what the bridge pushes. Knows nothing about sockets:
 * [host] owns the connection, its read thread calls [onLine] and a timer calls [tick] once a second,
 * so every method holds the session's lock.
 *
 * The bridge takes one hello per connection, so nothing here is retried: a pairing that fails or
 * never completes hangs up, and the caller starts over on a new connection with a new session.
 */
class BridgeSession(private val creds: Credentials, private val host: Host, private val clock: () -> Long) {

    /** Who the phone is to the bridge; without a [token] the bridge pairs it. */
    data class Credentials(val phoneId: String, val name: String, val token: String?)

    interface Host {
        /** Writes [line], one message without its newline, to the bridge. */
        fun send(line: String)
        /** Opens [uri] on the TV through the Remote service; false when that is not connected. */
        fun openLink(uri: String): Boolean
        /** The bridge paired this phone; [token] gets it in on later connections. */
        fun paired(token: String)
        /** The bridge no longer takes the stored token. */
        fun forgetToken()
        /** Closes the connection; [reason] is for the log. */
        fun hangUp(reason: String)
        /** The bridge let the phone in; what it plays and its shelf follow. */
        fun welcomed()
        fun now(info: NowInfo)
        fun shelf(items: List<ShelfItem>)
        fun apps(items: List<AppItem>)
        fun art(id: String, jpeg: ByteArray)
        /** Whether the TV is on, as the bridge can tell. */
        fun tv(on: Boolean)
    }

    private var started = false
    /** Once the session has hung up, lines and ticks still on their way are dropped. */
    private var over = false
    /** When the bridge's nonce came, while it is on its way back through the TV; null otherwise. */
    private var nonceAt: Long? = null
    /** When the last ping went out, or the hello before the first one. */
    private var pingedAt = 0L

    /** Says hello; a second call does nothing. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        pingedAt = clock()
        host.send(BridgeWire.hello(creds.phoneId, creds.name, creds.token))
    }

    /** One line from the bridge; unknown and malformed ones are ignored. */
    @Synchronized
    fun onLine(line: String) {
        if (over) return
        when (val m = BridgeWire.parse(line)) {
            is FromBridge.Nonce -> if (creds.token == null) pair(m.nonce)
            is FromBridge.Paired -> {
                nonceAt = null
                host.paired(m.token)
            }
            FromBridge.Welcome -> host.welcomed()
            is FromBridge.Now -> host.now(m.info)
            is FromBridge.Shelf -> host.shelf(m.items)
            is FromBridge.Apps -> host.apps(m.items)
            is FromBridge.Art -> host.art(m.id, m.jpeg)
            is FromBridge.Tv -> host.tv(m.on)
            is FromBridge.Err -> refused(m.code)
            FromBridge.Pong, null -> Unit
        }
    }

    /** Called once a second: gives up on a pairing that has not come back and pings when it is time. */
    @Synchronized
    fun tick() {
        if (!started || over) return
        val now = clock()
        val at = nonceAt
        if (at != null && now - at >= PAIRING_TIMEOUT_MS) {
            hangUp("pairing timed out")
            return
        }
        if (now - pingedAt >= PING_EVERY_MS) {
            pingedAt = now
            host.send(BridgeWire.ping())
        }
    }

    /** Sends the nonce back to the bridge as a link the TV opens, which proves this phone drives the TV. */
    private fun pair(nonce: String) {
        val at = clock()
        if (host.openLink(Links.pair(nonce))) nonceAt = at else hangUp("remote not connected")
    }

    private fun refused(code: String) {
        when (code) {
            "unauthorized" -> {
                host.forgetToken()
                hangUp("unauthorized")
            }
            "busy" -> hangUp("busy")
            "no_session" -> host.now(NowInfo.IDLE)
            else -> Log.i(TAG, "bridge err: $code")
        }
    }

    private fun hangUp(reason: String) {
        over = true
        host.hangUp(reason)
    }

    companion object {
        /** How long the nonce may take to come back through the TV before the connection is dropped. */
        const val PAIRING_TIMEOUT_MS = 20_000L
        const val PING_EVERY_MS = 60_000L

        private const val TAG = "TvCompanion"
    }
}
