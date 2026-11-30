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
 *   tvbridge://open?app=&lt;package&gt;&amp;url=&lt;http(s) link&gt;  opens the link in that app
 *   tvbridge://open?app=&lt;package&gt;&amp;search=&lt;query&gt;  runs a search in that app
 * </pre>
 * Plain Java (java.net.URI) so it can be unit tested.
 */
final class TrampolineLink {

    enum Kind { PAIR, OPEN_KEY, OPEN_APP, OPEN_APP_URL, OPEN_APP_SEARCH }

    private static final int MAX_KEY = 512;
    private static final int MAX_SEARCH = 200;
    private static final int MAX_URL = 2048;

    final Kind kind;
    final String value;
    /** The link or the search query of OPEN_APP_URL / OPEN_APP_SEARCH, where {@code value} is the package; else null. */
    final String extra;

    private TrampolineLink(Kind kind, String value) {
        this(kind, value, null);
    }

    private TrampolineLink(Kind kind, String value, String extra) {
        this.kind = kind;
        this.value = value;
        this.extra = extra;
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
        if (q == null || q.isEmpty() || q.size() > 2) return null;
        if (q.size() == 2) return "open".equals(u.getHost()) ? appWithExtra(q) : null;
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

    /** app plus exactly one of url (http/https only) or search (1 to 200 characters), else null. */
    private static TrampolineLink appWithExtra(Map<String, String> q) {
        String app = q.get("app"), url = q.get("url"), search = q.get("search");
        if (app == null || !app.matches("[A-Za-z0-9_.]{1,255}")) return null;
        if (url != null && url.length() <= MAX_URL && url.matches("(?i)https?://[^\\s]+")) {
            return new TrampolineLink(Kind.OPEN_APP_URL, app, url);
        }
        if (search != null) {
            String s = search.trim();
            if (!s.isEmpty() && s.codePointCount(0, s.length()) <= MAX_SEARCH) {
                return new TrampolineLink(Kind.OPEN_APP_SEARCH, app, s);
            }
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
