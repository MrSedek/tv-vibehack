package com.gathin.tvcompanion.service

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.ServiceCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.gathin.tvcompanion.CompanionApp
import com.gathin.tvcompanion.R
import com.gathin.tvcompanion.bridge.BridgeClient
import com.gathin.tvcompanion.bridge.Ctl
import com.gathin.tvcompanion.player.Mirror
import com.gathin.tvcompanion.player.Playback
import com.gathin.tvcompanion.player.PlayerMapping
import com.gathin.tvcompanion.player.SlotButton
import com.gathin.tvcompanion.player.TvPlayer
import com.gathin.tvcompanion.tv.Presence
import com.gathin.tvcompanion.tv.TvPower
import com.gathin.tvcompanion.tv.presence
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The connectedDevice foreground service that holds the link to the TV while the phone is home: it
 * alone starts and stops [com.gathin.tvcompanion.tv.TvLink]. Its notification is quiet while nothing
 * plays and the media session's card while something does. It runs only on Wi-Fi: started without
 * it, it stops at once. It stops when Wi-Fi goes, and when the bridge has been silent for two
 * minutes on a Wi-Fi other than the home one ([com.gathin.tvcompanion.tv.TvLink.isHomeWifi]); on the
 * home Wi-Fi the TV is only asleep, and the service waits for it. Started asleep, after a probe found
 * the bridge silent there, it waits from the start. A bridge that showed another certificate is
 * waited for the same way, with the notification saying so, until the app pairs it again.
 */
@OptIn(UnstableApi::class)
class TvLinkService : Service() {

    private val link = CompanionApp.link
    private val scope = MainScope()

    private lateinit var notifications: Notifications
    private lateinit var player: TvPlayer
    private lateinit var session: MediaSession

    /** The watches run from the first start command until the service is destroyed. */
    private var watching = false
    /** The service has asked to stop; nothing is posted after that. */
    private var stopping = false
    /**
     * Started asleep: a probe found the bridge silent on the home Wi-Fi just before. Until the
     * bridge lets the phone in; a later silence gets its two minutes to answer again.
     */
    private var probedAsleep = false

    private var mirror = Mirror.IDLE
    private var shown = Presence.SEARCHING
    /** The cover of [mirror], once it has come. */
    private var artId: String? = null
    private var artJpeg: ByteArray? = null
    private var artBitmap: Bitmap? = null
    private var artJob: Job? = null
    private var buttons: List<SlotButton>? = null
    /** What the notification shows, so an unchanged one is not posted again. */
    private var posted: Any? = null
    /** It was posted while the app could not notify, so the system dropped it; see [renotify]. */
    private var dropped = false
    /** The card as the log last named it. */
    private var logged: Pair<Playback, String?>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications = Notifications(this)
        player = TvPlayer(link)
        session = MediaSession.Builder(this, player)
            .setId(SESSION_ID)
            .setSessionActivity(notifications.open)
            .setCallback(Commands())
            .build()
        scope.launch { renotifyAsks.collect { if (dropped && notifications.allowed) post(force = true) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val reason = intent?.getStringExtra(EXTRA_REASON) ?: "restart"
        stopping = false
        if (intent?.getBooleanExtra(EXTRA_ASLEEP, false) == true) probedAsleep = true
        // Every start through startForegroundService has to be answered with startForeground.
        if (!post(force = true)) {
            stopSelf()
            return START_NOT_STICKY
        }
        Log.i(TAG, "service start $reason")
        // Undispatched: with Wi-Fi known, the link comes up before this returns.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Without Wi-Fi the TV is out of reach, and the link must not go out over mobile data.
            // The Wi-Fi watch gets a second to report a network before the service gives up.
            if (link.wifi.settled() == null) {
                stop("no wifi")
                return@launch
            }
            // Before the watches: starting the bridge gives it its two minutes to answer.
            link.start()
            if (!watching) {
                watching = true
                watch()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        link.stop()
        session.release()
        player.release()
        super.onDestroy()
    }

    private fun watch() {
        scope.launch { link.mirror.collect(::show) }
        scope.launch { link.remote.volumeReports.collect { player.volumeChanged() } }
        scope.launch { link.power.collect { post() } }
        scope.launch {
            val ticks = flow {
                while (true) {
                    emit(Unit)
                    delay(CHECK_EVERY_MS)
                }
            }
            // The start found Wi-Fi; losing it goes before anything else.
            combine(link.bridge.link, link.wifi.network, ticks) { _, network, _ -> network }.collect { network ->
                if (network == null) {
                    stop("wifi lost")
                    return@collect
                }
                arrived(presenceNow())
            }
        }
    }

    private fun presenceNow(): Presence {
        val bridge = link.bridge.link.value
        return presence(
            home = bridge == BridgeClient.Link.HOME,
            lastHomeAt = link.bridge.lastHomeAt,
            now = SystemClock.elapsedRealtime(),
            onHomeWifi = link.wifi.network.value?.let(link::isHomeWifi) == true,
            certChanged = bridge == BridgeClient.Link.CERT_CHANGED,
            probedAsleep = probedAsleep,
        )
    }

    /** Checked on every change of the bridge or Wi-Fi and every [CHECK_EVERY_MS]; only a change does anything. */
    private fun arrived(p: Presence) {
        if (p == Presence.HOME) probedAsleep = false
        if (stopping || p == shown) return
        if (p == Presence.AWAY) {
            stop("away")
            return
        }
        if (p == Presence.ASLEEP) Log.i(TAG, "service asleep")
        shown = p
        link.tvAsleep(p == Presence.ASLEEP)
        post()
    }

    /** A new [Mirror]: to the player, the buttons and the notification; its cover follows when it comes. */
    private fun show(m: Mirror) {
        mirror = m
        if (m.artId != artId) {
            artJob?.cancel()
            artId = m.artId
            artJpeg = null
            artBitmap = null
            artJob = m.artId?.let { id -> scope.launch { loadArt(id) } }
        }
        player.show(m, artJpeg)
        val wanted = PlayerMapping.buttons(m)
        if (wanted != buttons) {
            buttons = wanted
            session.setMediaButtonPreferences(commandButtons(wanted))
        }
        post()
        val card = m.playback to m.title
        if (card != logged) {
            logged = card
            Log.i(TAG, "card ${m.playback} ${m.title}")
        }
    }

    private suspend fun loadArt(id: String) {
        val jpeg = link.bridge.art(id) ?: return
        val bitmap = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) }
        if (artId != id) return
        artJpeg = jpeg
        artBitmap = bitmap
        player.show(mirror, jpeg)
        post()
    }

    /**
     * Posts the notification as the foreground service's, unless it shows what it did already
     * ([force] posts anyway); false when the system refuses.
     */
    private fun post(force: Boolean = false): Boolean {
        if (stopping) return true
        val m = mirror
        val tvOff = shown == Presence.HOME && link.power.value == TvPower.OFF
        val look: Any = if (m.playback == Playback.IDLE) quietText(tvOff) else listOf(m.title, m.subtitle, artBitmap)
        if (!force && look == posted) return true
        val notification: Notification = if (m.playback == Playback.IDLE) {
            notifications.quiet(getString(quietText(tvOff)), link.store.tvName, withTurnOn = tvOff)
        } else {
            notifications.media(session, m, artBitmap)
        }
        return try {
            ServiceCompat.startForeground(this, Notifications.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            posted = look
            dropped = !notifications.allowed
            true
        } catch (e: RuntimeException) {
            // ForegroundServiceStartNotAllowedException or SecurityException: the system won't have it.
            Log.i(TAG, "service foreground refused: $e")
            false
        }
    }

    private fun quietText(tvOff: Boolean): Int = Notifications.quietTitle(shown, tvOff)

    private fun stop(why: String) {
        if (stopping) return
        stopping = true
        Log.i(TAG, "service stop $why")
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** The card's buttons beside play/pause, each in the slot [PlayerMapping.slots] gives it. */
    private fun commandButtons(buttons: List<SlotButton>): List<CommandButton> =
        buttons.zip(PlayerMapping.slots(buttons)) { button, slot ->
            when (button) {
                SlotButton.SKIP_BACK_10 -> CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10)
                    .setPlayerCommand(Player.COMMAND_SEEK_BACK)
                    .setDisplayName(getString(R.string.cd_back10))
                SlotButton.SKIP_FORWARD_10 -> CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_10)
                    .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                    .setDisplayName(getString(R.string.cd_forward10))
                SlotButton.PREV -> CommandButton.Builder(CommandButton.ICON_PREVIOUS)
                    .setSessionCommand(PREV)
                    .setDisplayName(getString(R.string.cd_prev))
                SlotButton.NEXT -> CommandButton.Builder(CommandButton.ICON_NEXT)
                    .setSessionCommand(NEXT)
                    .setDisplayName(getString(R.string.cd_next))
            }.setSlots(slot).build()
        }

    /** Lets every controller use next and prev, which the bridge takes as its own commands. */
    private inner class Commands : MediaSession.Callback {

        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val defaults = if (controller.isTrusted) {
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
            } else {
                MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_SESSION_COMMANDS
            }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(defaults.buildUpon().add(NEXT).add(PREV).build())
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val action = when (customCommand.customAction) {
                NEXT.customAction -> "next"
                PREV.customAction -> "prev"
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            link.bridge.control(Ctl(action))
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    companion object {
        private const val TAG = "TvCompanion"
        private const val EXTRA_REASON = "reason"
        private const val EXTRA_ASLEEP = "asleep"
        private const val SESSION_ID = "tv"
        /** How often the service checks whether the TV has gone. */
        private const val CHECK_EVERY_MS = 10_000L
        private val NEXT = SessionCommand("tv.next", Bundle.EMPTY)
        private val PREV = SessionCommand("tv.prev", Bundle.EMPTY)

        /** Asks the running service, if there is one, to post its notification again; see [renotify]. */
        private val renotifyAsks = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        /**
         * Has the running service, if any, post its notification again if the system dropped it:
         * one posted before the user allows notifications is gone for good, and the setup starts
         * the service before it asks. Nothing happens when the notification is showing, or when
         * no service runs.
         */
        fun renotify() {
            renotifyAsks.tryEmit(Unit)
        }

        /**
         * Starts the service, or tells the running one to bring up whatever is down; [reason] is for
         * the log. [asleep]: a probe has just found the bridge silent on the home Wi-Fi, so the
         * service waits for the TV from the start. From the background the system allows it only
         * while the app is exempt from battery optimisation.
         */
        fun start(ctx: Context, reason: String, asleep: Boolean = false) {
            val intent = Intent(ctx, TvLinkService::class.java).putExtra(EXTRA_REASON, reason).putExtra(EXTRA_ASLEEP, asleep)
            try {
                ctx.startForegroundService(intent)
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException: in the background without the exemption.
                Log.i(TAG, "service start $reason refused: $e")
            }
        }
    }
}
