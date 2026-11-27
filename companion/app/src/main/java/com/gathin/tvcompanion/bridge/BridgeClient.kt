package com.gathin.tvcompanion.bridge

import android.os.SystemClock
import android.util.Log
import com.gathin.tvcompanion.remote.closeOnCancel
import com.gathin.tvcompanion.tv.TvFinder
import com.gathin.tvcompanion.tv.TvStore
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone's side of the bridge. Once [start]ed it keeps a connection to the bridge on the TV at
 * [TvStore.host], trying again with [Reconnect]'s pauses, until [stop], or until the bridge shows a
 * certificate other than the pinned one, which only [repair] gets past. Without a token the phone
 * pairs through the TV's own trampoline: the bridge's nonce goes back as a link [openLink] opens on
 * the TV. Sockets come from [sockets], so they go over the Wi-Fi network even when mobile data is
 * the default one; it waits while there is none.
 */
class BridgeClient(
    private val store: TvStore,
    private val openLink: (String) -> Boolean,
    private val sockets: suspend () -> SocketFactory,
    private val finder: TvFinder,
    private val scope: CoroutineScope,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {

    enum class Link {
        /** Not connecting: never asked to, or [stop]ped. */
        OFF,
        /** On the way, waiting to try again, or connected and not let in yet. */
        CONNECTING,
        /** The bridge's nonce is on its way back to it through the TV. */
        PAIRING,
        /** The bridge let the phone in; what the TV plays comes in. */
        HOME,
        /** The bridge showed a certificate other than the pinned one; nothing is tried until [repair]. */
        CERT_CHANGED,
    }

    private val _link = MutableStateFlow(Link.OFF)
    val link: StateFlow<Link> = _link.asStateFlow()

    private val _now = MutableStateFlow(NowInfo.IDLE)
    /** What the TV plays, as the bridge said last. */
    val now: StateFlow<NowInfo> = _now.asStateFlow()

    private val _shelf = MutableStateFlow<List<ShelfItem>>(emptyList())
    /** The TV's "continue watching" shelf, in the bridge's order. */
    val shelf: StateFlow<List<ShelfItem>> = _shelf.asStateFlow()

    private val _apps = MutableStateFlow<List<AppItem>>(emptyList())
    /** The TV's apps, once a [requestApps] has been answered. */
    val apps: StateFlow<List<AppItem>> = _apps.asStateFlow()

    private val _tvOn = MutableStateFlow<Boolean?>(null)
    /**
     * Whether the TV is on, as the bridge said last on this connection; null until it has, which a
     * bridge from before it kept its stick awake never does.
     */
    val tvOn: StateFlow<Boolean?> = _tvOn.asStateFlow()

    /**
     * When the bridge last sent a line, on [clock]. Starting sets it too, so a check with
     * [Reconnect.isAway] gives the first connection its time.
     */
    @Volatile var lastHomeAt: Long = 0
        private set

    /**
     * Set while the TV is in standby, which takes its stick off the network: failed attempts are
     * then a minute apart, and the bridge is not looked for at other addresses unless [retryNow]
     * asks for it. [retryNow] tries at once when the stick shows up again.
     */
    @Volatile var asleep: Boolean = false

    private val arts = ArtCache()

    /** Ends the pause before the next attempt; a wake-up sent during an attempt ends the pause after it. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Whether a failed attempt looks for the bridge at other addresses; [retryNow] can ask for it while [asleep]. */
    private val lookAround = LookAround()

    /** Guards [loop], [live] and every change of [link]. */
    private val lock = Any()
    private var loop: Job? = null
    /** Where messages to the bridge go while the phone is [Link.HOME]; null otherwise. */
    private var live: SendChannel<String>? = null

    /** Keeps the connection up; does nothing while it already is, or is trying to be, or after a certificate change. */
    fun start() {
        synchronized(lock) {
            if (loop?.isActive == true || _link.value == Link.CERT_CHANGED) return
            launch()
        }
    }

    /** Closes the connection and stops trying. */
    fun stop() {
        synchronized(lock) {
            loop?.cancel()
            loop = null
            live = null
            _link.value = Link.OFF
        }
    }

    /** Forgets the bridge's token and pinned certificate and connects again, which pairs from scratch. */
    fun repair() {
        store.forgetBridge()
        Log.i(TAG, "bridge repair")
        synchronized(lock) {
            loop?.cancel()
            launch()
        }
    }

    /**
     * Tries the bridge at once if the client is waiting to try again; otherwise the next pause is
     * skipped. With [lookAround], the next attempt that fails looks for the bridge at other
     * addresses even while [asleep]: a stick back from standby may have been given another one.
     */
    fun retryNow(lookAround: Boolean = false) {
        if (lookAround) this.lookAround.ask()
        wake.trySend(Unit)
    }

    /** Sends a player command to the bridge; it is dropped while the phone is not [Link.HOME]. */
    fun control(c: Ctl) {
        if (send(BridgeWire.ctl(c))) Log.i(TAG, "ctl ${c.action}") else Log.i(TAG, "ctl ${c.action} dropped: not home")
    }

    /** The phone has just turned the TV on: [tvOn] says so at once, and the bridge tells the other phones. */
    fun tvTurnedOn() {
        _tvOn.value = true
        send(BridgeWire.tv(true))
    }

    /** Asks the bridge for the TV's apps, which come in [apps]; dropped while the phone is not [Link.HOME]. */
    fun requestApps() {
        send(BridgeWire.get("apps"))
    }

    /** The cover [id] as JPEG: from the cache, else asked for and awaited for up to 5 s; null when it does not come. */
    suspend fun art(id: String): ByteArray? = arts.get(id, ART_WAIT_MS) { send(BridgeWire.get("art", id)) }

    /** Queues [line] for the bridge; false while the phone is not [Link.HOME]. */
    private fun send(line: String): Boolean = synchronized(lock) { live?.trySend(line)?.isSuccess == true }

    /** Starts a new connection loop; the caller holds [lock] and has cancelled the old one. */
    private fun launch() {
        lastHomeAt = clock()
        live = null
        _link.value = Link.CONNECTING
        loop = scope.launch(Dispatchers.IO) { keepConnected() }
    }

    /** Sets [link] for [job]'s connection and [live] to [out]; false once [job] has been cancelled or replaced. */
    private fun publish(job: Job, state: Link, out: SendChannel<String>? = null): Boolean = synchronized(lock) {
        if (loop !== job || !job.isActive) return false
        live = out
        _link.value = state
        true
    }

    /**
     * Connects, serves and connects again after [Reconnect.delayMs] until cancelled, or a minute
     * later while [asleep]. When the stored address does not answer, looks for the bridge at another
     * one, except while [asleep] without a [retryNow] that asked to look around; a certificate other
     * than the pinned one stops it.
     */
    private suspend fun keepConnected() {
        val job = currentCoroutineContext().job
        var attempt = 0
        while (true) {
            // A wake-up from before this attempt is spent; one that comes during it skips the pause after it.
            wake.tryReceive()
            val host = store.host
            if (host == null) {
                publish(job, Link.OFF)
                return
            }
            val c = Connection(job)
            val lost = try {
                serve(host, c)
                "the bridge closed the connection"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.toString()
            }
            if (c.trust.mismatch) {
                if (publish(job, Link.CERT_CHANGED)) Log.i(TAG, "bridge certificate changed")
                return
            }
            if (!publish(job, Link.CONNECTING)) return
            // A connection the session hung up on has said why already.
            if (!c.hungUp) Log.i(TAG, "bridge lost: $lost")
            // Spends an ask to look around whatever this attempt did.
            if (lookAround.due(c.connected, asleep)) {
                val moved = moved(host)
                if (moved != null) {
                    store.host = moved
                    Log.i(TAG, "bridge moved to $moved")
                    continue
                }
            }
            if (c.home) attempt = 0
            val ms = if (asleep) Reconnect.ASLEEP_RETRY_MS else Reconnect.delayMs(attempt++)
            Log.i(TAG, "bridge retry in $ms")
            withTimeoutOrNull(ms) { wake.receive() }
        }
    }

    /** One connection to [host], until either side hangs up or the socket fails. */
    private suspend fun serve(host: String, c: Connection) = coroutineScope {
        val plain = sockets().createSocket()
        c.socket = plain
        try {
            val tls = plain.closeOnCancel { handshake(plain, host, c.trust) }
            c.connected = true
            // The phone pings every minute and the bridge answers: this long without a word, the connection is dead.
            tls.soTimeout = SILENCE_MS
            val writer = launch {
                val stream = tls.outputStream
                for (line in c.out) {
                    stream.write((line + "\n").toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
            }
            // The hello goes out before the first line from the bridge can reach the session.
            c.session.start()
            val ticker = launch {
                while (true) {
                    delay(TICK_MS)
                    c.session.tick()
                }
            }
            try {
                plain.closeOnCancel { c.read(BufferedInputStream(tls.inputStream)) }
            } finally {
                c.out.close()
                writer.cancel()
                ticker.cancel()
            }
        } finally {
            plain.close()
        }
    }

    /**
     * Where the bridge is now that [from] does not answer: another address mDNS finds for a bridge
     * that answers with the pinned certificate. The Remote service is at that address too. Without a
     * pinned certificate one bridge cannot be told from another, so there is no looking.
     */
    private suspend fun moved(from: String): String? {
        val pin = store.bridgeFingerprint ?: return null
        val found = try {
            finder.bridges()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return found.map { it.host }.distinct().firstOrNull { it != from && answers(sockets(), it, pin) }
    }

    /**
     * The session's host for one connection. [BridgeSession] calls it under its own lock, so nothing
     * here blocks: writes go to the writer's queue, the rest only sets state.
     */
    private inner class Connection(private val job: Job) : BridgeSession.Host {

        val trust = PinnedTrustManager(store.bridgeFingerprint)
        val out = Channel<String>(Channel.UNLIMITED)
        val session = BridgeSession(BridgeSession.Credentials(store.phoneId, store.phoneName, store.bridgeToken), this, clock)

        /** The socket under TLS; closing it ends [read]. */
        @Volatile var socket: Socket? = null
        /** The TLS handshake went through. */
        @Volatile var connected = false
        /** The bridge let the phone in. */
        @Volatile var home = false
        /** The session hung up. */
        @Volatile var hungUp = false

        override fun send(line: String) {
            out.trySend(line)
        }

        /** The nonce goes back to the bridge through the TV; once the link is out, the phone is pairing. */
        override fun openLink(uri: String): Boolean {
            val opened = this@BridgeClient.openLink(uri)
            if (opened && publish(job, Link.PAIRING)) Log.i(TAG, "bridge pairing")
            return opened
        }

        override fun paired(token: String) {
            store.saveBridge(token, trust.seen!!)
            Log.i(TAG, "bridge paired")
        }

        override fun forgetToken() = store.forgetBridgeToken()

        override fun hangUp(reason: String) {
            hungUp = true
            Log.i(TAG, "bridge hang up: $reason")
            runCatching { socket?.close() }
        }

        override fun welcomed() {
            home = true
            _tvOn.value = null
            if (publish(job, Link.HOME, out)) Log.i(TAG, "bridge home")
        }

        override fun now(info: NowInfo) {
            _now.value = info
        }

        override fun shelf(items: List<ShelfItem>) {
            _shelf.value = items
        }

        override fun apps(items: List<AppItem>) {
            _apps.value = items
        }

        override fun art(id: String, jpeg: ByteArray) = arts.put(id, jpeg)

        override fun tv(on: Boolean) {
            _tvOn.value = on
        }

        /** Hands the bridge's lines to the session until the stream ends; a line the session chokes on is skipped. */
        fun read(input: InputStream) {
            while (true) {
                val line = BridgeWire.readLine(input) ?: return
                lastHomeAt = clock()
                try {
                    session.onLine(line)
                } catch (e: RuntimeException) {
                    Log.i(TAG, "bridge bad line: $e")
                }
            }
        }
    }

    companion object {
        private const val PORT = 47321
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        /** A minute between pings and the bridge's answer to each, with room to spare. */
        private const val SILENCE_MS = 75_000
        private const val TICK_MS = 1_000L
        private const val ART_WAIT_MS = 5_000L
        private const val TAG = "TvCompanion"

        /**
         * Whether the bridge at [host] completes a handshake with the certificate [pin]ned, over a
         * socket from [sockets]. Cancelling the caller closes the socket at once.
         */
        internal suspend fun answers(sockets: SocketFactory, host: String, pin: String): Boolean = try {
            sockets.createSocket().use { plain ->
                plain.closeOnCancel { handshake(plain, host, PinnedTrustManager(pin)).close() }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }

        /** TLS to the bridge at [host] over [plain], trusting what [trust] does: its pinned certificate, nothing else. */
        private fun handshake(plain: Socket, host: String, trust: PinnedTrustManager): SSLSocket {
            plain.connect(InetSocketAddress(host, PORT), CONNECT_TIMEOUT_MS)
            val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            val tls = context.socketFactory.createSocket(plain, host, PORT, true) as SSLSocket
            tls.soTimeout = HANDSHAKE_TIMEOUT_MS
            tls.startHandshake()
            return tls
        }
    }
}

/**
 * Covers by id: the [capacity] used last, and the requests still waiting for theirs. However many
 * wait for one cover, it is asked for once.
 */
internal class ArtCache(private val capacity: Int = 64) {

    private class Request {
        val jpeg = CompletableDeferred<ByteArray>()
        var waiters = 0
    }

    /** In access order, so the eldest is the one used longest ago. */
    private val cached = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > capacity
    }
    private val requests = HashMap<String, Request>()

    /**
     * [id]'s cover: the cached one, else the one that comes within [timeoutMs], else null. The first
     * caller for an id sends the request with [ask], which says whether it went out.
     */
    suspend fun get(id: String, timeoutMs: Long, ask: () -> Boolean): ByteArray? {
        var first = false
        val request = synchronized(this) {
            cached[id]?.let { return it }
            requests.getOrPut(id) { Request().also { first = true } }.also { it.waiters++ }
        }
        try {
            if (first && !ask()) return null
            return withTimeoutOrNull(timeoutMs) { request.jpeg.await() }
        } finally {
            synchronized(this) { if (--request.waiters == 0) requests.remove(id, request) }
        }
    }

    /** A cover came: it is cached and handed to whoever waits for it. */
    fun put(id: String, jpeg: ByteArray) {
        val request = synchronized(this) {
            cached[id] = jpeg
            requests.remove(id)
        }
        request?.jpeg?.complete(jpeg)
    }
}
