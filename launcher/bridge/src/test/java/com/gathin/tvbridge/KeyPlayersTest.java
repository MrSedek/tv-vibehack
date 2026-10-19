package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class KeyPlayersTest {

    @Test
    public void playsWhileMusicPlaysWithThePlayerInFront() {
        assertEquals("playing", KeyPlayers.stateOf(true, true, false));
    }

    @Test
    public void pausedOnceItHasPlayed() {
        assertEquals("paused", KeyPlayers.stateOf(true, false, true));
    }

    // HDrezka's catalogue, before anything has played: nothing to show.
    @Test
    public void inFrontWithoutPlayingIsNothing() {
        assertNull(KeyPlayers.stateOf(true, false, false));
    }

    // Music from another app while something else is in front.
    @Test
    public void anotherAppInFrontIsNothing() {
        assertNull(KeyPlayers.stateOf(false, true, true));
    }
}
