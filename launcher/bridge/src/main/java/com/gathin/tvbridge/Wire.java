package com.gathin.tvbridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The companion protocol on the wire: one JSON object per line, UTF-8, its type in "t".
 * See docs/superpowers/specs/2026-10-19-phone-companion-design.md for the message tables.
 */
final class Wire {

    static final int VERSION = 1;
    /** Longest line a phone may send, in bytes; anything longer closes the connection. */
    static final int MAX_LINE = 8192;

    private static final Set<String> ACTIONS = new HashSet<>(Arrays.asList(
            "play", "pause", "toggle", "seek", "skip", "next", "prev", "close"));
    private static final Set<String> WHATS = new HashSet<>(Arrays.asList("apps", "shelf", "art"));

    private static final Set<String> LAMPA_OPS = new HashSet<>(Arrays.asList(
            "search", "open_card", "nav", "select", "screen", "find", "watch", "open"));
    private static final Set<String> SECTIONS = new HashSet<>(Arrays.asList(
            "history", "bookmarks", "likes", "later", "main", "movies", "series"));
    private static final Set<String> CARD_TYPES = new HashSet<>(Arrays.asList("movie", "tv"));
    private static final Set<String> NAV_DIRS = new HashSet<>(Arrays.asList(
            "up", "down", "left", "right", "enter", "back"));
    private static final int MAX_TEXT = 200;
    private static final long MAX_CARD_ID = 1_000_000_000L;
    private static final int MAX_INDEX = 499;

    private Wire() {
    }

    /** A message from a phone; only the fields of its type are set. */
    static final class Incoming {
        String type, id, name, token, action, what, artId;
        String op, query, dir, text, cardType, section;
        int version;
        /** Of a "select" by position; -1 when the message has none. */
        int index = -1;
        long ms, cardId;
        boolean on;
    }

    static final class BadRequest extends Exception {
        BadRequest(String why) {
            super(why);
        }
    }

    static final class LineTooLong extends IOException {
        LineTooLong() {
            super("line longer than " + MAX_LINE + " bytes");
        }
    }

    static final class ShelfItem {
        String key, app, title, subtitle, art;
        long pos, dur;
    }

    static final class AppItem {
        String pkg, label, art;
    }

    // ---- phone to TV -----------------------------------------------------------------------------

    static Incoming parse(String line) throws BadRequest {
        JSONObject o;
        try {
            o = new JSONObject(line);
        } catch (JSONException e) {
            throw new BadRequest("not a JSON object");
        }
        Incoming m = new Incoming();
        m.type = o.optString("t");
        switch (m.type) {
            case "hello":
                m.version = o.optInt("v", -1);
                if (m.version != VERSION) throw new BadRequest("unsupported version");
                m.id = o.optString("id");
                if (!m.id.matches("[A-Za-z0-9-]{1,64}")) throw new BadRequest("bad id");
                m.name = o.optString("name");
                if (m.name.isEmpty()) throw new BadRequest("no name");
                if (m.name.codePointCount(0, m.name.length()) > 64) {
                    m.name = m.name.substring(0, m.name.offsetByCodePoints(0, 64));
                }
                // isNull covers a missing token and an explicit "token": null alike.
                m.token = o.isNull("token") ? null : o.optString("token");
                break;
            case "ctl":
                m.action = o.optString("a");
                if (!ACTIONS.contains(m.action)) throw new BadRequest("unknown action");
                if ("seek".equals(m.action) || "skip".equals(m.action)) {
                    if (!(o.opt("ms") instanceof Number)) throw new BadRequest("no ms");
                    m.ms = ((Number) o.opt("ms")).longValue();
                    if ("seek".equals(m.action) && m.ms < 0) throw new BadRequest("negative seek");
                }
                break;
            case "get":
                m.what = o.optString("what");
                if (!WHATS.contains(m.what)) throw new BadRequest("unknown what");
                if ("art".equals(m.what)) {
                    m.artId = o.optString("id");
                    if (!m.artId.matches("[0-9a-f]{16}")) throw new BadRequest("bad art id");
                }
                break;
            case "tv":
                if (!(o.opt("on") instanceof Boolean)) throw new BadRequest("no on");
                m.on = (Boolean) o.opt("on");
                break;
            case "lampa":
                parseLampa(o, m);
                break;
            case "ping":
                break;
            default:
                throw new BadRequest("unknown type");
        }
        return m;
    }

    /** The checks of lampa-remote/server.py's parse_ui_command. */
    private static void parseLampa(JSONObject o, Incoming m) throws BadRequest {
        m.op = o.optString("op");
        if (!LAMPA_OPS.contains(m.op)) throw new BadRequest("unknown op");
        switch (m.op) {
            case "search":
            case "find":
                m.query = text(o, "query");
                break;
            case "open":
                m.section = o.optString("section");
                if (!(o.opt("section") instanceof String) || !SECTIONS.contains(m.section)) {
                    throw new BadRequest("bad section");
                }
                break;
            case "open_card":
            case "watch":
                m.cardId = integer(o, "id", 1, MAX_CARD_ID);
                m.cardType = o.optString("type");
                if (!CARD_TYPES.contains(m.cardType)) throw new BadRequest("bad type");
                break;
            case "nav":
                m.dir = o.optString("dir");
                if (!NAV_DIRS.contains(m.dir)) throw new BadRequest("bad dir");
                break;
            case "select":
                if (o.has("text") == o.has("index")) throw new BadRequest("select needs text or index");
                if (o.has("text")) m.text = text(o, "text");
                else m.index = (int) integer(o, "index", 0, MAX_INDEX);
                break;
            default:
                break;
        }
    }

    /** A string field trimmed at both ends, 1 to 200 characters. */
    private static String text(JSONObject o, String field) throws BadRequest {
        Object v = o.opt(field);
        if (!(v instanceof String)) throw new BadRequest("bad " + field);
        String s = ((String) v).trim();
        if (s.isEmpty() || s.codePointCount(0, s.length()) > MAX_TEXT) throw new BadRequest("bad " + field);
        return s;
    }

    /** A whole JSON number (not a string, boolean or fraction) in low..high. */
    private static long integer(JSONObject o, String field, long low, long high) throws BadRequest {
        Object v = o.opt(field);
        if (!(v instanceof Integer || v instanceof Long)) throw new BadRequest("bad " + field);
        long n = ((Number) v).longValue();
        if (n < low || n > high) throw new BadRequest("bad " + field);
        return n;
    }

    /**
     * The command for the Lampa plugin, as lampa-remote/server.py builds it. The plugin's own "id"
     * is the answer id LampaHub stamps, so a card's TMDB id travels as "card".
     */
    static JSONObject lampaCommand(Incoming m) {
        JSONObject c = put(new JSONObject(), "cmd", m.op);
        switch (m.op) {
            case "search":
            case "find":
                put(c, "query", m.query);
                break;
            case "open":
                put(c, "section", m.section);
                break;
            case "open_card":
            case "watch":
                put(c, "card", m.cardId);
                put(c, "type", m.cardType);
                break;
            case "nav":
                put(c, "dir", m.dir);
                break;
            case "select":
                if (m.text != null) put(c, "text", m.text);
                else put(c, "index", m.index);
                break;
            default:
                break;
        }
        return c;
    }

    /** One line without its newline, or null at the end of the stream. */
    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        for (int b; (b = in.read()) != -1; ) {
            if (b == '\n') return decode(buf);
            buf.write(b);
            if (buf.size() > MAX_LINE) throw new LineTooLong();
        }
        return buf.size() == 0 ? null : decode(buf);
    }

    private static String decode(ByteArrayOutputStream buf) {
        String s = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }

    // ---- TV to phone -----------------------------------------------------------------------------

    static String welcome() {
        return message("welcome").toString();
    }

    static String pair(String nonce) {
        return put(message("pair"), "nonce", nonce).toString();
    }

    static String paired(String token) {
        return put(message("paired"), "token", token).toString();
    }

    static String pong() {
        return message("pong").toString();
    }

    static String err(String code) {
        return put(message("err"), "code", code).toString();
    }

    static String now(NowState s, long nowElapsed) {
        JSONObject o = put(message("now"), "state", s.state);
        if (s.isIdle()) return o.toString();
        put(o, "app", s.app);
        put(o, "label", s.label);
        put(o, "title", s.title);
        put(o, "subtitle", s.subtitle);
        put(o, "pos", s.positionAt(nowElapsed));
        put(o, "dur", s.durMs);
        put(o, "speed", Float.isFinite(s.speed) ? (double) s.speed : 0d);
        put(o, "art", s.art);
        put(o, "can", new JSONArray(s.can));
        if (s.keys) put(o, "keys", true);
        return o.toString();
    }

    /** Whether the TV is on, as far as the bridge knows; see {@link TvHost#tvOn()}. */
    static String tv(boolean on) {
        return put(message("tv"), "on", on).toString();
    }

    /** The plugin's answer to a "lampa" command: {@code ok}, and {@code error} or {@code screen} if it sent them. */
    static String lampa(JSONObject result) {
        JSONObject o = message("lampa");
        put(o, "ok", result.optBoolean("ok"));
        put(o, "error", result.opt("error"));
        put(o, "screen", result.opt("screen"));
        put(o, "data", result.opt("data"));
        return o.toString();
    }

    /** Whether the Lampa plugin is polling and whether its settings are open. */
    static String lampaState(boolean connected, boolean settings) {
        return put(put(message("lampa_state"), "connected", connected), "settings", settings).toString();
    }

    static String art(String id, byte[] jpeg) {
        JSONObject o = put(message("art"), "id", id);
        return put(o, "data", Base64.getEncoder().encodeToString(jpeg)).toString();
    }

    static String shelf(List<ShelfItem> items) {
        JSONArray arr = new JSONArray();
        for (ShelfItem i : items) {
            JSONObject o = new JSONObject();
            put(o, "key", i.key);
            put(o, "app", i.app);
            put(o, "title", i.title);
            put(o, "subtitle", i.subtitle);
            put(o, "pos", i.pos);
            put(o, "dur", i.dur);
            put(o, "art", i.art);
            arr.put(o);
        }
        return put(message("shelf"), "items", arr).toString();
    }

    static String apps(List<AppItem> items) {
        JSONArray arr = new JSONArray();
        for (AppItem i : items) {
            JSONObject o = new JSONObject();
            put(o, "pkg", i.pkg);
            put(o, "label", i.label);
            put(o, "art", i.art);
            arr.put(o);
        }
        return put(message("apps"), "items", arr).toString();
    }

    private static JSONObject message(String type) {
        return put(new JSONObject(), "t", type);
    }

    /** Sets a field, leaving it out when the value is null. Keys and values here are always valid JSON. */
    private static JSONObject put(JSONObject o, String key, Object value) {
        try {
            return o.putOpt(key, value);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
