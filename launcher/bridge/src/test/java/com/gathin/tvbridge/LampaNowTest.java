package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

public class LampaNowTest {

    /** What the plugin reported for Hannibal on a real stick. */
    private static JSONObject hannibal() {
        return new JSONObject("{\"active\": true, \"playing\": true, \"title\": \"S1 / Серия 2\","
                + " \"display\": \"Ганнибал — S1 / Серия 2\", \"card\": {\"id\": 40008, \"title\": \"Ганнибал\","
                + " \"original_title\": \"Hannibal\", \"year\": 2013, \"type\": \"tv\"}, \"season\": 1, \"episode\": 2,"
                + " \"current\": 1996.524261, \"duration\": 2601.666667, \"episode_index\": 1, \"episodes\": 13}");
    }

    @Test
    public void episodeOfASeries() {
        LampaNow n = LampaNow.from(hannibal(), true);
        assertTrue(n.active);
        assertTrue(n.playing);
        assertFalse(n.loading);
        assertEquals("Ганнибал", n.title);
        assertEquals("Сезон 1 · Серия 2", n.subtitle);
        assertEquals("lampa:40008:s1:e2", n.mediaId);
        assertEquals(1_996_524, n.positionMs);
        assertEquals(2_601_667, n.durationMs);
        assertTrue(n.canNext);
        assertTrue(n.canPrev);
    }

    @Test
    public void filmWithoutEpisodes() {
        JSONObject s = new JSONObject("{\"active\": true, \"playing\": false, \"title\": \"Дюна\","
                + " \"card\": {\"id\": 438631, \"title\": \"Дюна\", \"type\": \"movie\"}, \"season\": null, \"episode\": null,"
                + " \"current\": 100, \"duration\": 9300, \"episode_index\": null, \"episodes\": 0}");
        LampaNow n = LampaNow.from(s, true);
        assertEquals("Дюна", n.title);
        assertNull(n.subtitle);
        assertEquals("lampa:438631", n.mediaId);
        assertFalse(n.playing);
        assertFalse(n.canNext);
        assertFalse(n.canPrev);
    }

    @Test
    public void edgesOfThePlaylist() {
        JSONObject first = hannibal().put("episode_index", 0);
        assertFalse(LampaNow.from(first, true).canPrev);
        assertTrue(LampaNow.from(first, true).canNext);
        JSONObject last = hannibal().put("episode_index", 12);
        assertTrue(LampaNow.from(last, true).canPrev);
        assertFalse(LampaNow.from(last, true).canNext);
        JSONObject unknown = hannibal().put("episode_index", JSONObject.NULL);
        assertTrue(LampaNow.from(unknown, true).canNext);
        assertTrue(LampaNow.from(unknown, true).canPrev);
    }

    @Test
    public void justStartedIsLoading() {
        JSONObject s = hannibal().put("playing", false).put("current", 0).put("duration", 0);
        assertTrue(LampaNow.from(s, true).loading);
    }

    @Test
    public void noCardFallsBackToPlayerTitle() {
        JSONObject s = new JSONObject("{\"active\": true, \"playing\": true, \"title\": \"Трейлер\", \"card\": null,"
                + " \"current\": 1, \"duration\": 90}");
        LampaNow n = LampaNow.from(s, true);
        assertEquals("Трейлер", n.title);
        assertNull(n.subtitle);
        assertNull(n.mediaId);
    }

    @Test
    public void closedOrDisconnectedIsNone() {
        assertSame(LampaNow.NONE, LampaNow.from(hannibal(), false));
        assertSame(LampaNow.NONE, LampaNow.from(hannibal().put("active", false), true));
        assertSame(LampaNow.NONE, LampaNow.from(null, true));
    }

    @Test
    public void positionRunsOnlyWhilePlayingAndStopsAtTheEnd() {
        LampaNow n = LampaNow.from(hannibal(), true);
        assertEquals(1_996_524 + 5_000, n.positionAt(10_000, 15_000));
        assertEquals(2_601_667, n.positionAt(0, 10_000_000));
        LampaNow paused = LampaNow.from(hannibal().put("playing", false), true);
        assertEquals(1_996_524, paused.positionAt(10_000, 15_000));
    }

    @Test
    public void playbackIsRepublishedOnlyWhenItMatters() {
        LampaNow published = LampaNow.from(hannibal(), true);
        // A second later the plugin reports a second further: the session's clock already has it.
        LampaNow later = LampaNow.from(hannibal().put("current", 1997.5), true);
        assertFalse(LampaNow.needsPlayback(published, 0, later, 1_000));
        // A seek.
        LampaNow seek = LampaNow.from(hannibal().put("current", 600), true);
        assertTrue(LampaNow.needsPlayback(published, 0, seek, 1_000));
        // Paused.
        assertTrue(LampaNow.needsPlayback(published, 0, LampaNow.from(hannibal().put("playing", false), true), 1_000));
        // The last episode: no next any more.
        assertTrue(LampaNow.needsPlayback(published, 0, LampaNow.from(hannibal().put("episode_index", 12), true), 0));
        assertTrue(LampaNow.needsPlayback(null, 0, later, 0));
        assertTrue(LampaNow.needsPlayback(LampaNow.NONE, 0, later, 0));
    }

    @Test
    public void metadataStaysWhileOnlyThePositionMoves() {
        LampaNow a = LampaNow.from(hannibal(), true);
        assertTrue(a.sameMetadata(LampaNow.from(hannibal().put("current", 5).put("playing", false), true)));
        assertFalse(a.sameMetadata(LampaNow.from(hannibal().put("episode", 3).put("title", "S1 / Серия 3"), true)));
    }
}
