package com.gathin.tvcompanion.bridge

import java.util.concurrent.atomic.AtomicBoolean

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

/**
 * Whether an attempt that did not reach the bridge looks for it at other addresses. It does, unless
 * the TV is asleep: its stick is off the network then, and looking finds nothing. A stick back from
 * standby may come back at another address, though, so an [ask] (the stick announcing its bridge,
 * the app opening) makes the next failed attempt look all the same, once.
 */
internal class LookAround {

    private val asked = AtomicBoolean(false)

    /** The next attempt that fails looks, asleep or not; asking again before then changes nothing. */
    fun ask() = asked.set(true)

    /** Whether the attempt that just ended looks; every attempt spends an [ask], connected or not. */
    fun due(connected: Boolean, asleep: Boolean): Boolean {
        val wasAsked = asked.getAndSet(false)
        return !connected && (!asleep || wasAsked)
    }
}
