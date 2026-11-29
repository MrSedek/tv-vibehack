package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public class LampaHubTest {

    private final AtomicLong now = new AtomicLong(1_000);
    private final AtomicInteger changes = new AtomicInteger();

    private LampaHub hub() {
        return new LampaHub(now::get, changes::incrementAndGet);
    }

    private LampaHub hub(long answerWaitMs) {
        return new LampaHub(now::get, changes::incrementAndGet, answerWaitMs);
    }

    /** Polls on another thread until it has a command, so the hub counts as connected meanwhile. */
    private static Thread poll(LampaHub hub, AtomicReference<List<JSONObject>> out) {
        Thread t = new Thread(() -> {
            try {
                out.set(hub.take(2_000));
            } catch (InterruptedException ignored) {
            }
        });
        t.start();
        return t;
    }

    private static void waitUntil(java.util.function.BooleanSupplier ok) throws Exception {
        long end = System.nanoTime() + 3_000_000_000L;
        while (!ok.getAsBoolean()) {
            if (System.nanoTime() > end) throw new AssertionError("timed out");
            Thread.sleep(5);
        }
    }

    @Test
    public void stateRoundTrip() throws Exception {
        LampaHub hub = hub();
        assertFalse(hub.state().getBoolean("active"));
        JSONObject state = new JSONObject().put("active", true).put("title", "Dune").put("settings", true);
        hub.putState(state);
        assertEquals(state.toString(), hub.state().toString());
        assertTrue(hub.settings());
        assertEquals(1, changes.get());
        hub.putState(new JSONObject().put("active", false));
        assertFalse(hub.settings());
        assertEquals(2, changes.get());
    }

    @Test
    public void stateIsACopy() throws Exception {
        LampaHub hub = hub();
        hub.state().put("x", 1);
        assertFalse(hub.state().has("x"));
    }

    @Test
    public void notConnectedUntilPolled() {
        assertFalse(hub().connected());
    }

    @Test
    public void connectedWhilePollingAndForGrace() throws Exception {
        LampaHub hub = hub();
        AtomicReference<List<JSONObject>> got = new AtomicReference<>();
        Thread t = poll(hub, got);
        waitUntil(hub::connected);
        assertEquals(1, changes.get());
        hub.enqueue(new JSONObject().put("cmd", "pause"));
        t.join();
        assertEquals(1, got.get().size());
        assertTrue(hub.connected());
        now.addAndGet(LampaHub.CONNECTED_GRACE_MS - 1);
        hub.tick();
        assertTrue(hub.connected());
        now.addAndGet(2);
        hub.tick();
        assertFalse(hub.connected());
        assertEquals(2, changes.get());
        hub.tick();
        assertEquals(2, changes.get());
    }

    @Test
    public void askAnswered() throws Exception {
        LampaHub hub = hub();
        AtomicReference<List<JSONObject>> got = new AtomicReference<>();
        Thread t = poll(hub, got);
        waitUntil(hub::connected);
        AtomicReference<LampaHub.Answer> answer = new AtomicReference<>();
        Thread asker = new Thread(() -> {
            try {
                answer.set(hub.ask(new JSONObject().put("cmd", "screen")));
            } catch (Exception ignored) {
            }
        });
        asker.start();
        t.join();
        JSONObject command = got.get().get(0);
        assertEquals("screen", command.getString("cmd"));
        assertTrue(command.getString("id").matches("[0-9a-f]{12}"));
        hub.putResult(new JSONObject().put("id", command.getString("id")).put("ok", true)
                .put("screen", new JSONObject().put("title", "Home")));
        asker.join();
        assertEquals(LampaHub.Outcome.OK, answer.get().outcome);
        assertFalse(answer.get().result.has("id"));
        assertTrue(answer.get().result.getBoolean("ok"));
        assertEquals("Home", answer.get().result.getJSONObject("screen").getString("title"));
    }

    @Test
    public void askKeepsOtherFields() throws Exception {
        LampaHub hub = hub();
        AtomicReference<List<JSONObject>> got = new AtomicReference<>();
        Thread t = poll(hub, got);
        waitUntil(hub::connected);
        Thread asker = new Thread(() -> {
            try {
                hub.ask(new JSONObject().put("cmd", "open_card").put("card", 42).put("type", "movie"));
            } catch (Exception ignored) {
            }
        });
        asker.start();
        t.join();
        JSONObject command = got.get().get(0);
        assertEquals(42, command.getInt("card"));
        assertEquals("movie", command.getString("type"));
        asker.interrupt();
        asker.join();
    }

    @Test
    public void askWhenOffline() throws Exception {
        LampaHub hub = hub();
        LampaHub.Answer answer = hub.ask(new JSONObject().put("cmd", "screen"));
        assertEquals(LampaHub.Outcome.OFFLINE, answer.outcome);
        assertTrue(hub.take(0).isEmpty());
    }

    @Test
    public void unansweredCommandIsDropped() throws Exception {
        LampaHub hub = hub(200);
        hub.take(0); // a poll just ended: connected
        assertTrue(hub.connected());
        LampaHub.Answer answer = hub.ask(new JSONObject().put("cmd", "screen"));
        assertEquals(LampaHub.Outcome.TIMEOUT, answer.outcome);
        assertTrue(hub.take(0).isEmpty());
    }

    @Test
    public void queuedCommandExpires() throws Exception {
        LampaHub hub = hub();
        hub.enqueue(new JSONObject().put("cmd", "pause"));
        now.addAndGet(LampaHub.QUEUED_TTL_MS);
        List<JSONObject> got = hub.take(0);
        assertEquals(1, got.size());
        assertEquals("pause", got.get(0).getString("cmd"));

        hub.enqueue(new JSONObject().put("cmd", "play"));
        now.addAndGet(LampaHub.QUEUED_TTL_MS + 1);
        assertTrue(hub.take(0).isEmpty());
    }

    @Test
    public void badResultsAreIgnored() throws Exception {
        LampaHub hub = hub();
        hub.putResult(new JSONObject().put("ok", true));
        hub.putResult(new JSONObject().put("id", new JSONArray().put("a")).put("ok", true));
        hub.putResult(new JSONObject().put("id", "ffffffffffff").put("ok", true));
        hub.putResult(new JSONObject().put("id", 5));
    }

    @Test
    public void answersGoToTheirAskers() throws Exception {
        LampaHub hub = hub();
        hub.take(0);
        AtomicReference<LampaHub.Answer> a = new AtomicReference<>();
        AtomicReference<LampaHub.Answer> b = new AtomicReference<>();
        Thread ta = asker(hub, "a", a);
        Thread tb = asker(hub, "b", b);
        List<JSONObject> got = new java.util.ArrayList<>();
        long end = System.nanoTime() + 3_000_000_000L;
        while (got.size() < 2 && System.nanoTime() < end) got.addAll(hub.take(100));
        assertEquals(2, got.size());
        for (int i = got.size() - 1; i >= 0; i--) {
            JSONObject c = got.get(i);
            hub.putResult(new JSONObject().put("id", c.getString("id")).put("echo", c.getString("tag")));
        }
        ta.join();
        tb.join();
        assertNotNull(a.get());
        assertEquals("a", a.get().result.getString("echo"));
        assertEquals("b", b.get().result.getString("echo"));
    }

    private static Thread asker(LampaHub hub, String tag, AtomicReference<LampaHub.Answer> out) {
        Thread t = new Thread(() -> {
            try {
                out.set(hub.ask(new JSONObject().put("cmd", "screen").put("tag", tag)));
            } catch (Exception ignored) {
            }
        });
        t.start();
        return t;
    }

    @Test
    public void askWaitsAsLongAsAsked() throws Exception {
        LampaHub hub = hub();
        hub.take(0); // connected
        JSONObject command = new JSONObject().put("cmd", "watch").put("card", 1).put("type", "movie");
        Thread answerer = new Thread(() -> {
            try {
                for (int i = 0; i < 2; i++) {
                    List<JSONObject> got = hub.take(2_000);
                    Thread.sleep(100);
                    hub.putResult(new JSONObject().put("id", got.get(0).getString("id")).put("ok", true));
                }
            } catch (Exception ignored) {
            }
        });
        answerer.start();
        assertEquals(LampaHub.Outcome.TIMEOUT, hub.ask(command, 50).outcome);
        assertEquals(LampaHub.Outcome.OK, hub.ask(command, 500).outcome);
        answerer.interrupt();
        answerer.join();
    }
}
