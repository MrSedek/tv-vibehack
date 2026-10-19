package com.gathin.tvcompanion.player

import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvVolumeTest {
    @Test fun stickWithoutNumbersUsesANominalScale() {
        val v = TvVolume(); v.reported(level = 0, max = 0, muted = false)
        assertEquals(20, v.max); assertEquals(10, v.level)
    }
    @Test fun stepsAreCappedAtFivePerChange() = assertEquals(RemoteKeyCode.KEYCODE_VOLUME_UP to 5, TvVolume().keysToReach(19))
    @Test fun nominalLevelSnapsBack() { val v = TvVolume(); v.keysToReach(12); assertEquals(10, v.level) }
    @Test fun realNumbersAreMirrored() {
        val v = TvVolume(); v.reported(level = 7, max = 15, muted = false)
        assertEquals(RemoteKeyCode.KEYCODE_VOLUME_DOWN to 2, v.keysToReach(5)); assertEquals(5, v.level)
    }
    @Test fun targetBeyondTheScaleStopsAtItsEnd() {
        val v = TvVolume(); v.reported(level = 14, max = 15, muted = false)
        assertEquals(RemoteKeyCode.KEYCODE_VOLUME_UP to 1, v.keysToReach(20)); assertEquals(15, v.level)
    }
    @Test fun sameLevelSendsNothing() = assertNull(TvVolume().keysToReach(10))
    @Test fun snapshotReadsLevelScaleAndMuteTogether() {
        val v = TvVolume(); v.reported(level = 7, max = 15, muted = true)
        assertEquals(TvVolume.Snapshot(level = 7, max = 15, muted = true), v.snapshot())
    }
}
