package com.gathin.tvcompanion.ui

import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TouchpadTest {
    @Test fun horizontalSwipeGivesRightSteps() = assertEquals(Swipe(RemoteKeyCode.KEYCODE_DPAD_RIGHT, 2), Touchpad.steps(130f, 20f, 48f))
    @Test fun upwardSwipeGivesUpSteps() = assertEquals(Swipe(RemoteKeyCode.KEYCODE_DPAD_UP, 2), Touchpad.steps(10f, -100f, 48f))
    @Test fun leftAndDownToo() {
        assertEquals(Swipe(RemoteKeyCode.KEYCODE_DPAD_LEFT, 1), Touchpad.steps(-50f, 0f, 48f))
        assertEquals(Swipe(RemoteKeyCode.KEYCODE_DPAD_DOWN, 3), Touchpad.steps(0f, 150f, 48f))
    }
    @Test fun shortMovesGiveNothing() = assertNull(Touchpad.steps(30f, 20f, 48f))
}
