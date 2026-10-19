package com.gathin.tvcompanion.player

import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import kotlin.math.abs

/**
 * The TV's volume as the Remote service reports it. A TV that reports no numbers (max 0: the stick
 * sets the volume over HDMI-CEC) gets a nominal scale whose level stays in the middle, so the phone's
 * slider and rocker still send steps and the shown level never creeps to an end.
 */
class TvVolume {

    @get:Synchronized
    var max: Int = NOMINAL_MAX
        private set

    @get:Synchronized
    var level: Int = NOMINAL_LEVEL
        private set

    @get:Synchronized
    var muted: Boolean = false
        private set

    /** [level], [max] and [muted] read together. */
    data class Snapshot(val level: Int, val max: Int, val muted: Boolean)

    /** Until the TV reports real numbers, the scale is the nominal one. */
    private var nominal = true

    @Synchronized
    fun reported(level: Int, max: Int, muted: Boolean) {
        nominal = max <= 0
        this.max = if (nominal) NOMINAL_MAX else max
        this.level = if (nominal) NOMINAL_LEVEL else level
        this.muted = muted
    }

    /** The level, scale and mute as one report left them; reading them one by one could mix two reports. */
    @Synchronized
    fun snapshot(): Snapshot = Snapshot(level, max, muted)

    /**
     * The volume key and how many presses move the level toward [target] (kept within the scale), at
     * most [MAX_STEPS] per change; null when it is already there. On a real scale the level becomes
     * the one those presses reach; the nominal level stays in the middle.
     */
    @Synchronized
    fun keysToReach(target: Int): Pair<RemoteKeyCode, Int>? {
        val diff = target.coerceIn(0, max) - level
        if (diff == 0) return null
        val steps = minOf(abs(diff), MAX_STEPS)
        if (!nominal) level += if (diff > 0) steps else -steps
        return (if (diff > 0) RemoteKeyCode.KEYCODE_VOLUME_UP else RemoteKeyCode.KEYCODE_VOLUME_DOWN) to steps
    }

    companion object {
        const val NOMINAL_MAX = 20
        const val NOMINAL_LEVEL = 10

        /** Presses sent for one change of the slider. */
        const val MAX_STEPS = 5
    }
}
