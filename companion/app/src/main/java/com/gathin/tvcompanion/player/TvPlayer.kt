package com.gathin.tvcompanion.player

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.gathin.tvcompanion.bridge.Ctl
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import com.gathin.tvcompanion.tv.TvLink
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture

/**
 * A Media3 player that mirrors what the TV plays, for the media session behind the card. It plays
 * nothing itself: play, pause and seeks go to the bridge as [Ctl], and the TV's volume is stepped
 * with the Remote service's volume keys. Every call, [show] and [volumeChanged] included, is made on
 * the main thread.
 */
@OptIn(UnstableApi::class)
class TvPlayer(private val link: TvLink) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val handler = Handler(Looper.getMainLooper())

    private var mirror = Mirror.IDLE
    private var art: ByteArray? = null
    /** Set from each new [mirror], so a playing position moves on from when it came. */
    private var position = PositionSupplier.ZERO

    /** Commands sent to the bridge that wait for the TV to answer with a new `now`. */
    private val waiting = mutableListOf<SettableFuture<Unit>>()

    /** Shows [m], with [art] (JPEG) as its cover; a new [m] is the TV's answer to the commands waiting for one. */
    fun show(m: Mirror, art: ByteArray?) {
        val changed = m != mirror
        mirror = m
        this.art = art
        if (changed) {
            position = if (m.playback == Playback.PLAYING) {
                PositionSupplier.getExtrapolating(m.positionMs, m.speed)
            } else {
                PositionSupplier.getConstant(m.positionMs)
            }
            answered()
        }
        invalidateState()
    }

    /** The Remote service reported the TV's volume. */
    fun volumeChanged() = invalidateState()

    // PlayerMapping.commands holds Player.COMMAND_* values only; lint can't see that through a Set<Int>.
    @SuppressLint("WrongConstant")
    override fun getState(): State {
        val m = mirror
        val volume = link.remote.volume.snapshot()
        val commands = Player.Commands.Builder().addAll(*PlayerMapping.commands(m).toIntArray()).build()
        return State.Builder()
            .setAvailableCommands(commands)
            .setPlaylist(if (m.playback == Playback.IDLE) emptyList() else listOf(item(m)))
            .setPlaybackState(PlayerMapping.playbackState(m))
            .setPlayWhenReady(PlayerMapping.playWhenReady(m), Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setPlaybackParameters(PlaybackParameters(if (m.speed > 0f) m.speed else 1f))
            .setContentPositionMs(position)
            // So that a skip shows where the TV will be while its answer is on the way.
            .setSeekBackIncrementMs(PlayerMapping.SKIP_MS)
            .setSeekForwardIncrementMs(PlayerMapping.SKIP_MS)
            .setDeviceInfo(DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(volume.max).build())
            .setDeviceVolume(volume.level)
            .setIsDeviceMuted(volume.muted)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (mirror.keys) {
            PlayerMapping.playPauseKey(mirror, playWhenReady)?.let(::press)
        } else {
            link.bridge.control(Ctl(if (playWhenReady) "play" else "pause"))
        }
        return untilAnswered()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (mirror.keys) {
            val key = PlayerMapping.key(seekCommand) ?: return Futures.immediateVoidFuture()
            press(key)
            return untilAnswered()
        }
        val ctl = PlayerMapping.ctl(seekCommand, positionMs) ?: return Futures.immediateVoidFuture()
        link.bridge.control(ctl)
        return untilAnswered()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        press(RemoteKeyCode.KEYCODE_VOLUME_UP)
        return Futures.immediateVoidFuture()
    }

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        press(RemoteKeyCode.KEYCODE_VOLUME_DOWN)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> {
        if (muted != link.remote.volume.muted) press(RemoteKeyCode.KEYCODE_VOLUME_MUTE)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        link.remote.volume.keysToReach(deviceVolume)?.let { (key, presses) -> repeat(presses) { press(key) } }
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        handler.removeCallbacksAndMessages(null)
        answered()
        return Futures.immediateVoidFuture()
    }

    /** One item: the TV's app and title tell it apart from the one before. */
    private fun item(m: Mirror): MediaItemData {
        val uid = "${m.app}\n${m.title}"
        val metadata = MediaMetadata.Builder()
            .setTitle(m.title)
            .setArtist(m.subtitle)
            .apply { art?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) } }
            .build()
        return MediaItemData.Builder(uid)
            .setMediaItem(MediaItem.Builder().setMediaId(uid).setMediaMetadata(metadata).build())
            .setDurationUs(PlayerMapping.durationUs(m))
            .setIsSeekable("seek" in m.can)
            .build()
    }

    private fun press(key: RemoteKeyCode) {
        if (link.remote.key(key)) Log.i(TAG, "player key $key") else Log.i(TAG, "player key $key dropped: remote not ready")
    }

    /** Done with the next new `now`, or after [ANSWER_WAIT_MS]; until then Media3 shows the state the command asked for. */
    private fun untilAnswered(): ListenableFuture<*> {
        val future = SettableFuture.create<Unit>()
        waiting += future
        handler.postDelayed({ if (waiting.remove(future)) future.set(Unit) }, ANSWER_WAIT_MS)
        return future
    }

    private fun answered() {
        val done = waiting.toList()
        waiting.clear()
        done.forEach { it.set(Unit) }
    }

    private companion object {
        const val TAG = "TvCompanion"
        const val ANSWER_WAIT_MS = 1_000L
    }
}
