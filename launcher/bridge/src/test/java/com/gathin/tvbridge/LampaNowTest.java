package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;

public class LampaNowTest {

    private static final String PKG = "top.rootu.lampa";

    private static JSONObject series() throws Exception {
        return new JSONObject("{\"active\":true,\"playing\":true,\"title\":\"S1 / Серия 2\","
                + "\"card\":{\"id\":1,\"title\":\"Ганнибал\",\"poster\":\"/p.jpg\"},"
                + "\"season\":1,\"episode\":2,\"current\":754.2,\"duration\":2600,\"episodes\":13}");
    }

    private static NowState from(JSONObject s, boolean connected) {
        return LampaNow.from(s, connected, PKG, "art1", 5000, 4000);
    }

    @Test
    public void seriesWithCard() throws Exception {
        NowState n = from(series(), true);
        assertEquals("playing", n.state);
        assertEquals(PKG, n.app);
        assertEquals("Lampa", n.label);
        assertEquals("Ганнибал", n.title);
        assertEquals("S1 / Серия 2", n.subtitle);
        assertEquals(754200, n.posMs);
        assertEquals(2600000, n.durMs);
        assertEquals(1f, n.speed, 0f);
        assertEquals(5000, n.posUpdatedAt);
        assertEquals("art1", n.art);
        assertEquals(4000, n.stateChangedAt);
        assertEquals(Arrays.asList("pause", "seek", "skip", "next", "prev"), n.can);
        assertFalse(n.keys);
    }

    @Test
    public void movieWithoutPlaylistHasNoNextPrev() throws Exception {
        JSONObject s = series();
        s.put("episodes", 1);
        assertEquals(Arrays.asList("pause", "seek", "skip"), from(s, true).can);
        s.remove("episodes");
        assertEquals(Arrays.asList("pause", "seek", "skip"), from(s, true).can);
    }

    @Test
    public void withoutCardTheTitleIsThePlayerTitle() throws Exception {
        JSONObject s = series();
        s.put("card", JSONObject.NULL);
        NowState n = from(s, true);
        assertEquals("S1 / Серия 2", n.title);
        assertNull(n.subtitle);
    }

    @Test
    public void sameTitleGivesNoSubtitle() throws Exception {
        JSONObject s = series();
        s.put("title", "Ганнибал");
        assertNull(from(s, true).subtitle);
        s.put("title", "");
        assertNull(from(s, true).subtitle);
    }

    @Test
    public void inactiveOrOfflineIsNull() throws Exception {
        JSONObject s = series();
        assertNull(from(s, false));
        s.put("active", false);
        assertNull(from(s, true));
        assertNull(from(null, true));
    }

    @Test
    public void pausedStopsTheClock() throws Exception {
        JSONObject s = series();
        s.put("playing", false);
        NowState n = from(s, true);
        assertEquals("paused", n.state);
        assertEquals(0f, n.speed, 0f);
    }

    @Test
    public void commands() {
        for (String a : new String[]{"play", "pause", "next", "prev", "close"}) {
            assertEquals(a, LampaNow.command(a, 0).optString("cmd"));
        }
        assertEquals("playpause", LampaNow.command("toggle", 0).optString("cmd"));
        JSONObject seek = LampaNow.command("seek", 90500);
        assertEquals("seek", seek.optString("cmd"));
        assertEquals(90.5, seek.optDouble("value"), 0.0001);
        JSONObject skip = LampaNow.command("skip", -10000);
        assertEquals("rewind", skip.optString("cmd"));
        assertEquals(-10.0, skip.optDouble("value"), 0.0001);
        assertFalse(LampaNow.command("seek", 1).has("id"));
        assertNull(LampaNow.command("jump", 0));
    }
}
