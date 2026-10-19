package com.gathin.tvcompanion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.ByteArrayOutputStream

/**
 * Debug only: a foreground service with a MediaStyle card for a fake playing item, to see whether
 * One UI puts it in the Now Bar for a given foreground service type.
 *
 *     adb shell am start-foreground-service -n com.gathin.tvcompanion/.NowBarProbeService --es type connectedDevice
 *     adb shell am start-foreground-service -n com.gathin.tvcompanion/.NowBarProbeService -a com.gathin.tvcompanion.PROBE_STOP
 *
 * The type is connectedDevice unless the extra says mediaPlayback. Stopping is meant for a running
 * probe: a probe that was never started has no foreground to leave.
 */
@OptIn(UnstableApi::class)
class NowBarProbeService : Service() {

    private val artwork: Bitmap by lazy {
        Bitmap.createBitmap(ART_WIDTH, ART_HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(ART_COLOR) }
    }
    private var player: ProbePlayer? = null
    private var session: MediaSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "probe stop")
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val mediaPlayback = intent?.getStringExtra(EXTRA_TYPE) == TYPE_MEDIA_PLAYBACK
        val type = if (mediaPlayback) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(session()), type)
        Log.i(TAG, "probe start " + if (mediaPlayback) TYPE_MEDIA_PLAYBACK else TYPE_CONNECTED_DEVICE)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        session?.release()
        player?.release()
        super.onDestroy()
    }

    private fun session(): MediaSession = session ?: run {
        val png = ByteArrayOutputStream().also { artwork.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val probe = ProbePlayer(png.toByteArray())
        player = probe
        MediaSession.Builder(this, probe).setId(SESSION_ID).build().also { session = it }
    }

    private fun notification(session: MediaSession): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, CHANNEL, NotificationManager.IMPORTANCE_LOW),
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(TITLE)
            .setContentText(ARTIST)
            .setLargeIcon(artwork)
            .setOngoing(true)
            .setStyle(MediaStyleNotificationHelper.MediaStyle(session))
            .build()
    }

    /** One fake item, playing from the start; play and pause are the only commands. */
    private class ProbePlayer(artwork: ByteArray) : SimpleBasePlayer(Looper.getMainLooper()) {

        private val item = MediaItemData.Builder(SESSION_ID)
            .setMediaItem(
                MediaItem.Builder()
                    .setMediaId(SESSION_ID)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(TITLE)
                            .setArtist(ARTIST)
                            .setArtworkData(artwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                            .build(),
                    )
                    .build(),
            )
            .setDurationUs(DURATION_US)
            .build()
        private var playing = true
        private var position = PositionSupplier.getExtrapolating(0, 1f)

        override fun getState(): State = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlaylist(listOf(item))
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setContentPositionMs(position)
            .build()

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            val at = position.get()
            playing = playWhenReady
            position = if (playing) PositionSupplier.getExtrapolating(at, 1f) else PositionSupplier.getConstant(at)
            Log.i(TAG, if (playing) "probe play" else "probe pause")
            return Futures.immediateVoidFuture()
        }
    }

    private companion object {
        const val TAG = "TvCompanion"
        const val ACTION_STOP = "com.gathin.tvcompanion.PROBE_STOP"
        const val EXTRA_TYPE = "type"
        const val TYPE_CONNECTED_DEVICE = "connectedDevice"
        const val TYPE_MEDIA_PLAYBACK = "mediaPlayback"
        const val SESSION_ID = "probe"
        const val CHANNEL = "probe"
        const val NOTIFICATION_ID = 1
        const val TITLE = "Тестовая карточка"
        const val ARTIST = "ТВ-пульт"
        const val DURATION_US = 10 * 60 * 1_000_000L
        const val ART_WIDTH = 320
        const val ART_HEIGHT = 180
        const val ART_COLOR = 0xFF2E5C8A.toInt()
        val COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TIMELINE,
            )
            .build()
    }
}
