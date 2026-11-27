package com.gathin.tvcompanion.player

import com.gathin.tvcompanion.bridge.Links
import com.gathin.tvcompanion.bridge.NowInfo
import com.gathin.tvcompanion.bridge.ShelfItem

enum class Playback { PLAYING, PAUSED, BUFFERING, IDLE }

/**
 * What the phone's player and card show of the TV's playback. [positionMs] was current when the `now`
 * message left the TV; [speed] is 0 unless [playback] is [Playback.PLAYING]; [can] is the bridge's
 * subset of "pause", "seek", "next", "prev".
 */
data class Mirror(
    val playback: Playback,
    val app: String?,
    val title: String?,
    val subtitle: String?,
    val artId: String?,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
    val can: Set<String>,
    /** Driven with media keys through the Remote service rather than through the bridge; see [NowInfo.keys]. */
    val keys: Boolean = false,
) {
    companion object {
        val IDLE = Mirror(Playback.IDLE, null, null, null, null, 0, 0, 0f, emptySet())
    }
}

/**
 * Turns the bridge's `now` into a [Mirror]. SmartTube opened through a link reports no title, so the
 * shelf item the phone opened ([openedKey]) lends its title, subtitle and art while its app plays
 * without a title of its own.
 */
object NowMirror {

    fun of(now: NowInfo, shelf: List<ShelfItem>, openedKey: String?): Mirror {
        val playback = playbackOf(now.state)
        if (playback == Playback.IDLE) return Mirror.IDLE
        val item = if (now.title == null && openedKey != null && Links.packageOf(openedKey) == now.app) {
            shelf.firstOrNull { it.key == openedKey }
        } else {
            null
        }
        val title = now.title ?: item?.title ?: now.label ?: now.app
        return Mirror(
            playback = playback,
            app = now.app,
            title = title,
            subtitle = now.subtitle ?: item?.subtitle ?: now.label.takeIf { it != title },
            artId = now.art ?: item?.art,
            positionMs = now.pos,
            durationMs = now.dur,
            speed = if (playback == Playback.PLAYING) now.speed else 0f,
            can = now.can,
            keys = now.keys,
        )
    }

    /**
     * The opened key to keep after [now]: dropped once another app plays or the player names what it
     * plays itself; an idle TV (the app is still starting, or between items) keeps it.
     */
    fun keepOpenedKey(openedKey: String?, now: NowInfo): String? {
        if (openedKey == null || playbackOf(now.state) == Playback.IDLE) return openedKey
        return if (Links.packageOf(openedKey) != now.app || now.title != null) null else openedKey
    }

    /** "playing", "paused" and "buffering" are themselves; "idle" and anything else is idle. */
    private fun playbackOf(state: String): Playback = when (state) {
        "playing" -> Playback.PLAYING
        "paused" -> Playback.PAUSED
        "buffering" -> Playback.BUFFERING
        else -> Playback.IDLE
    }
}
