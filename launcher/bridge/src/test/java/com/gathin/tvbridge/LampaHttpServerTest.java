package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** The bridge's lampa-remote server against the protocol lampa-remote/server.py speaks. */
public class LampaHttpServerTest {

    private LampaHub hub;
    private LampaHttpServer server;
    private final AtomicInteger changes = new AtomicInteger();

    @Before
    public void start() throws IOException {
        hub = new LampaHub();
        hub.setListener(changes::incrementAndGet);
        // The real plugin from lampa-remote/web; tests run from launcher/bridge.
        server = new LampaHttpServer(hub, name -> Files.readAllBytes(Paths.get("../../lampa-remote/web", name)), m -> { });
        server.start(InetAddress.getLoopbackAddress(), 0);
    }

    @After
    public void stop() {
        server.stop();
    }

    private static final class Response {
        int code;
        String head;
        String body;

        JSONObject json() {
            return new JSONObject(body);
        }
    }

    /** One raw HTTP request, so the test also sees exactly what goes over the wire. */
    private Response call(String method, String path, String body, String... headers) throws IOException {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
            s.setSoTimeout(10_000);
            StringBuilder req = new StringBuilder(method + " " + path + " HTTP/1.1\r\n");
            boolean host = false;
            for (String h : headers) {
                req.append(h).append("\r\n");
                host |= h.toLowerCase().startsWith("host:");
            }
            if (!host) req.append("Host: 127.0.0.1:").append(server.port()).append("\r\n");
            byte[] bytes = body != null ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
            if (body != null) req.append("Content-Length: ").append(bytes.length).append("\r\n");
            req.append("\r\n");
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.write(bytes);
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) all.write(buf, 0, n);
            String text = all.toString("UTF-8");
            int split = text.indexOf("\r\n\r\n");
            Response r = new Response();
            r.head = text.substring(0, split);
            r.body = text.substring(split + 4);
            r.code = Integer.parseInt(r.head.split(" ")[1]);
            return r;
        }
    }

    @Test
    public void nowBeforeAnything() throws IOException {
        Response r = call("GET", "/now", null);
        assertEquals(200, r.code);
        JSONObject now = r.json();
        assertFalse(now.getBoolean("active"));
        assertFalse(now.getBoolean("tv_connected"));
        assertTrue(now.isNull("updated_ago"));
        assertTrue(r.head.contains("Access-Control-Allow-Origin: *"));
        assertTrue(r.head.contains("Cache-Control: no-store"));
    }

    @Test
    public void stateRoundTripAndListener() throws IOException {
        String state = "{\"active\":true,\"playing\":true,\"display\":\"Фильм\",\"current\":5,\"duration\":60}";
        assertEquals(200, call("POST", "/state", state, "Content-Type: text/plain;charset=UTF-8").code);
        JSONObject now = call("GET", "/now", null).json();
        assertEquals("Фильм", now.getString("display"));
        assertEquals(5, now.getInt("current"));
        assertTrue(now.getDouble("updated_ago") < 5);
        assertEquals(1, changes.get());
    }

    @Test
    public void commandGoesToPollOnce() throws IOException {
        Response r = call("POST", "/cmd", "{\"cmd\":\"seek\",\"value\":\"90\"}", "Content-Type: application/json");
        assertEquals(200, r.code);
        assertEquals(90, r.json().getJSONObject("command").getDouble("value"), 0);
        JSONArray got = call("GET", "/poll?timeout=1", null).json().getJSONArray("commands");
        assertEquals(1, got.length());
        assertEquals("seek", got.getJSONObject(0).getString("cmd"));
        assertEquals(0, call("GET", "/poll?timeout=0", null).json().getJSONArray("commands").length());
    }

    @Test
    public void queryStringCommand() throws IOException {
        Response r = call("POST", "/cmd?cmd=rewind&value=-30", null);
        assertEquals(200, r.code);
        assertEquals(-30, r.json().getJSONObject("command").getDouble("value"), 0);
    }

    @Test
    public void longPollWakesOnCommand() throws Exception {
        AtomicReference<JSONArray> got = new AtomicReference<>();
        Thread poll = new Thread(() -> {
            try {
                got.set(call("GET", "/poll?timeout=10", null).json().getJSONArray("commands"));
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        long start = System.currentTimeMillis();
        poll.start();
        Thread.sleep(200);
        assertTrue("a waiting poll counts as connected", call("GET", "/now", null).json().getBoolean("tv_connected"));
        call("POST", "/cmd", "{\"cmd\":\"pause\"}");
        poll.join(5_000);
        assertTrue(System.currentTimeMillis() - start < 5_000);
        assertEquals("pause", got.get().getJSONObject(0).getString("cmd"));
    }

    @Test
    public void badRequests() throws IOException {
        for (String body : new String[]{"{\"cmd\":\"explode\"}", "{\"cmd\":\"seek\"}", "{\"cmd\":\"seek\",\"value\":-1}",
                "{\"cmd\":\"rewind\",\"value\":0}", "{\"cmd\":\"seek\",\"value\":\"nan\"}", "[1,2]", "{not json"}) {
            Response r = call("POST", "/cmd", body);
            assertEquals(body, 400, r.code);
            assertFalse(body, r.json().getBoolean("ok"));
        }
        assertEquals(400, call("POST", "/cmd", null, "Transfer-Encoding: chunked").code);
        assertEquals(0, call("GET", "/poll?timeout=0", null).json().getJSONArray("commands").length());
        assertEquals(404, call("GET", "/nope", null).code);
        assertEquals(405, call("DELETE", "/now", null).code);
    }

    @Test
    public void corsPreflight() throws IOException {
        Response r = call("OPTIONS", "/state", null);
        assertEquals(204, r.code);
        assertTrue(r.head.contains("Access-Control-Allow-Origin: *"));
        assertTrue(r.head.contains("Access-Control-Allow-Private-Network: true"));
    }

    @Test
    public void pluginGetsItsBaseFromHost() throws IOException {
        Response r = call("GET", "/plugin.js", null, "Host: 127.0.0.1:8765");
        assertEquals(200, r.code);
        assertTrue(r.head.contains("application/javascript"));
        assertTrue(r.body.contains("'http://127.0.0.1:8765'"));
        assertFalse(r.body.contains("__LAMPA_REMOTE_BASE__"));
        Response evil = call("GET", "/plugin.js", null, "Host: x';alert(1);'");
        assertFalse(evil.body.contains("alert"));
        assertTrue(evil.body.contains("'http://127.0.0.1:" + server.port() + "'"));
    }

    @Test
    public void hubWithoutServer() {
        assertNull(new LampaHub().state().opt("display"));
        JSONObject c = LampaHub.parseCommand(new JSONObject().put("cmd", "rewind").put("value", 15));
        assertEquals(15, c.getDouble("value"), 0);
    }
}
