package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class LampaHttpTest {

    private LampaHub hub;
    private LampaHttp http;

    @Before
    public void setUp() throws Exception {
        hub = new LampaHub(System::currentTimeMillis, () -> { });
        http = new LampaHttp(hub, "var BASE = '__LAMPA_REMOTE_BASE__'; // Привет", 0);
        http.start();
    }

    @After
    public void tearDown() {
        http.stop();
    }

    private static final class Reply {
        int status;
        String headers;
        String body;

        String header(String name) {
            for (String line : headers.split("\r\n")) {
                if (line.toLowerCase().startsWith(name.toLowerCase() + ":")) return line.substring(name.length() + 1).trim();
            }
            return null;
        }
    }

    /** Sends raw request bytes and reads the answer until the server closes. */
    private Reply raw(byte[] request) throws Exception {
        try (Socket s = new Socket(InetAddress.getByName("127.0.0.1"), http.port())) {
            s.setSoTimeout(10_000);
            OutputStream out = s.getOutputStream();
            out.write(request);
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) all.write(buf, 0, n);
            String text = new String(all.toByteArray(), StandardCharsets.UTF_8);
            int split = text.indexOf("\r\n\r\n");
            Reply r = new Reply();
            r.headers = text.substring(0, split);
            r.body = text.substring(split + 4);
            r.status = Integer.parseInt(r.headers.split(" ")[1]);
            return r;
        }
    }

    private Reply send(String method, String path, String body) throws Exception {
        byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        String head = method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                + (body == null ? "" : "Content-Type: text/plain;charset=UTF-8\r\nContent-Length: " + b.length + "\r\n")
                + "\r\n";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(b);
        return raw(out.toByteArray());
    }

    @Test
    public void listensOnLoopbackOnly() {
        assertTrue(http.boundAddress().isLoopbackAddress());
        assertTrue(http.port() > 0);
    }

    @Test
    public void servesPluginWithItsAddress() throws Exception {
        Reply r = send("GET", "/plugin.js", null);
        assertEquals(200, r.status);
        assertTrue(r.header("Content-Type").startsWith("application/javascript"));
        assertTrue(r.body.contains("'http://127.0.0.1:" + http.port() + "'"));
        assertFalse(r.body.contains("__LAMPA_REMOTE_BASE__"));
        assertTrue(r.body.contains("Привет"));
    }

    @Test
    public void stateAndPoll() throws Exception {
        Reply r = send("POST", "/state", "{\"active\":true,\"title\":\"Привет\"}");
        assertEquals(200, r.status);
        assertEquals("{\"ok\":true}", r.body);
        assertEquals("Привет", hub.state().getString("title"));

        Reply empty = send("GET", "/poll?timeout=0", null);
        assertEquals(200, empty.status);
        assertEquals(0, new JSONObject(empty.body).getJSONArray("commands").length());

        hub.enqueue(new JSONObject("{\"cmd\":\"pause\"}"));
        Reply one = send("GET", "/poll?timeout=0", null);
        assertEquals("pause", new JSONObject(one.body).getJSONArray("commands").getJSONObject(0).getString("cmd"));
    }

    @Test
    public void resultReachesAsk() throws Exception {
        send("GET", "/poll?timeout=0", null); // makes the plugin count as connected
        AtomicReference<LampaHub.Answer> answer = new AtomicReference<>();
        Thread asker = new Thread(() -> {
            try {
                answer.set(hub.ask(new JSONObject("{\"cmd\":\"screen\"}")));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        asker.start();
        Reply poll = send("GET", "/poll?timeout=5", null);
        JSONObject cmd = new JSONObject(poll.body).getJSONArray("commands").getJSONObject(0);
        String id = cmd.getString("id");
        Reply res = send("POST", "/result", "{\"id\":\"" + id + "\",\"ok\":true,\"screen\":\"home\"}");
        assertEquals(200, res.status);
        asker.join(5000);
        assertNotNull(answer.get());
        assertEquals(LampaHub.Outcome.OK, answer.get().outcome);
        assertEquals("home", answer.get().result.getString("screen"));
    }

    @Test
    public void corsAndOptions() throws Exception {
        for (Reply r : new Reply[]{send("GET", "/plugin.js", null), send("POST", "/state", "{}"),
                send("GET", "/poll?timeout=0", null), send("GET", "/nope", null), send("OPTIONS", "/state", null)}) {
            assertEquals("*", r.header("Access-Control-Allow-Origin"));
            assertEquals("no-store", r.header("Cache-Control"));
        }
        Reply o = send("OPTIONS", "/state", null);
        assertEquals(204, o.status);
        assertEquals("GET, POST, OPTIONS", o.header("Access-Control-Allow-Methods"));
        assertEquals("Content-Type", o.header("Access-Control-Allow-Headers"));
        // Chrome's Private Network Access: Lampa's page may be from elsewhere, the bridge is on loopback.
        assertEquals("true", o.header("Access-Control-Allow-Private-Network"));
    }

    @Test
    public void deeplyNestedJsonIsRefusedAndTheServerLivesOn() throws Exception {
        StringBuilder nested = new StringBuilder();
        for (int i = 0; i < LampaHttp.MAX_BODY; i++) nested.append('[');
        assertEquals(400, send("POST", "/state", nested.toString()).status);
        nested.setCharAt(0, '{');
        nested.insert(1, "\"a\":");
        nested.setLength(LampaHttp.MAX_BODY);
        assertEquals(400, send("POST", "/result", nested.toString()).status);
        assertEquals(200, send("POST", "/state", "{\"active\":true}").status);
        assertEquals(200, send("GET", "/plugin.js", null).status);
    }

    /**
     * Android's org.json recurses without a depth limit (the JVM one in these tests stops at 512), so
     * there deeply nested JSON throws StackOverflowError mid-request; an uncaught one would end the
     * bridge's process. Thrown here from the hub's change callback, which runs on the worker too.
     */
    @Test
    public void aThrowableMidRequestIsA400AndTheServerLivesOn() throws Exception {
        http.stop();
        AtomicInteger changes = new AtomicInteger();
        hub = new LampaHub(System::currentTimeMillis, () -> {
            if (changes.getAndIncrement() == 0) throw new StackOverflowError();
        });
        http = new LampaHttp(hub, "x", 0);
        http.start();
        assertEquals(400, send("POST", "/state", "{\"active\":true}").status);
        assertEquals(200, send("POST", "/state", "{\"active\":true}").status);
        assertEquals(200, send("GET", "/plugin.js", null).status);
    }

    @Test
    public void badBodiesAreRefused() throws Exception {
        assertEquals(400, send("POST", "/state", "[1,2]").status);
        assertEquals(400, send("POST", "/state", "not json").status);
        assertEquals(400, send("POST", "/result", "\"x\"").status);
        StringBuilder big = new StringBuilder("{\"a\":\"");
        for (int i = 0; i < 1024 * 1024; i++) big.append('x');
        big.append("\"}");
        assertEquals(400, send("POST", "/state", big.toString()).status);
        String chunked = "POST /state HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n2\r\n{}\r\n0\r\n\r\n";
        assertEquals(400, raw(chunked.getBytes(StandardCharsets.UTF_8)).status);
        assertEquals(200, send("GET", "/plugin.js", null).status);
    }

    @Test
    public void unknownPathIs404() throws Exception {
        assertEquals(404, send("GET", "/now", null).status);
        assertEquals(404, send("POST", "/cmd", "{}").status);
    }
}
