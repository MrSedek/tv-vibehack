package com.gathin.tvcompanion.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LookAroundTest {
    @Test fun awakeFailureLooks() = assertTrue(LookAround().due(connected = false, asleep = false))
    @Test fun connectionNeverLooks() = assertFalse(LookAround().due(connected = true, asleep = false))
    @Test fun asleepFailureDoesNotLook() = assertFalse(LookAround().due(connected = false, asleep = true))
    @Test fun askedAsleepFailureLooksOnce() {
        val l = LookAround().apply { ask() }
        assertEquals(listOf(true, false), List(2) { l.due(connected = false, asleep = true) })
    }
    @Test fun askingTwiceStillLooksOnce() {
        val l = LookAround().apply { ask(); ask() }
        assertEquals(listOf(true, false), List(2) { l.due(connected = false, asleep = true) })
    }
    @Test fun aConnectionSpendsTheAsk() {
        val l = LookAround().apply { ask() }
        assertEquals(listOf(false, false), listOf(l.due(connected = true, asleep = true), l.due(connected = false, asleep = true)))
    }
    @Test fun anAwakeFailureSpendsTheAsk() {
        val l = LookAround().apply { ask() }
        assertEquals(listOf(true, false), listOf(l.due(connected = false, asleep = false), l.due(connected = false, asleep = true)))
    }
    @Test fun anAskAfterASpentOneLooksAgain() {
        val l = LookAround().apply { ask() }
        l.due(connected = false, asleep = true)
        l.ask()
        assertTrue(l.due(connected = false, asleep = true))
    }
}
