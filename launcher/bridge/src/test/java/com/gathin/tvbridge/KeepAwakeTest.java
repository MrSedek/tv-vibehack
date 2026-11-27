package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.Deque;

public class KeepAwakeTest {

    @Test
    public void keepsAwakeOnlyForPairedPhones() {
        assertFalse(KeepAwake.wanted(true, 0));
        assertTrue(KeepAwake.wanted(true, 1));
        assertTrue(KeepAwake.wanted(true, 3));
    }

    @Test
    public void switchedOffLetsTheStickSleep() {
        assertFalse(KeepAwake.wanted(false, 1));
    }

    @Test
    public void answersEveryStandbyOfATurningOff() {
        // As measured: <Standby> at once, 15 s later as the TV drops the HDMI port, 2 min 19 s later.
        assertTrue(KeepAwake.wakesAgain(new ArrayDeque<>(), 1_000_000));
        assertTrue(KeepAwake.wakesAgain(times(1_000_000), 1_015_000));
        assertTrue(KeepAwake.wakesAgain(times(1_000_000, 1_015_000), 1_139_000));
    }

    @Test
    public void answersTwoTurningOffsInARow() {
        // Each: the power key, then <Standby> 2 s, 17 s and 2 min 21 s later.
        Deque<Long> recent = times(0, 2_000, 17_000, 30_000, 32_000, 47_000);
        assertTrue(KeepAwake.wakesAgain(recent, 141_000));
    }

    @Test
    public void letsATvThatKeepsSendingStandbyWin() {
        Deque<Long> recent = new ArrayDeque<>();
        for (int i = 0; i < KeepAwake.MAX_WAKES; i++) recent.addLast(i * 5_000L);
        assertFalse(KeepAwake.wakesAgain(recent, KeepAwake.MAX_WAKES * 5_000L));
    }

    @Test
    public void forgetsWakeUpsOlderThanTheWindow() {
        Deque<Long> recent = new ArrayDeque<>();
        for (int i = 0; i < KeepAwake.MAX_WAKES; i++) recent.addLast(i * 5_000L);
        assertTrue(KeepAwake.wakesAgain(recent, KeepAwake.WINDOW_MS + 5_000));
        assertEquals(KeepAwake.MAX_WAKES - 2, recent.size());
    }

    @Test
    public void playingJustAfterAWakeUpIsThePlayerResuming() {
        // SmartTube went from paused to playing 1.9 s after the stick was woken with the TV off.
        assertTrue(KeepAwake.resumedByWakeUp(1_000_000, 1_001_900));
        assertFalse(KeepAwake.resumedByWakeUp(1_000_000, 1_000_000 + KeepAwake.RESUME_WINDOW_MS));
    }

    private static Deque<Long> times(long... at) {
        Deque<Long> d = new ArrayDeque<>();
        for (long t : at) d.addLast(t);
        return d;
    }
}
