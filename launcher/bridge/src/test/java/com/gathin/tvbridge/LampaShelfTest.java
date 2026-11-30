package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class LampaShelfTest {

    private static final String PKG = "top.rootu.lampa";

    private static JSONObject state(boolean active, boolean playing, String player, double current, String cardJson) {
        try {
            JSONObject o = new JSONObject().put("active", active).put("playing", playing)
                    .put("title", player).put("current", current).put("duration", 2700);
            if (cardJson != null) o.put("card", new JSONObject(cardJson));
            return o;
        } catch (JSONException e) {
            throw new AssertionError(e);
        }
    }

    private static final String SERIES = "{\"id\":40008,\"title\":\"Dark\",\"type\":\"tv\",\"poster\":\"https://img/p.jpg\"}";

    @Test
    public void pauseSnapshotsTheNewState() {
        JSONObject before = state(true, true, "S01E02", 600, SERIES);
        JSONObject after = state(true, false, "S01E02", 612.5, SERIES);
        WatchItem w = LampaShelf.snapshot(before, after, PKG, 99L);
        assertNotNull(w);
        assertEquals(PKG, w.pkg);
        assertEquals("tmdb:tv:40008", w.mediaId);
        assertEquals("Dark", w.title);
        assertEquals("S01E02", w.subtitle);
        assertEquals("https://img/p.jpg", w.artUrl);
        assertEquals(612_500, w.positionMs);
        assertEquals(2_700_000, w.durationMs);
        assertEquals(99L, w.updatedAt);
        assertTrue(w.keepWhenFinished);
    }

    @Test
    public void episodeChangeSnapshotsTheOldEpisode() {
        JSONObject before = state(true, true, "S01E02", 2650, SERIES);
        JSONObject after = state(true, true, "S01E03", 0, SERIES);
        WatchItem w = LampaShelf.snapshot(before, after, PKG, 1L);
        assertNotNull(w);
        assertEquals("S01E02", w.subtitle);
        assertEquals(2_650_000, w.positionMs);
    }

    @Test
    public void closingThePlayerSnapshotsTheLastState() {
        JSONObject before = state(true, true, "S01E02", 700, SERIES);
        JSONObject after = state(false, false, null, 0, null);
        WatchItem w = LampaShelf.snapshot(before, after, PKG, 1L);
        assertNotNull(w);
        assertEquals(700_000, w.positionMs);
        assertEquals("Dark", w.title);
    }

    @Test
    public void positionAdvancingWhilePlayingIsNotASnapshot() {
        JSONObject before = state(true, true, "S01E02", 600, SERIES);
        JSONObject after = state(true, true, "S01E02", 601, SERIES);
        assertNull(LampaShelf.snapshot(before, after, PKG, 1L));
    }

    @Test
    public void nothingOpenIsNotASnapshot() {
        assertNull(LampaShelf.snapshot(null, state(true, false, "x", 50, null), PKG, 1L));
        assertNull(LampaShelf.snapshot(state(false, false, null, 0, null), state(false, false, null, 0, null), PKG, 1L));
        assertNull(LampaShelf.snapshot(state(true, false, "x", 50, null), null, PKG, 1L));
    }

    @Test
    public void staysPausedUnchangedIsNotASnapshotAgain() {
        JSONObject paused = state(true, false, "S01E02", 612, SERIES);
        assertNull(LampaShelf.snapshot(paused, state(true, false, "S01E02", 612, SERIES), PKG, 1L));
    }

    @Test
    public void withoutATmdbCardNothingIsFiled() {
        JSONObject before = state(true, true, "Some Film.mkv", 600, null);
        JSONObject after = state(true, false, "Some Film.mkv", 640, null);
        assertNull(LampaShelf.snapshot(before, after, PKG, 1L));
        String noId = "{\"title\":\"Interstellar\",\"type\":\"movie\"}";
        assertNull(LampaShelf.snapshot(state(true, true, "x", 600, noId), state(true, false, "x", 640, noId), PKG, 1L));
        // a closed player files the old state: still nothing without a card
        assertNull(LampaShelf.snapshot(state(true, true, "x", 600, null), state(false, false, null, 0, null), PKG, 1L));
    }

    @Test
    public void movieDoesNotKeepWhenFinished() {
        String movie = "{\"id\":603,\"title\":\"The Matrix\",\"type\":\"movie\"}";
        WatchItem w = LampaShelf.snapshot(state(true, true, "The Matrix", 60, movie),
                state(true, false, "The Matrix", 90, movie), PKG, 1L);
        assertEquals("tmdb:movie:603", w.mediaId);
        assertFalse(w.keepWhenFinished);
    }

    @Test
    public void watchCommandFromMediaId() throws JSONException {
        JSONObject c = LampaShelf.watchCommand("tmdb:tv:1399");
        assertEquals("watch", c.getString("cmd"));
        assertEquals(1399, c.getLong("card"));
        assertEquals("tv", c.getString("type"));
        assertNull(LampaShelf.watchCommand(null));
        assertNull(LampaShelf.watchCommand("abc"));
        assertNull(LampaShelf.watchCommand("tmdb:tv:"));
    }
}
