package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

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
}
