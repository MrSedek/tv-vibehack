package com.gathin.tvcompanion.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import com.gathin.tvcompanion.bridge.Ctl
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode

/** A button beside play/pause; [PlayerMapping.buttons] lists the back slot's first, then the forward slot's, then the menu's. */
enum class SlotButton { SKIP_BACK_10, SKIP_FORWARD_10, PREV, NEXT }

/** How a [Mirror] looks to Media3: player state, available commands, buttons, and seeks back as [Ctl]. */
object PlayerMapping {

    /** How far the ±10 s buttons skip. */
    const val SKIP_MS = 10_000L

    /** The TV's volume works whether or not anything plays. */
    private val VOLUME = setOf(
        Player.COMMAND_GET_DEVICE_VOLUME,
        Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
        Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
    )

    private val PLAYING = setOf(
        Player.COMMAND_PLAY_PAUSE,
        Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
        Player.COMMAND_GET_METADATA,
        Player.COMMAND_GET_TIMELINE,
    )

    private val SEEK = setOf(
        Player.COMMAND_SEEK_BACK,
        Player.COMMAND_SEEK_FORWARD,
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
    )

    /** "skip": ±10 s, with no seeking to a point. */
    private val SKIP = setOf(Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD)

    fun playbackState(m: Mirror): Int = when (m.playback) {
        Playback.PLAYING, Playback.PAUSED -> Player.STATE_READY
        Playback.BUFFERING -> Player.STATE_BUFFERING
        Playback.IDLE -> Player.STATE_IDLE
    }

    /** Buffering wants to play, so Media3 shows a pause button rather than a play button. */
    fun playWhenReady(m: Mirror): Boolean = m.playback == Playback.PLAYING || m.playback == Playback.BUFFERING

    fun commands(m: Mirror): Set<Int> = buildSet {
        addAll(VOLUME)
        if (m.playback != Playback.IDLE) {
            addAll(PLAYING)
            if ("seek" in m.can) addAll(SEEK)
            if ("skip" in m.can) addAll(SKIP)
        }
    }

    /** A duration of 0 means the TV does not know it. */
    fun durationUs(m: Mirror): Long = if (m.durationMs > 0) m.durationMs * 1_000 else C.TIME_UNSET

    /**
     * The back slot holds PREV, or else SKIP_BACK_10 when the player seeks or skips; the forward slot
     * NEXT, or else SKIP_FORWARD_10. A ±10 s button that found no slot follows them, into the overflow menu.
     */
    fun buttons(m: Mirror): List<SlotButton> {
        val seek = "seek" in m.can || "skip" in m.can
        val out = mutableListOf<SlotButton>()
        when {
            "prev" in m.can -> out += SlotButton.PREV
            seek -> out += SlotButton.SKIP_BACK_10
        }
        when {
            "next" in m.can -> out += SlotButton.NEXT
            seek -> out += SlotButton.SKIP_FORWARD_10
        }
        if (seek) {
            if (SlotButton.SKIP_BACK_10 !in out) out += SlotButton.SKIP_BACK_10
            if (SlotButton.SKIP_FORWARD_10 !in out) out += SlotButton.SKIP_FORWARD_10
        }
        return out
    }

    /**
     * The [CommandButton] slot of each of [buttons], by its kind rather than its place in the list:
     * the first PREV or SKIP_BACK_10 takes the back slot, the first NEXT or SKIP_FORWARD_10 the
     * forward slot, the rest go to the overflow menu. [buttons] can hold NEXT alone.
     */
    @OptIn(UnstableApi::class)
    fun slots(buttons: List<SlotButton>): List<Int> {
        var back = false
        var forward = false
        return buttons.map { b ->
            when (b) {
                SlotButton.PREV, SlotButton.SKIP_BACK_10 -> if (back) CommandButton.SLOT_OVERFLOW else CommandButton.SLOT_BACK.also { back = true }
                SlotButton.NEXT, SlotButton.SKIP_FORWARD_10 -> if (forward) CommandButton.SLOT_OVERFLOW else CommandButton.SLOT_FORWARD.also { forward = true }
            }
        }
    }

    /**
     * The bridge command for a Media3 seek: back and forward skip 10 s, a seek within the item goes to
     * [positionMs]. Anything else is null; next and prev arrive as the session's own commands.
     */
    fun ctl(seekCommand: Int, positionMs: Long): Ctl? = when (seekCommand) {
        Player.COMMAND_SEEK_BACK -> Ctl("skip", -SKIP_MS)
        Player.COMMAND_SEEK_FORWARD -> Ctl("skip", SKIP_MS)
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> Ctl("seek", positionMs)
        else -> null
    }

    /** The media key for a Media3 seek on a key player ([Mirror.keys]): Rewind and Fast Forward move it 10 s. */
    fun key(seekCommand: Int): RemoteKeyCode? = when (seekCommand) {
        Player.COMMAND_SEEK_BACK -> RemoteKeyCode.KEYCODE_MEDIA_REWIND
        Player.COMMAND_SEEK_FORWARD -> RemoteKeyCode.KEYCODE_MEDIA_FAST_FORWARD
        else -> null
    }

    /** Play/Pause for a key player asked to play or not ([playWhenReady]); null when it already does. */
    fun playPauseKey(m: Mirror, playWhenReady: Boolean): RemoteKeyCode? =
        if (playWhenReady != playWhenReady(m)) RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE else null
}
