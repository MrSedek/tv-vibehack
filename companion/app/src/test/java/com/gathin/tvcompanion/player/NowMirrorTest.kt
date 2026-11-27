package com.gathin.tvcompanion.player

import com.gathin.tvcompanion.bridge.NowInfo
import com.gathin.tvcompanion.bridge.ShelfItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NowMirrorTest {
    private val key = "org.smarttube.beta|id:aqz-KE-bpKQ"
    private val shelf = listOf(ShelfItem(key, "org.smarttube.beta", "Big Buck Bunny", "Blender", 1_000, 600_000, "0123456789abcdef"))
    private fun now(title: String?, app: String = "org.smarttube.beta", state: String = "playing") =
        NowInfo(state, app, "SmartTube", title, null, 10_000, 600_000, 1f, null, setOf("pause", "seek"))

    @Test fun titleFromTheShelfItemThePhoneOpened() {
        val m = NowMirror.of(now(null), shelf, key)
        assertEquals("Big Buck Bunny", m.title); assertEquals("Blender", m.subtitle); assertEquals("0123456789abcdef", m.artId)
    }
    @Test fun aTitleOfItsOwnWins() {
        val m = NowMirror.of(now("Sintel"), shelf, key)
        assertEquals("Sintel", m.title); assertEquals("SmartTube", m.subtitle); assertNull(m.artId)
    }
    @Test fun anotherAppDoesNotBorrowTheOpenedItem() = assertEquals("VK Видео",
        NowMirror.of(NowInfo("playing", "com.vk.tv", "VK Видео", null, null, 0, 0, 1f, null, emptySet()), shelf, key).title)
    @Test fun noTitleAnywhereShowsTheAppLabel() {
        val m = NowMirror.of(now(null), shelf, null)
        assertEquals("SmartTube", m.title); assertNull(m.subtitle)
    }
    @Test fun aKeyPlayerStaysOne() = assertEquals(true, NowMirror.of(
        NowInfo("paused", "ru.astroapps.hdrezka", "HDrezka", null, null, 0, 0, 0f, null, setOf("pause", "skip"), keys = true), shelf, null).keys)
    @Test fun pausedDoesNotRun() = assertEquals(0f, NowMirror.of(now("x", state = "paused"), shelf, null).speed)
    @Test fun unknownStatesAreIdle() {
        assertEquals(Playback.IDLE, NowMirror.of(NowInfo.IDLE, shelf, key).playback)
        assertEquals(Playback.IDLE, NowMirror.of(now("x", state = "stopped"), shelf, key).playback)
    }
    @Test fun openedKeyLastsUntilAnotherAppPlaysOrATitleComes() {
        assertEquals(key, NowMirror.keepOpenedKey(key, now(null)))
        assertEquals(key, NowMirror.keepOpenedKey(key, NowInfo.IDLE))
        assertNull(NowMirror.keepOpenedKey(key, now(null, app = "com.vk.tv")))
        assertNull(NowMirror.keepOpenedKey(key, now("Sintel")))
    }
}
