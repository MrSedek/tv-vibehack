package com.gathin.tvbridge;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Map;

/**
 * A tvbridge:// link a phone opened through the TV's Remote service:
 * <pre>
 *   tvbridge://pair?n=&lt;nonce&gt;      confirms a phone's pairing
 *   tvbridge://open?k=&lt;shelf key&gt;  reopens a shelf item
 *   tvbridge://open?app=&lt;package&gt;  launches an app
 * </pre>
 * Plain Java (java.net.URI) so it can be unit tested.
 */
final class TrampolineLink {

    enum Kind { PAIR, OPEN_KEY, OPEN_APP }

    private static final int MAX_KEY = 512;

    final Kind kind;
    final String value;

    private TrampolineLink(Kind kind, String value) {
        this.kind = kind;
        this.value = value;
    }

    /** The link, or null for anything that isn't one of ours, whole and well formed. */
    static TrampolineLink parse(String uri) {
        if (uri == null) return null;
        URI u;
        try {
            u = new URI(uri);
        } catch (URISyntaxException e) {
            return null;
        }
        if (!"tvbridge".equals(u.getScheme()) || (u.getRawPath() != null && !u.getRawPath().isEmpty())) return null;
        Map<String, String> q = query(u.getRawQuery());
        if (q == null || q.size() != 1) return null;
        if ("pair".equals(u.getHost())) {
            String n = q.get("n");
            return n != null && n.matches("[0-9a-f]{32}") ? new TrampolineLink(Kind.PAIR, n) : null;
        }
        if ("open".equals(u.getHost())) {
            String k = q.get("k"), app = q.get("app");
            if (k != null && !k.isEmpty() && k.length() <= MAX_KEY) return new TrampolineLink(Kind.OPEN_KEY, k);
            if (app != null && app.matches("[A-Za-z0-9_.]{1,255}")) return new TrampolineLink(Kind.OPEN_APP, app);
        }
        return null;
    }

    /** Decoded parameters, or null when a parameter is malformed or repeated. */
    private static Map<String, String> query(String raw) {
        if (raw == null) return null;
        Map<String, String> out = new HashMap<>();
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) return null;
            try {
                String key = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                if (out.put(key, URLDecoder.decode(pair.substring(eq + 1), "UTF-8")) != null) return null;
            } catch (UnsupportedEncodingException | IllegalArgumentException e) {
                return null;
            }
        }
        return out;
    }
}
