package com.gathin.tvcompanion.remote

import android.os.SystemClock
import android.util.Log
import com.gathin.tvcompanion.bridge.Reconnect
import com.gathin.tvcompanion.player.TvVolume
import com.gathin.tvcompanion.remote.proto.RemoteDirection
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import com.gathin.tvcompanion.remote.proto.RemoteMessage
import com.google.protobuf.InvalidProtocolBufferException
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.interfaces.RSAPublicKey
import javax.net.SocketFactory
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone's side of the TV's Remote service. While [connect]ed it keeps the command channel
 * (port 6466) up, trying again with the bridge's pauses, until [disconnect] or until the TV refuses
 * this phone's key. [startPairing] pairs on port 6467. Sockets come from [sockets], so they go over
 * the Wi-Fi network even when mobile data is the default one; it waits while there is none.
 */
class RemoteClient(private val scope: CoroutineScope, private val sockets: suspend () -> SocketFactory) {

    sealed interface State {
        /** Not connecting: never asked to, or [disconnect]ed. */
        data object Off : State
        /** On the way, or waiting to try again. */
        data object Connecting : State
        /** The TV takes commands; [isOn] says whether its screen is on. */
        data class Ready(val isOn: Boolean) : State
        /** The TV refused this phone's key and has to be paired again; nothing is retried until [connect]. */
        data object Unpaired : State
    }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _currentApp = MutableStateFlow<String?>(null)
    /** The package in front on the TV, once it has said. */
    val currentApp: StateFlow<String?> = _currentApp.asStateFlow()

    /** The TV's volume as it last reported it; [volumeReports] says when that changes. */
    val volume = TvVolume()

    private val _volumeReports = MutableStateFlow(0)
    /** Goes up by one each time the TV reports its volume, which [volume] then holds. */
    val volumeReports: StateFlow<Int> = _volumeReports.asStateFlow()

    /**
     * Guards [loop], [host], [live] and every change of [state]. The TV's messages reach this class
     * from inside [RemoteSession]'s lock, so nothing here calls into a session while holding it.
     */
    private val lock = Any()
    private var loop: Job? = null
    private var host: String? = null
    /** The session of the connection that made the client [State.Ready]. */
    private var live: RemoteSession? = null

    /** The touch behind the key this thread is pressing, for [Connection.send]; see [key]. */
    private val touch = ThreadLocal<Long?>()

    /** Ends the pause before the next attempt; a wake-up sent during an attempt ends the pause after it. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Keeps the command channel to [host] up; does nothing while it already is, or is trying to be. */
    fun connect(host: String) {
        synchronized(lock) {
            if (loop?.isActive == true && this.host == host) return
            loop?.cancel()
            this.host = host
            live = null
            _state.value = State.Connecting
            loop = scope.launch(Dispatchers.IO) { keepConnected(host) }
        }
    }

    /**
     * Tries the TV at once if the client is waiting to try again, or skips the pause after the
     * attempt under way: the bridge has just let the phone in, so the TV is up. Only while
     * [State.Connecting]; [State.Unpaired] waits for a new pairing, and [State.Off] for [connect].
     */
    fun retryNow() {
        synchronized(lock) {
            if (loop?.isActive == true && _state.value == State.Connecting) wake.trySend(Unit)
        }
    }

    /** Closes the command channel and stops trying; a pairing in progress is not touched. */
    fun disconnect() {
        synchronized(lock) {
            loop?.cancel()
            loop = null
            host = null
            live = null
            _state.value = State.Off
        }
    }

    /**
     * Presses [code]; false when the TV is not [State.Ready]. [touchedAt] is the uptime of the touch
     * that pressed it: the press is then logged once it is written, with the time since that touch.
     */
    fun key(code: RemoteKeyCode, direction: RemoteDirection = RemoteDirection.SHORT, touchedAt: Long? = null): Boolean {
        val session = ready() ?: return false
        // The session hands the key's message to Connection.send on this thread, before key returns.
        touch.set(touchedAt)
        try {
            session.key(code, direction)
        } finally {
            touch.remove()
        }
        return true
    }

    /** Applies [edits] to the focused text field on the TV; false when the TV is not [State.Ready]. */
    fun type(edits: List<TextEdit>): Boolean {
        val session = ready() ?: return false
        for (edit in edits) when (edit) {
            // The session refuses empty text; an empty Type changes nothing anyway.
            is TextEdit.Type -> if (edit.text.isNotEmpty()) session.text(edit.text)
            is TextEdit.Delete -> repeat(edit.count) { session.key(RemoteKeyCode.KEYCODE_DEL) }
        }
        return true
    }

    /** Opens [uri] on the TV; false when the TV is not [State.Ready]. */
    fun link(uri: String): Boolean {
        val session = ready() ?: return false
        session.link(uri)
        return true
    }

    /**
     * Asks the TV at [host] to pair: when this returns, the TV shows a code, which goes to
     * [RemotePairing.finish]. Throws [PoloPairing.Failed] when the TV refuses and any IOException
     * when it cannot be reached.
     */
    suspend fun startPairing(host: String, clientName: String): RemotePairing {
        val plain = sockets().createSocket()
        try {
            val pairing = plain.closeOnCancel {
                val tls = handshake(plain, host, PAIRING_PORT)
                val server = tls.session.peerCertificates[0].publicKey as? RSAPublicKey
                    ?: throw PoloPairing.Failed("the TV's key is not RSA")
                val polo = PoloPairing(BufferedInputStream(tls.inputStream), tls.outputStream, ClientIdentity.publicKey(), server)
                polo.start(clientName)
                RemotePairing(plain, polo)
            }
            Log.i(TAG, "remote pairing: the TV shows a code")
            return pairing
        } catch (e: Throwable) {
            plain.close()
            if (e !is CancellationException) Log.i(TAG, "remote pairing failed: $e")
            throw e
        }
    }

    private fun ready(): RemoteSession? = synchronized(lock) { live.takeIf { _state.value is State.Ready } }

    /** Sets [state] for [job]'s connection; false once [job] has been cancelled or replaced. */
    private fun publish(job: Job, state: State, session: RemoteSession? = null): Boolean = synchronized(lock) {
        if (loop !== job || !job.isActive) return false
        live = session
        _state.value = state
        true
    }

    /**
     * Connects, serves and connects again after [Reconnect.delayMs], or at once after [retryNow],
     * until cancelled. A TLS failure before the TV has started the session means it no longer knows
     * this phone's key: then it stops.
     */
    private suspend fun keepConnected(host: String) {
        val job = currentCoroutineContext().job
        var attempt = 0
        while (true) {
            // A wake-up from before this attempt is spent; one that comes during it skips the pause after it.
            wake.tryReceive()
            var started = false
            val lost = try {
                serve(job, host) { started = true }
                "the TV hung up"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is SSLException && !started) {
                    if (publish(job, State.Unpaired)) Log.i(TAG, "remote unpaired")
                    return
                }
                e.toString()
            }
            if (!publish(job, State.Connecting)) return
            if (started) {
                attempt = 0
                // Sent before the TV took commands: it is no reason to skip this pause.
                wake.tryReceive()
            }
            val ms = Reconnect.delayMs(attempt++)
            Log.i(TAG, "remote lost: $lost")
            Log.i(TAG, "remote retry in $ms")
            if (withTimeoutOrNull(ms) { wake.receive() } != null) Log.i(TAG, "remote retry now")
        }
    }

    /** One connection to the command port, until the TV hangs up or the socket fails. */
    private suspend fun serve(job: Job, host: String, onStart: () -> Unit) = coroutineScope {
        val plain = sockets().createSocket()
        try {
            val tls = plain.closeOnCancel { handshake(plain, host, COMMAND_PORT) }
            // The TV pings every 5 s; this long without a word, the connection is dead.
            tls.soTimeout = SILENCE_MS
            val out = Channel<Outgoing>(Channel.UNLIMITED)
            val connection = Connection(job, out, onStart)
            val writer = launch {
                val stream = tls.outputStream
                for (o in out) {
                    Framing.write(stream, o.message.toByteArray())
                    if (o.touchedAt != null) {
                        val k = o.message.remoteKeyInject
                        Log.i(TAG, "key ${k.keyCode.name} ${k.direction.name} +${SystemClock.uptimeMillis() - o.touchedAt}ms")
                    }
                }
            }
            try {
                plain.closeOnCancel { connection.read(BufferedInputStream(tls.inputStream)) }
            } finally {
                out.close()
                writer.cancel()
                synchronized(lock) { if (live === connection.session) live = null }
            }
        } finally {
            plain.close()
        }
    }

    /** A message for the writer; [touchedAt] is set on a key the user pressed, which is logged once written. */
    private class Outgoing(val message: RemoteMessage, val touchedAt: Long?)

    /**
     * The session's host for one connection. [RemoteSession] calls it under its own lock, so nothing
     * here blocks: writes go to the writer's queue, the rest only sets state.
     */
    private inner class Connection(
        private val job: Job,
        private val out: SendChannel<Outgoing>,
        private val onStart: () -> Unit,
    ) : RemoteSession.Host {

        val session = RemoteSession(this)

        override fun send(m: RemoteMessage) {
            out.trySend(Outgoing(m, if (m.hasRemoteKeyInject()) touch.get() else null))
        }

        override fun started(isOn: Boolean) {
            onStart()
            if (publish(job, State.Ready(isOn), session)) Log.i(TAG, "remote ready on=$isOn")
        }

        override fun currentApp(pkg: String) {
            _currentApp.value = pkg
        }

        override fun volume(level: Int, max: Int, muted: Boolean) {
            this@RemoteClient.volume.reported(level, max, muted)
            _volumeReports.update { it + 1 }
        }

        /** Hands the TV's messages to the session until the stream ends; unreadable ones are skipped. */
        fun read(input: InputStream) {
            while (true) {
                val raw = Framing.read(input) ?: return
                val m = try {
                    RemoteMessage.parseFrom(raw)
                } catch (e: InvalidProtocolBufferException) {
                    continue
                }
                // The session ignores errors; this is where a command the TV turned down shows up.
                if (m.hasRemoteError()) Log.i(TAG, "remote error ${describe(m.remoteError.toString())}")
                session.onMessage(m)
            }
        }

        /** A lite message's text without its first line (class and hash), on one line. */
        private fun describe(text: String) = text.substringAfter('\n').replace(WHITESPACE, " ").trim()
    }

    private fun handshake(plain: Socket, host: String, port: Int): SSLSocket {
        plain.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        val tls = ClientIdentity.sslContext().socketFactory.createSocket(plain, host, port, true) as SSLSocket
        tls.soTimeout = HANDSHAKE_TIMEOUT_MS
        tls.startHandshake()
        return tls
    }

    private companion object {
        const val COMMAND_PORT = 6466
        const val PAIRING_PORT = 6467
        const val CONNECT_TIMEOUT_MS = 5_000
        const val HANDSHAKE_TIMEOUT_MS = 10_000
        const val SILENCE_MS = 16_000
        val WHITESPACE = Regex("\\s+")
    }
}

/**
 * A pairing in progress: the TV shows a code. [finish] can be called again after
 * [PoloPairing.WrongCode]; [close] gives up.
 */
class RemotePairing internal constructor(private val socket: Socket, private val polo: PoloPairing) : Closeable {

    /** Answers with [code]; throws [PoloPairing.WrongCode] (nothing sent, try again) or [PoloPairing.Failed]. */
    suspend fun finish(code: String) {
        try {
            socket.closeOnCancel { polo.finish(code) }
        } catch (e: PoloPairing.WrongCode) {
            throw e
        } catch (e: Exception) {
            if (e !is CancellationException) Log.i(TAG, "remote pairing failed: $e")
            throw e
        }
        Log.i(TAG, "remote paired")
    }

    override fun close() = socket.close()
}

private const val TAG = "TvCompanion"

private val IO = Dispatchers.IO.asExecutor()

/**
 * Runs [block], blocking IO on this socket, on an IO thread. Socket IO ignores interrupts, so
 * cancelling the caller closes the socket instead, which makes [block] throw at once. The bridge's
 * client uses it too.
 */
internal suspend fun <T> Socket.closeOnCancel(block: () -> T): T = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { close() } }
    IO.execute { cont.resumeWith(runCatching(block)) }
}
