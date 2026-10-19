package com.gathin.tvcompanion.bridge

/** When to try the bridge again after a dropped connection, and when to stop trying. */
object Reconnect {

    /** Pauses before attempts 0, 1, 2…; every attempt after the last step waits as long as it. */
    val STEPS_MS = listOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L)

    /** The TV counts as gone once the bridge has not answered for this long. */
    const val AWAY_AFTER_MS = 120_000L

    /** The pause between attempts while the TV is asleep; a passive mDNS watch catches it waking sooner. */
    const val ASLEEP_RETRY_MS = 60_000L

    fun delayMs(attempt: Int): Long = STEPS_MS[attempt.coerceIn(0, STEPS_MS.lastIndex)]

    /** Whether the bridge, last heard from at [lastHomeAt], is gone by [now] (same clock, in ms). */
    fun isAway(lastHomeAt: Long, now: Long): Boolean = now - lastHomeAt >= AWAY_AFTER_MS
}
