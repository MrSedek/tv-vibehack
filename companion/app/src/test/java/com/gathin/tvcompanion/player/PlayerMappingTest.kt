package com.gathin.tvcompanion.player

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import com.gathin.tvcompanion.bridge.Ctl
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerMappingTest {
    private fun m(p: Playback, can: Set<String> = setOf("pause", "seek"), dur: Long = 600_000) =
        Mirror(p, "org.smarttube.beta", "Big Buck Bunny", null, null, 10_000, dur, if (p == Playback.PLAYING) 1f else 0f, can)

    @Test fun playingIsReadyAndPlaying() {
        assertEquals(Player.STATE_READY, PlayerMapping.playbackState(m(Playback.PLAYING))); assertTrue(PlayerMapping.playWhenReady(m(Playback.PLAYING)))
    }
    @Test fun pausedIsReadyNotPlaying() {
        assertEquals(Player.STATE_READY, PlayerMapping.playbackState(m(Playback.PAUSED))); assertFalse(PlayerMapping.playWhenReady(m(Playback.PAUSED)))
    }
    @Test fun bufferingWantsToPlay() {
        assertEquals(Player.STATE_BUFFERING, PlayerMapping.playbackState(m(Playback.BUFFERING))); assertTrue(PlayerMapping.playWhenReady(m(Playback.BUFFERING)))
    }
    @Test fun idleHasNoCommands() {
        assertEquals(Player.STATE_IDLE, PlayerMapping.playbackState(Mirror.IDLE))
        assertEquals(emptySet<Int>(), PlayerMapping.commands(Mirror.IDLE))
    }
    // The phone's volume rocker stays the phone's: the session offers no device volume to take it.
    @Test fun noDeviceVolumeWhilePlaying() =
        assertFalse(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS in PlayerMapping.commands(m(Playback.PLAYING)))
    @Test fun noSeekButtonsWithoutSeek() {
        val x = m(Playback.PLAYING, setOf("pause"))
        assertFalse(Player.COMMAND_SEEK_BACK in PlayerMapping.commands(x)); assertEquals(emptyList<SlotButton>(), PlayerMapping.buttons(x))
    }
    @Test fun seekGivesTenSecondButtons() {
        val c = PlayerMapping.commands(m(Playback.PLAYING))
        assertTrue(c.containsAll(setOf(Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)))
        assertEquals(listOf(SlotButton.SKIP_BACK_10, SlotButton.SKIP_FORWARD_10), PlayerMapping.buttons(m(Playback.PLAYING)))
    }
    @Test fun nextAndPrevTakeTheSlots() = assertEquals(
        listOf(SlotButton.PREV, SlotButton.NEXT, SlotButton.SKIP_BACK_10, SlotButton.SKIP_FORWARD_10),
        PlayerMapping.buttons(m(Playback.PLAYING, setOf("pause", "seek", "next", "prev"))))
    @Test fun aTenSecondButtonWithoutASlotGoesToTheMenu() {
        assertEquals(listOf(SlotButton.PREV, SlotButton.SKIP_FORWARD_10, SlotButton.SKIP_BACK_10),
            PlayerMapping.buttons(m(Playback.PLAYING, setOf("pause", "seek", "prev"))))
        assertEquals(listOf(SlotButton.SKIP_BACK_10, SlotButton.NEXT, SlotButton.SKIP_FORWARD_10),
            PlayerMapping.buttons(m(Playback.PLAYING, setOf("pause", "seek", "next"))))
    }
    @Test fun unknownDurationIsUnset() = assertEquals(C.TIME_UNSET, PlayerMapping.durationUs(m(Playback.PLAYING, dur = 0)))
    @Test fun skipGivesTenSecondButtonsWithoutASeekBar() {
        val x = m(Playback.PLAYING, setOf("pause", "skip"), dur = 0)
        val c = PlayerMapping.commands(x)
        assertTrue(c.containsAll(setOf(Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD)))
        assertFalse(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM in c)
        assertEquals(listOf(SlotButton.SKIP_BACK_10, SlotButton.SKIP_FORWARD_10), PlayerMapping.buttons(x))
    }
    // HDrezka: Play/Pause toggles, Fast Forward and Rewind move 10 s (tried on the TV 2026-10-19).
    @Test fun keyPlayersArePressedNotSentToTheBridge() {
        assertEquals(RemoteKeyCode.KEYCODE_MEDIA_REWIND, PlayerMapping.key(Player.COMMAND_SEEK_BACK))
        assertEquals(RemoteKeyCode.KEYCODE_MEDIA_FAST_FORWARD, PlayerMapping.key(Player.COMMAND_SEEK_FORWARD))
        assertNull(PlayerMapping.key(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
    }
    @Test fun playPauseIsPressedOnlyForAChange() {
        assertEquals(RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE, PlayerMapping.playPauseKey(m(Playback.PLAYING), playWhenReady = false))
        assertEquals(RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE, PlayerMapping.playPauseKey(m(Playback.PAUSED), playWhenReady = true))
        assertNull(PlayerMapping.playPauseKey(m(Playback.PLAYING), playWhenReady = true))
    }
    @Test fun seekCommandsBecomeCtl() {
        assertEquals(Ctl("skip", -10_000), PlayerMapping.ctl(Player.COMMAND_SEEK_BACK, 0))
        assertEquals(Ctl("skip", 10_000), PlayerMapping.ctl(Player.COMMAND_SEEK_FORWARD, 0))
        assertEquals(Ctl("seek", 42_000), PlayerMapping.ctl(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, 42_000))
        assertNull(PlayerMapping.ctl(Player.COMMAND_SEEK_TO_DEFAULT_POSITION, 0))
    }
    // Slots go by the kind of button, not by its place in the list (controller ruling for Task 9).
    @Test fun aLoneNextTakesTheForwardSlot() =
        assertEquals(listOf(CommandButton.SLOT_FORWARD), PlayerMapping.slots(PlayerMapping.buttons(m(Playback.PLAYING, can = setOf("next")))))
    @Test fun aLonePrevTakesTheBackSlot() =
        assertEquals(listOf(CommandButton.SLOT_BACK), PlayerMapping.slots(listOf(SlotButton.PREV)))
    @Test fun tenSecondButtonsTakeBothSlotsWithoutNextAndPrev() = assertEquals(
        listOf(CommandButton.SLOT_BACK, CommandButton.SLOT_FORWARD),
        PlayerMapping.slots(listOf(SlotButton.SKIP_BACK_10, SlotButton.SKIP_FORWARD_10)))
    @Test fun theFirstOfEachKindTakesItsSlotTheRestGoToTheMenu() = assertEquals(
        listOf(CommandButton.SLOT_BACK, CommandButton.SLOT_FORWARD, CommandButton.SLOT_OVERFLOW, CommandButton.SLOT_OVERFLOW),
        PlayerMapping.slots(PlayerMapping.buttons(m(Playback.PLAYING, can = setOf("pause", "seek", "next", "prev")))))
    @Test fun nextWithSeekPutsTheBackSkipInTheBackSlot() = assertEquals(
        listOf(CommandButton.SLOT_BACK, CommandButton.SLOT_FORWARD, CommandButton.SLOT_OVERFLOW),
        PlayerMapping.slots(PlayerMapping.buttons(m(Playback.PLAYING, can = setOf("seek", "next")))))
}
