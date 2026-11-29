package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class WireTest {

    private static NowState playing(String title, long dur) {
        return new NowState("playing", "com.vk.tv", "VK Видео", title, null, 10_000, dur, 1f, 1_000, null,
                Arrays.asList("pause"), 0);
    }

    @Test
    public void parsesHelloWithToken() throws Exception {
        Wire.Incoming m = Wire.parse("{\"t\":\"hello\",\"v\":1,\"id\":\"p-1\",\"name\":\"Galaxy\",\"token\":\"ab\"}");
        assertEquals("hello", m.type);
        assertEquals("p-1", m.id);
        assertEquals("Galaxy", m.name);
        assertEquals("ab", m.token);
    }

    @Test(expected = Wire.BadRequest.class)
    public void helloNeedsVersionOne() throws Exception {
        Wire.parse("{\"t\":\"hello\",\"v\":2,\"id\":\"p1\",\"name\":\"G\"}");
    }

    @Test(expected = Wire.BadRequest.class)
    public void rejectsBadPhoneId() throws Exception {
        Wire.parse("{\"t\":\"hello\",\"v\":1,\"id\":\"../x\",\"name\":\"G\"}");
    }

    @Test(expected = Wire.BadRequest.class)
    public void rejectsUnknownType() throws Exception {
        Wire.parse("{\"t\":\"nope\"}");
    }

    @Test(expected = Wire.BadRequest.class)
    public void rejectsBrokenJson() throws Exception {
        Wire.parse("{\"t\":");
    }

    @Test(expected = Wire.BadRequest.class)
    public void seekNeedsMs() throws Exception {
        Wire.parse("{\"t\":\"ctl\",\"a\":\"seek\"}");
    }

    @Test
    public void skipKeepsTheSign() throws Exception {
        assertEquals(-10_000, Wire.parse("{\"t\":\"ctl\",\"a\":\"skip\",\"ms\":-10000}").ms);
    }

    @Test(expected = Wire.BadRequest.class)
    public void artNeedsAnId() throws Exception {
        Wire.parse("{\"t\":\"get\",\"what\":\"art\"}");
    }

    @Test
    public void keyPlayersSayTheyTakeKeys() throws Exception {
        NowState s = new NowState("paused", "ru.astroapps.hdrezka", "HDrezka", null, null, 0, 0, 0f, 0, null,
                java.util.Arrays.asList("pause", "skip"), 0, true);
        JSONObject o = new JSONObject(Wire.now(s, 0));
        assertTrue(o.getBoolean("keys"));
        assertEquals("skip", o.getJSONArray("can").getString(1));
        assertFalse(new JSONObject(Wire.now(playing("Клип", 600_000), 0)).has("keys"));
    }

    @Test
    public void parsesTvOn() throws Exception {
        Wire.Incoming m = Wire.parse("{\"t\":\"tv\",\"on\":true}");
        assertEquals("tv", m.type);
        assertTrue(m.on);
    }

    @Test(expected = Wire.BadRequest.class)
    public void tvNeedsABoolean() throws Exception {
        Wire.parse("{\"t\":\"tv\",\"on\":\"yes\"}");
    }

    @Test
    public void tvSaysWhetherTheTvIsOn() throws Exception {
        JSONObject o = new JSONObject(Wire.tv(false));
        assertEquals("tv", o.getString("t"));
        assertFalse(o.getBoolean("on"));
    }

    @Test
    public void idleNowIsJustTheState() throws Exception {
        JSONObject o = new JSONObject(Wire.now(NowState.IDLE, 0));
        assertEquals("now", o.getString("t"));
        assertEquals("idle", o.getString("state"));
        assertEquals(2, o.length());
    }

    @Test
    public void nowCarriesTheExtrapolatedPosition() throws Exception {
        JSONObject o = new JSONObject(Wire.now(playing("Клип", 600_000), 4_000));
        assertEquals(13_000, o.getLong("pos"));
        assertEquals("VK Видео", o.getString("label"));
        assertEquals("pause", o.getJSONArray("can").getString(0));
    }

    @Test
    public void nowWithoutTitleOrDuration() throws Exception {
        JSONObject o = new JSONObject(Wire.now(playing(null, 0), 1_000));
        assertFalse(o.has("title"));
        assertFalse(o.has("art"));
        assertEquals(0, o.getLong("dur"));
    }

    @Test
    public void encodedLinesStaySingleLine() throws Exception {
        String title = "Строка\nдва \"кавычки\" 🎬";
        String line = Wire.now(playing(title, 600_000), 1_000);
        assertFalse(line.contains("\n"));
        assertEquals(title, new JSONObject(line).getString("title"));
    }

    @Test
    public void artIsBase64() throws Exception {
        JSONObject o = new JSONObject(Wire.art("0123456789abcdef", new byte[]{1, 2, 3}));
        assertEquals("AQID", o.getString("data"));
    }

    @Test
    public void readLineSplitsOnNewlineAndDecodesUtf8() throws Exception {
        InputStream in = new ByteArrayInputStream("привет\n{}\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("привет", Wire.readLine(in));
        assertEquals("{}", Wire.readLine(in));
        assertNull(Wire.readLine(in));
    }

    @Test(expected = Wire.LineTooLong.class)
    public void readLineRefusesHugeLines() throws Exception {
        byte[] big = new byte[Wire.MAX_LINE + 1];
        Arrays.fill(big, (byte) 'a');
        Wire.readLine(new ByteArrayInputStream(big));
    }

    @Test
    public void nullTokenMeansNoToken() throws Exception {
        assertNull(Wire.parse("{\"t\":\"hello\",\"v\":1,\"id\":\"p1\",\"name\":\"G\",\"token\":null}").token);
    }

    // ---- lampa ----------------------------------------------------------------------------------

    @Test
    public void parsesLampaOps() throws Exception {
        Wire.Incoming m = Wire.parse("{\"t\":\"lampa\",\"op\":\"search\",\"query\":\" Dune \"}");
        assertEquals("lampa", m.type);
        assertEquals("search", m.op);
        assertEquals("Dune", m.query);
        assertEquals("Dune", Wire.lampaCommand(m).getString("query"));
        assertEquals("search", Wire.lampaCommand(m).getString("cmd"));

        m = Wire.parse("{\"t\":\"lampa\",\"op\":\"open_card\",\"id\":603,\"type\":\"movie\"}");
        assertEquals(603L, m.cardId);
        assertEquals("movie", m.cardType);
        JSONObject c = Wire.lampaCommand(m);
        assertEquals("open_card", c.getString("cmd"));
        assertEquals(603, c.getLong("card"));
        assertEquals("movie", c.getString("type"));
        assertFalse(c.has("id"));

        m = Wire.parse("{\"t\":\"lampa\",\"op\":\"nav\",\"dir\":\"enter\"}");
        assertEquals("enter", m.dir);
        assertEquals("enter", Wire.lampaCommand(m).getString("dir"));

        m = Wire.parse("{\"t\":\"lampa\",\"op\":\"select\",\"text\":\" Season 2\"}");
        assertEquals("Season 2", Wire.lampaCommand(m).getString("text"));
        assertFalse(Wire.lampaCommand(m).has("index"));
        m = Wire.parse("{\"t\":\"lampa\",\"op\":\"select\",\"index\":0}");
        assertEquals(0, Wire.lampaCommand(m).getInt("index"));
        assertFalse(Wire.lampaCommand(m).has("text"));
        assertEquals(0, m.index);

        m = Wire.parse("{\"t\":\"lampa\",\"op\":\"screen\"}");
        assertEquals(-1, m.index);
        assertEquals("screen", Wire.lampaCommand(m).getString("cmd"));
        assertEquals(1, Wire.lampaCommand(m).length());
    }

    @Test
    public void rejectsBadLampa() {
        String[] bad = {
                "{\"t\":\"lampa\"}",
                "{\"t\":\"lampa\",\"op\":\"dance\"}",
                "{\"t\":\"lampa\",\"op\":\"search\"}",
                "{\"t\":\"lampa\",\"op\":\"search\",\"query\":\"   \"}",
                "{\"t\":\"lampa\",\"op\":\"search\",\"query\":5}",
                "{\"t\":\"lampa\",\"op\":\"search\",\"query\":\"" + "x".repeat(201) + "\"}",
                "{\"t\":\"lampa\",\"op\":\"open_card\",\"id\":0,\"type\":\"movie\"}",
                "{\"t\":\"lampa\",\"op\":\"open_card\",\"id\":1000000001,\"type\":\"movie\"}",
                "{\"t\":\"lampa\",\"op\":\"open_card\",\"id\":1.5,\"type\":\"movie\"}",
                "{\"t\":\"lampa\",\"op\":\"open_card\",\"id\":\"5\",\"type\":\"movie\"}",
                "{\"t\":\"lampa\",\"op\":\"open_card\",\"id\":true,\"type\":\"movie\"}",
                "{\"t\":\"lampa\",\"op\":\"open_card\",\"id\":5,\"type\":\"person\"}",
                "{\"t\":\"lampa\",\"op\":\"open_card\",\"id\":5}",
                "{\"t\":\"lampa\",\"op\":\"nav\",\"dir\":\"home\"}",
                "{\"t\":\"lampa\",\"op\":\"nav\"}",
                "{\"t\":\"lampa\",\"op\":\"select\"}",
                "{\"t\":\"lampa\",\"op\":\"select\",\"text\":\"a\",\"index\":1}",
                "{\"t\":\"lampa\",\"op\":\"select\",\"index\":-1}",
                "{\"t\":\"lampa\",\"op\":\"select\",\"index\":500}",
                "{\"t\":\"lampa\",\"op\":\"select\",\"index\":2.5}",
                "{\"t\":\"lampa\",\"op\":\"select\",\"text\":\"\"}",
        };
        for (String line : bad) {
            try {
                Wire.parse(line);
                fail("accepted " + line);
            } catch (Wire.BadRequest expected) {
                // fine
            }
        }
    }

    @Test
    public void lampaBoundariesAreAccepted() throws Exception {
        Wire.parse("{\"t\":\"lampa\",\"op\":\"search\",\"query\":\"" + "x".repeat(200) + "\"}");
        Wire.parse("{\"t\":\"lampa\",\"op\":\"open_card\",\"id\":1000000000,\"type\":\"tv\"}");
        Wire.parse("{\"t\":\"lampa\",\"op\":\"select\",\"index\":499}");
    }

    @Test
    public void lampaSearchKeepsText() throws Exception {
        String raw = "  Ганнибал «S1» & #2 + \uD83D\uDE00\nконец  ";
        String want = "Ганнибал «S1» & #2 + \uD83D\uDE00\nконец";
        String line = new JSONObject().put("t", "lampa").put("op", "search").put("query", raw).toString();
        Wire.Incoming m = Wire.parse(line);
        assertEquals(want, Wire.lampaCommand(m).getString("query"));
        String out = Wire.lampa(new JSONObject().put("ok", true).put("screen", new JSONObject().put("title", want)));
        assertFalse(out.contains("\n"));
        assertEquals(want, new JSONObject(out).getJSONObject("screen").getString("title"));
    }

    @Test
    public void buildsLampaMessages() throws Exception {
        JSONObject o = new JSONObject(Wire.lampa(new JSONObject().put("ok", false).put("error", "no card")));
        assertEquals("lampa", o.getString("t"));
        assertFalse(o.getBoolean("ok"));
        assertEquals("no card", o.getString("error"));
        assertFalse(o.has("screen"));
        JSONObject s = new JSONObject(Wire.lampaState(true, false));
        assertEquals("lampa_state", s.getString("t"));
        assertTrue(s.getBoolean("connected"));
        assertFalse(s.getBoolean("settings"));
    }

    @Test
    public void closeIsAnAction() throws Exception {
        assertEquals("close", Wire.parse("{\"t\":\"ctl\",\"a\":\"close\"}").action);
    }

    @Test
    public void lampaFindWatchOpenParse() throws Exception {
        Wire.Incoming m = Wire.parse("{\"t\":\"lampa\",\"op\":\"find\",\"query\":\"  Dune \"}");
        JSONObject c = Wire.lampaCommand(m);
        assertEquals("find", c.getString("cmd"));
        assertEquals("Dune", c.getString("query"));

        m = Wire.parse("{\"t\":\"lampa\",\"op\":\"watch\",\"id\":1399,\"type\":\"tv\"}");
        assertEquals(1399L, m.cardId);
        c = Wire.lampaCommand(m);
        assertEquals("watch", c.getString("cmd"));
        assertEquals(1399, c.getLong("card"));
        assertEquals("tv", c.getString("type"));
        assertFalse(c.has("id"));

        for (String section : new String[]{"history", "bookmarks", "likes", "later", "main", "movies", "series"}) {
            m = Wire.parse("{\"t\":\"lampa\",\"op\":\"open\",\"section\":\"" + section + "\"}");
            c = Wire.lampaCommand(m);
            assertEquals("open", c.getString("cmd"));
            assertEquals(section, c.getString("section"));
        }
    }

    @Test
    public void lampaNewOpsRejectBad() throws Exception {
        String[] bad = {
                "{\"t\":\"lampa\",\"op\":\"find\",\"query\":\"  \"}",
                "{\"t\":\"lampa\",\"op\":\"find\"}",
                "{\"t\":\"lampa\",\"op\":\"watch\",\"id\":0,\"type\":\"movie\"}",
                "{\"t\":\"lampa\",\"op\":\"watch\",\"id\":5,\"type\":\"show\"}",
                "{\"t\":\"lampa\",\"op\":\"watch\",\"id\":1.5,\"type\":\"movie\"}",
                "{\"t\":\"lampa\",\"op\":\"watch\",\"type\":\"movie\"}",
                "{\"t\":\"lampa\",\"op\":\"open\",\"section\":\"settings\"}",
                "{\"t\":\"lampa\",\"op\":\"open\",\"section\":5}",
                "{\"t\":\"lampa\",\"op\":\"open\"}",
        };
        for (String line : bad) {
            try {
                Wire.parse(line);
                org.junit.Assert.fail("accepted " + line);
            } catch (Wire.BadRequest expected) {
                // rejected as it should be
            }
        }
    }

    @Test
    public void lampaAnswerPassesData() throws Exception {
        JSONObject data = new JSONObject().put("results", new org.json.JSONArray().put(
                new JSONObject().put("id", 1399).put("title", "GoT")));
        JSONObject o = new JSONObject(Wire.lampa(new JSONObject().put("ok", true).put("data", data)));
        assertEquals(data.toString(), o.getJSONObject("data").toString());
        assertFalse(new JSONObject(Wire.lampa(new JSONObject().put("ok", true))).has("data"));
    }
}
