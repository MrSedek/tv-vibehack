package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class NowPlayingTest {

    private static NowState s(String state, String title, long pos, long posAt, long changedAt) {
        return new NowState(state, "org.smarttube.beta", "SmartTube", title, "Blender", pos, 600_000, 1f, posAt,
                null, Arrays.asList("pause", "seek"), changedAt);
    }

    @Test
    public void choosesThePlayingSessionOverAPausedOne() {
        NowState paused = s("paused", "A", 0, 0, 900), playing = s("playing", "B", 0, 0, 100);
        assertSame(playing, NowPlaying.choose(Arrays.asList(paused, playing)));
    }

    @Test
    public void choosesTheMostRecentlyStartedOfTwoPlaying() {
        NowState old = s("playing", "A", 0, 0, 100), fresh = s("playing", "B", 0, 0, 500);
        assertSame(fresh, NowPlaying.choose(Arrays.asList(old, fresh)));
    }

    @Test
    public void fallsBackToTheLatestPausedOrBuffering() {
        NowState paused = s("paused", "A", 0, 0, 100), buffering = s("buffering", "B", 0, 0, 300);
        assertSame(buffering, NowPlaying.choose(Arrays.asList(paused, buffering)));
    }

    @Test
    public void nothingActiveIsIdle() {
        assertTrue(NowPlaying.choose(Collections.emptyList()).isIdle());
        assertTrue(NowPlaying.choose(Collections.singletonList(NowState.IDLE)).isIdle());
    }

    @Test
    public void positionRunsOnWhilePlaying() {
        assertEquals(13_000, s("playing", "A", 10_000, 1_000, 0).positionAt(4_000));
    }

    @Test
    public void positionStopsAtTheEnd() {
        assertEquals(600_000, s("playing", "A", 599_000, 0, 0).positionAt(10_000));
    }

    @Test
    public void unknownDurationDoesNotClamp() {
        NowState live = new NowState("playing", "a", null, null, null, 5_000, 0, 1f, 0, null, Collections.emptyList(), 0);
        assertEquals(15_000, live.positionAt(10_000));
    }

    @Test
    public void pausedPositionStaysPut() {
        assertEquals(10_000, s("paused", "A", 10_000, 1_000, 0).positionAt(9_000));
    }

    @Test
    public void firstStateIsAlwaysSent() {
        assertTrue(NowPlaying.needsSend(null, NowState.IDLE, 0));
    }

    @Test
    public void sendsWhenTheTitleChanges() {
        assertTrue(NowPlaying.needsSend(s("playing", "A", 0, 0, 0), s("playing", "B", 0, 0, 0), 0));
    }

    @Test
    public void sendsWhenPaused() {
        assertTrue(NowPlaying.needsSend(s("playing", "A", 10_000, 0, 0), s("paused", "A", 10_000, 0, 50), 0));
    }

    @Test
    public void doesNotSendForPositionThatFollowsTheClock() {
        assertFalse(NowPlaying.needsSend(s("playing", "A", 10_000, 1_000, 0), s("playing", "A", 13_000, 4_000, 0), 4_000));
    }

    @Test
    public void sendsWhenPositionJumpsMoreThanTwoSeconds() {
        assertTrue(NowPlaying.needsSend(s("playing", "A", 10_000, 1_000, 0), s("playing", "A", 60_000, 4_000, 0), 4_000));
    }

    @Test
    public void throttleWaitsAQuarterSecond() {
        assertEquals(150, NowPlaying.delayBeforeSend(1_000, 1_100));
        assertEquals(0, NowPlaying.delayBeforeSend(1_000, 1_300));
    }
}
