package com.gathin.tvbridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * The lampa-remote HTTP protocol (lampa-remote/README.md), the same routes as lampa-remote/server.py,
 * on a plain socket: the Lampa plugin on this stick loads /plugin.js from here, posts /state and
 * long-polls /poll. One request per connection; bodies need Content-Length. Plain Java so it can be
 * unit tested and run off the TV.
 */
final class LampaHttpServer {

    interface Assets {
        /** A file from lampa-remote/web (plugin.js, index.html). */
        byte[] read(String name) throws IOException;
    }

    interface Log {
        void info(String message);
    }

    private static final int MAX_HEAD = 16 * 1024;
    private static final int MAX_BODY = 64 * 1024;
    private static final int MAX_THREADS = 8;
    private static final long DEFAULT_POLL_MS = 25_000;
    /** Only a plain host[:port] from the Host header goes into the plugin's JS string. */
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9.\\-]+(:\\d{1,5})?|\\[[0-9A-Fa-f:.]+\\](:\\d{1,5})?");

    private final LampaHub hub;
    private final Assets assets;
    private final Log log;
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(0, MAX_THREADS, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> {
                Thread t = new Thread(r, "lampa-http");
                t.setDaemon(true);
                return t;
            });
    private volatile ServerSocket socket;
    private volatile boolean stopped;
    private volatile String lastLabel = "";

    LampaHttpServer(LampaHub hub, Assets assets, Log log) {
        this.hub = hub;
        this.assets = assets;
        this.log = log;
    }

    /** Binds now (port 0 picks one) and accepts on a thread of its own. */
    void start(InetAddress bind, int port) throws IOException {
        if (stopped) return;   // stopped before it got going
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(bind, port), 16);
        socket = s;
        if (stopped) {
            stop();
            return;
        }
        Thread accept = new Thread(this::acceptLoop, "lampa-accept");
        accept.setDaemon(true);
        accept.start();
        log.info("lampa-remote: listening on " + s.getLocalSocketAddress());
    }

    int port() {
        ServerSocket s = socket;
        return s != null ? s.getLocalPort() : -1;
    }

    void stop() {
        stopped = true;
        ServerSocket s = socket;
        socket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        pool.shutdownNow();
    }

    private void acceptLoop() {
        ServerSocket s;
        while ((s = socket) != null) {
            Socket c;
            try {
                c = s.accept();
            } catch (IOException e) {
                if (socket != null) log.info("lampa-remote: accept failed: " + e);
                continue;
            }
            try {
                pool.execute(() -> serve(c));
            } catch (RuntimeException busy) {   // all threads waiting in long polls
                closeQuietly(c);
            }
        }
    }

    // ---- one request -----------------------------------------------------------------------------

    private static final class Request {
        String method;
        String path;
        Map<String, String> query = new HashMap<>();
        Map<String, String> headers = new HashMap<>();
        byte[] body = new byte[0];
    }

    private static final class BadRequest extends Exception {
        private static final long serialVersionUID = 1L;

        BadRequest(String message) {
            super(message);
        }
    }

    private void serve(Socket c) {
        try (Socket conn = c) {
            conn.setSoTimeout(15_000);
            InputStream in = conn.getInputStream();
            OutputStream out = conn.getOutputStream();
            Request r;
            try {
                r = read(in);
            } catch (BadRequest e) {
                send(out, 400, json("ok", false, "error", "bad request: " + e.getMessage()));
                return;
            }
            if (r == null) return;
            route(r, out);
        } catch (SocketException ignored) {
            // the client went away (Lampa closed mid-poll)
        } catch (IOException | InterruptedException e) {
            log.info("lampa-remote: " + e);
        }
    }

    private static Request read(InputStream in) throws IOException, BadRequest {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int b = in.read();
            if (b < 0) {
                if (head.size() == 0) return null;
                throw new BadRequest("incomplete request");
            }
            head.write(b);
            if (head.size() > MAX_HEAD) throw new BadRequest("headers too large");
            matched = (b == (matched % 2 == 0 ? '\r' : '\n')) ? matched + 1 : (b == '\r' ? 1 : 0);
        }
        String[] lines = head.toString("ISO-8859-1").split("\r\n");
        String[] first = lines[0].split(" ");
        if (first.length != 3 || !first[2].startsWith("HTTP/")) throw new BadRequest("bad request line");
        Request r = new Request();
        r.method = first[0];
        String target = first[1];
        int q = target.indexOf('?');
        r.path = q >= 0 ? target.substring(0, q) : target;
        if (q >= 0) parseQuery(target.substring(q + 1), r.query);
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) r.headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT), lines[i].substring(colon + 1).trim());
        }
        if (r.headers.getOrDefault("transfer-encoding", "").toLowerCase(Locale.ROOT).contains("chunked")) {
            throw new BadRequest("chunked bodies are not supported, send Content-Length");
        }
        int length;
        try {
            length = Integer.parseInt(r.headers.getOrDefault("content-length", "0"));
        } catch (NumberFormatException e) {
            throw new BadRequest("bad Content-Length");
        }
        if (length < 0 || length > MAX_BODY) throw new BadRequest("body too large");
        r.body = new byte[length];
        int got = 0;
        while (got < length) {
            int n = in.read(r.body, got, length - got);
            if (n < 0) throw new BadRequest("body shorter than Content-Length");
            got += n;
        }
        return r;
    }

    private static void parseQuery(String query, Map<String, String> out) {
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair, v = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                k = URLDecoder.decode(k, "UTF-8");
                v = URLDecoder.decode(v, "UTF-8");
            } catch (IllegalArgumentException | java.io.UnsupportedEncodingException e) {
                continue;
            }
            if (!out.containsKey(k)) out.put(k, v);
        }
    }

    private void route(Request r, OutputStream out) throws IOException, InterruptedException {
        switch (r.method) {
            case "OPTIONS":
                String head = "HTTP/1.1 204 No Content\r\n"
                        + "Access-Control-Allow-Origin: *\r\n"
                        + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                        + "Access-Control-Allow-Headers: Content-Type\r\n"
                        // Lampa's page comes from the internet and calls this stick.
                        + "Access-Control-Allow-Private-Network: true\r\n"
                        + "Access-Control-Max-Age: 86400\r\n"
                        + "Content-Length: 0\r\nConnection: close\r\n\r\n";
                out.write(head.getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                return;
            case "GET":
                get(r, out);
                return;
            case "POST":
                post(r, out);
                return;
            default:
                send(out, 405, json("error", "method not allowed"));
        }
    }

    private void get(Request r, OutputStream out) throws IOException, InterruptedException {
        switch (r.path) {
            case "/now":
                send(out, 200, hub.now().toString());
                return;
            case "/poll":
                long timeout = DEFAULT_POLL_MS;
                try {
                    timeout = (long) (Double.parseDouble(r.query.getOrDefault("timeout", "25")) * 1000);
                } catch (NumberFormatException ignored) {
                }
                List<JSONObject> commands = hub.take(timeout);
                send(out, 200, json("commands", new JSONArray(commands)));
                return;
            case "/plugin.js":
                String js = new String(assets.read("plugin.js"), StandardCharsets.UTF_8)
                        .replace("__LAMPA_REMOTE_BASE__", baseUrl(r));
                send(out, 200, "application/javascript; charset=utf-8", js.getBytes(StandardCharsets.UTF_8));
                return;
            case "/":
            case "/index.html":
                send(out, 200, "text/html; charset=utf-8", assets.read("index.html"));
                return;
            default:
                send(out, 404, json("error", "not found"));
        }
    }

    private void post(Request r, OutputStream out) throws IOException {
        JSONObject body;
        try {
            String text = new String(r.body, StandardCharsets.UTF_8).trim();
            Object parsed = text.isEmpty() ? new JSONObject() : new org.json.JSONTokener(text).nextValue();
            if (!(parsed instanceof JSONObject)) {
                send(out, 400, json("ok", false, "error", "expected a JSON object"));
                return;
            }
            body = (JSONObject) parsed;
        } catch (JSONException e) {
            send(out, 400, json("ok", false, "error", "bad request: " + e.getMessage()));
            return;
        }
        switch (r.path) {
            case "/state":
                hub.setState(body);
                logState(body);
                send(out, 200, json("ok", true));
                return;
            case "/cmd":
                JSONObject data = new JSONObject();
                try {
                    for (Map.Entry<String, String> e : r.query.entrySet()) data.put(e.getKey(), e.getValue());
                    for (java.util.Iterator<String> it = body.keys(); it.hasNext(); ) {
                        String k = it.next();
                        data.put(k, body.get(k));
                    }
                } catch (JSONException e) {
                    throw new IllegalStateException(e);
                }
                JSONObject command;
                try {
                    command = LampaHub.parseCommand(data);
                } catch (IllegalArgumentException e) {
                    send(out, 400, json("ok", false, "error", e.getMessage()));
                    return;
                }
                hub.push(command);
                log.info("lampa-remote: command " + command);
                send(out, 200, json("ok", true, "command", command, "tv_connected", hub.connected()));
                return;
            default:
                send(out, 404, json("error", "not found"));
        }
    }

    private String baseUrl(Request r) {
        String host = r.headers.get("host");
        if (host == null || !HOST.matcher(host).matches()) host = "127.0.0.1:" + port();
        return "http://" + host;
    }

    private void logState(JSONObject s) {
        String label = s.optBoolean("active") ? s.optString("display", s.optString("title", "untitled")) : "nothing playing";
        if (!label.equals(lastLabel)) {
            lastLabel = label;
            log.info("lampa-remote: now " + label);
        }
    }

    // ---- responses -------------------------------------------------------------------------------

    private static String json(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return o.toString();
    }

    private static void send(OutputStream out, int code, String json) throws IOException {
        send(out, code, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + code + " " + reason(code) + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200:
                return "OK";
            case 400:
                return "Bad Request";
            case 404:
                return "Not Found";
            case 405:
                return "Method Not Allowed";
            default:
                return "Status";
        }
    }

    private static void closeQuietly(Socket c) {
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }
}
