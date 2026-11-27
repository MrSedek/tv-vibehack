package com.gathin.tvbridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The Lampa plugin's way to the bridge: plain HTTP on 127.0.0.1, answering like lampa-remote/server.py
 * for /plugin.js, /state, /poll, /result and OPTIONS. Lives in the notification listener's process, so
 * it costs one waiting thread plus one per open connection (at most {@link #MAX_CONNECTIONS}).
 */
final class LampaHttp {

    static final int PORT = 8765;
    static final int MAX_CONNECTIONS = 8;
    static final int MAX_BODY = 64 * 1024;
    static final int MAX_HEADERS = 16 * 1024;
    static final int DEFAULT_POLL_S = 25;
    static final int MAX_POLL_S = 30;
    static final String BASE_PLACEHOLDER = "__LAMPA_REMOTE_BASE__";
    /** A client gets this long to send its request; a long poll then waits on the hub, not the socket. */
    private static final int REQUEST_TIMEOUT_MS = 10_000;
    private static final int LINGER_MS = 300;
    /** At most this much unread input is thrown away after the answer, so the client sees it, not a reset. */
    private static final int DRAIN_LIMIT = 4 * 1024 * 1024;

    private final LampaHub hub;
    private final String pluginJs;
    private final int requestedPort;
    private final AtomicInteger open = new AtomicInteger();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final Set<Thread> workers = ConcurrentHashMap.newKeySet();
    private volatile ServerSocket server;
    private volatile Thread acceptor;

    /** {@code pluginJs} holds {@value #BASE_PLACEHOLDER}, which is replaced by this server's own address. */
    LampaHttp(LampaHub hub, String pluginJs, int port) {
        this.hub = hub;
        this.pluginJs = pluginJs;
        this.requestedPort = port;
    }

    /** Starts listening on the loopback only. */
    synchronized void start() throws IOException {
        if (server != null) return;
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), requestedPort));
        server = s;
        Thread t = new Thread(() -> acceptLoop(s), "lampa-http-accept");
        t.setDaemon(true);
        acceptor = t;
        t.start();
    }

    int port() {
        ServerSocket s = server;
        return s == null ? -1 : s.getLocalPort();
    }

    InetAddress boundAddress() {
        return server.getInetAddress();
    }

    synchronized void stop() {
        ServerSocket s = server;
        if (s == null) return;
        server = null;
        try {
            s.close();
        } catch (IOException ignored) {
            // closing anyway
        }
        for (Socket c : sockets) closeQuietly(c);
        for (Thread w : workers) w.interrupt(); // a long poll waits on the hub, not on its socket
        Thread a = acceptor;
        if (a != null) a.interrupt();
        acceptor = null;
    }

    private void acceptLoop(ServerSocket s) {
        while (!s.isClosed()) {
            Socket c;
            try {
                c = s.accept();
            } catch (IOException e) {
                return;
            }
            if (open.incrementAndGet() > MAX_CONNECTIONS) {
                open.decrementAndGet();
                closeQuietly(c);
                continue;
            }
            sockets.add(c);
            Thread w = new Thread(() -> {
                try {
                    handle(c);
                    lingerClose(c);
                } finally {
                    sockets.remove(c);
                    workers.remove(Thread.currentThread());
                    open.decrementAndGet();
                    closeQuietly(c);
                }
            }, "lampa-http-conn");
            w.setDaemon(true);
            workers.add(w);
            w.start();
        }
    }

    private void handle(Socket c) {
        Tracked out = null;
        try {
            c.setSoTimeout(REQUEST_TIMEOUT_MS);
            out = new Tracked(c.getOutputStream());
            serve(c.getInputStream(), out);
        } catch (IOException | JSONException e) {
            // client went away or timed out; nothing to answer
        } catch (Throwable t) {
            // Nothing may escape the worker: on Android an uncaught throwable ends the process, the
            // bridge with it. Android's org.json recurses without a depth limit, so deeply nested JSON
            // throws StackOverflowError here (caught once the stack has unwound).
            if (out != null && !out.used) {
                try {
                    reply(out, 400, error("bad request"));
                } catch (Throwable ignored) {
                    // the client gets nothing then
                }
            }
        }
    }

    private void serve(InputStream in, OutputStream out) throws IOException, JSONException {
        String head = readHead(in);
        if (head == null) return;
        String[] lines = head.split("\r\n");
        String[] req = lines[0].split(" ");
        if (req.length < 2) {
            reply(out, 400, error("bad request: malformed request line"));
            return;
        }
        String method = req[0].toUpperCase(Locale.ROOT);
        String target = req[1];
        long length = 0;
        boolean chunked = false;
        boolean badLength = false;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) continue;
            String name = lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = lines[i].substring(colon + 1).trim();
            if (name.equals("transfer-encoding") && value.toLowerCase(Locale.ROOT).contains("chunked")) chunked = true;
            if (name.equals("content-length")) {
                try {
                    length = Long.parseLong(value);
                    if (length < 0) badLength = true;
                } catch (NumberFormatException e) {
                    badLength = true;
                }
            }
        }
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q);
        String query = q < 0 ? "" : target.substring(q + 1);

        if (method.equals("OPTIONS")) {
            reply(out, 204, null);
        } else if (method.equals("GET") && path.equals("/plugin.js")) {
            String base = "http://127.0.0.1:" + port();
            send(out, 200, pluginJs.replace(BASE_PLACEHOLDER, base), "application/javascript; charset=utf-8");
        } else if (method.equals("GET") && path.equals("/poll")) {
            poll(out, query);
        } else if (method.equals("POST") && (path.equals("/state") || path.equals("/result"))) {
            if (chunked || badLength) {
                reply(out, 400, error("bad request: " + (chunked
                        ? "chunked bodies are not supported, send Content-Length" : "bad Content-Length")));
                return;
            }
            if (length > MAX_BODY) {
                reply(out, 400, error("bad request: body too large"));
                return;
            }
            JSONObject body = parseObject(readBody(in, (int) length));
            if (body == null) {
                reply(out, 400, error("bad request: " + (path.equals("/state") ? "state" : "result")
                        + " must be a JSON object"));
                return;
            }
            if (path.equals("/state")) hub.putState(body);
            else hub.putResult(body);
            reply(out, 200, ok());
        } else {
            reply(out, 404, new JSONObject().put("error", "not found"));
        }
    }

    private void poll(OutputStream out, String query) throws IOException, JSONException {
        double timeout = DEFAULT_POLL_S;
        for (String pair : query.split("&")) {
            if (pair.startsWith("timeout=")) {
                try {
                    timeout = Double.parseDouble(pair.substring(8));
                } catch (NumberFormatException e) {
                    timeout = DEFAULT_POLL_S;
                }
            }
        }
        if (Double.isNaN(timeout)) timeout = DEFAULT_POLL_S;
        timeout = Math.max(0, Math.min(timeout, MAX_POLL_S));
        List<JSONObject> commands;
        try {
            commands = hub.take((long) (timeout * 1000));
        } catch (InterruptedException e) {
            return; // stopping
        }
        JSONArray arr = new JSONArray();
        for (JSONObject cmd : commands) arr.put(cmd);
        reply(out, 200, new JSONObject().put("commands", arr));
    }

    /** Reads up to the blank line; returns the request line and headers, or null if the client sent nothing. */
    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0; // matched characters of \r\n\r\n
        int b;
        while ((b = in.read()) >= 0) {
            buf.write(b);
            if (buf.size() > MAX_HEADERS) return null;
            if (b == (state % 2 == 0 ? '\r' : '\n')) {
                if (++state == 4) {
                    return new String(buf.toByteArray(), 0, buf.size() - 4, StandardCharsets.ISO_8859_1);
                }
            } else {
                state = b == '\r' ? 1 : 0;
            }
        }
        return null;
    }

    private static byte[] readBody(InputStream in, int length) throws IOException {
        byte[] body = new byte[length];
        int got = 0;
        while (got < length) {
            int n = in.read(body, got, length - got);
            if (n < 0) throw new IOException("body cut short");
            got += n;
        }
        return body;
    }

    /**
     * After the answer: signal the end, then read away what the client still sends (an unread body or a
     * chunked one) for a moment. Closing with unread input would reset the connection and the client
     * would lose the answer.
     */
    private static void lingerClose(Socket c) {
        byte[] sink = new byte[8192];
        long left = DRAIN_LIMIT;
        try {
            c.shutdownOutput();
            c.setSoTimeout(LINGER_MS);
            InputStream in = c.getInputStream();
            while (left > 0) {
                int n = in.read(sink);
                if (n < 0) return;
                left -= n;
            }
        } catch (IOException ignored) {
            // the answer is already sent
        }
    }

    /** An empty body counts as {} like in server.py; anything but a JSON object is null. */
    private static JSONObject parseObject(byte[] raw) {
        String text = new String(raw, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) return new JSONObject();
        try {
            Object value = new org.json.JSONTokener(text).nextValue();
            return value instanceof JSONObject ? (JSONObject) value : null;
        } catch (JSONException e) {
            return null;
        }
    }

    private static JSONObject ok() throws JSONException {
        return new JSONObject().put("ok", true);
    }

    private static JSONObject error(String message) throws JSONException {
        return new JSONObject().put("ok", false).put("error", message);
    }

    private static void reply(OutputStream out, int status, JSONObject body) throws IOException {
        send(out, status, body == null ? null : body.toString(), "application/json; charset=utf-8");
    }

    private static void send(OutputStream out, int status, String body, String type) throws IOException {
        byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
        if (status != 204) h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Content-Length: ").append(bytes.length).append("\r\n");
        h.append("Cache-Control: no-store\r\n");
        h.append("Access-Control-Allow-Origin: *\r\n");
        if (status == 204) {
            h.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n");
            h.append("Access-Control-Allow-Headers: Content-Type\r\n");
            h.append("Access-Control-Max-Age: 86400\r\n");
            // Private Network Access: lets a page loaded from elsewhere reach the loopback.
            h.append("Access-Control-Allow-Private-Network: true\r\n");
        }
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.write(bytes);
        out.flush();
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 204: return "No Content";
            case 400: return "Bad Request";
            default: return "Not Found";
        }
    }

    /** Remembers whether anything was written, so a failed request is answered only if nothing was. */
    private static final class Tracked extends FilterOutputStream {
        boolean used;

        Tracked(OutputStream out) {
            super(out);
        }

        @Override
        public void write(int b) throws IOException {
            used = true;
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            used = true;
            out.write(b, off, len);
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }
}
