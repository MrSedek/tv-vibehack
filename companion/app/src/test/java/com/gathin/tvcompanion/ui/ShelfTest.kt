package com.gathin.tvcompanion.ui

import com.gathin.tvcompanion.bridge.ShelfItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShelfTest {
    private val labels = mapOf("com.vkontakte.android" to "VK Video")

    private fun item(title: String? = null, pos: Long = 0, dur: Long = 0, app: String = "com.vkontakte.android") =
        ShelfItem("$app|app", app, title, null, pos, dur, null)

    @Test fun titleIsTheItemsOwn() = assertEquals("Котики", Shelf.title(item("Котики"), labels))
    @Test fun noTitleTakesTheAppLabel() = assertEquals("VK Video", Shelf.title(item(null), labels))
    @Test fun blankTitleTakesTheAppLabel() = assertEquals("VK Video", Shelf.title(item(""), labels))
    @Test fun noTitleNorLabelShowsThePackage() = assertEquals("org.example.tv", Shelf.title(item(null, app = "org.example.tv"), labels))

    @Test fun progressIsPositionOverLength() = assertEquals(0.25f, Shelf.progress(item(pos = 30_000, dur = 120_000))!!, 0f)
    @Test fun unknownLengthHasNoProgress() = assertNull(Shelf.progress(item(pos = 30_000, dur = 0)))
    @Test fun progressStaysInsideTheBar() {
        assertEquals(1f, Shelf.progress(item(pos = 130_000, dur = 120_000))!!, 0f)
        assertEquals(0f, Shelf.progress(item(pos = -5, dur = 120_000))!!, 0f)
    }
}
