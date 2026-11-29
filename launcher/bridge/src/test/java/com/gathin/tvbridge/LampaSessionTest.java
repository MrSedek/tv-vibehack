package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.media.session.PlaybackState;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class LampaSessionTest {

    private static final String PKG = "top.rootu.lampa";

    private static JSONObject series() throws Exception {
        return new JSONObject("{\"active\":true,\"playing\":true,\"title\":\"S1 / Серия 2\","
                + "\"card\":{\"id\":1,\"title\":\"Ганнибал\"},\"current\":754.2,\"duration\":2600,\"episodes\":13}");
    }

    /** Lampa's state as NowSource makes it, the position reported at {@code at}. */
    private static NowState lampa(JSONObject s, String art, long at) {
        return LampaNow.from(s, true, PKG, art, at, 1_000);
    }

    @Test
    public void shownOnlyWithThePlayerOpenAndLampaInFront() throws Exception {
        NowState playing = lampa(series(), null, 0);
        assertTrue(LampaSession.shows(playing, PKG, PKG));
        // Lampa paused behind another app must not take that app's Play/Pause.
        assertFalse(LampaSession.shows(playing, "org.smarttube.beta", PKG));
        assertFalse(LampaSession.shows(playing, null, PKG));
        // Player closed or plugin quiet: NowSource has no Lampa state.
        assertFalse(LampaSession.shows(null, PKG, PKG));
    }

    @Test
    public void stateFollowsWhatThePhoneSees() throws Exception {
        assertEquals(PlaybackState.STATE_PLAYING, LampaSession.stateOf(lampa(series(), null, 0).state));
        assertEquals(PlaybackState.STATE_PAUSED, LampaSession.stateOf(lampa(series().put("playing", false), null, 0).state));
        assertEquals(PlaybackState.STATE_BUFFERING, LampaSession.stateOf("buffering"));
    }

    @Test
    public void nextAndPreviousOnlyWithAPlaylist() throws Exception {
        long always = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND
                | PlaybackState.ACTION_STOP;
        long both = PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        assertEquals(always | both, LampaSession.actionsOf(lampa(series(), null, 0).can));
        assertEquals(always, LampaSession.actionsOf(lampa(series().put("episodes", 1), null, 0).can));
        assertEquals(always | PlaybackState.ACTION_SKIP_TO_NEXT, LampaSession.actionsOf(Collections.singletonList("next")));
        assertEquals(always | PlaybackState.ACTION_SKIP_TO_PREVIOUS, LampaSession.actionsOf(Arrays.asList("pause", "prev")));
    }

    @Test
    public void playbackIsPublishedAgainOnlyWhenItMatters() throws Exception {
        NowState shown = lampa(series(), null, 10_000);
        // A second later the plugin reports a second further: the published clock already has it.
        assertFalse(LampaSession.needsPlayback(shown, lampa(series().put("current", 755.2), null, 11_000), 11_000));
        // A seek.
        assertTrue(LampaSession.needsPlayback(shown, lampa(series().put("current", 600), null, 11_000), 11_000));
        // Paused.
        assertTrue(LampaSession.needsPlayback(shown, lampa(series().put("playing", false).put("current", 755.2), null, 11_000), 11_000));
        // The playlist went away: no next or previous any more.
        assertTrue(LampaSession.needsPlayback(shown, lampa(series().put("episodes", 1).put("current", 755.2), null, 11_000), 11_000));
        assertTrue(LampaSession.needsPlayback(null, shown, 10_000));
    }

    @Test
    public void pausedPlaybackStaysWhileThePositionStands() throws Exception {
        NowState paused = lampa(series().put("playing", false), null, 10_000);
        assertFalse(LampaSession.needsPlayback(paused, lampa(series().put("playing", false), null, 60_000), 60_000));
    }

    @Test
    public void metadataStaysWhileOnlyThePositionMoves() throws Exception {
        NowState shown = lampa(series(), "art1", 0);
        assertTrue(LampaSession.sameMetadata(shown, lampa(series().put("current", 5).put("playing", false), "art1", 9_000)));
        // The next episode.
        assertFalse(LampaSession.sameMetadata(shown, lampa(series().put("title", "S1 / Серия 3"), "art1", 0)));
        // The poster arrived in the cache.
        assertFalse(LampaSession.sameMetadata(lampa(series(), null, 0), shown));
        // The length became known.
        assertFalse(LampaSession.sameMetadata(shown, lampa(series().put("duration", 2700), "art1", 0)));
        assertFalse(LampaSession.sameMetadata(null, shown));
    }
}
