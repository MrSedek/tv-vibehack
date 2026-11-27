package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class PhoneSessionTest {

    static class FakeHost implements PhoneSession.Host {
        NowState now = NowState.IDLE;
        boolean controls = true;
        String lastAction;
        long lastMs;
        boolean tvOn = true;
        LampaHub.Answer lampaAnswer = new LampaHub.Answer(LampaHub.Outcome.OK, new JSONObject());
        JSONObject lastLampa;
        boolean lampaConnected = true;
        boolean lampaSettings = true;

        public LampaHub.Answer lampa(JSONObject command) {
            lastLampa = command;
            return lampaAnswer;
        }

        public boolean lampaConnected() {
            return lampaConnected;
        }

        public boolean lampaSettings() {
            return lampaSettings;
        }

        public NowState now() {
            return now;
        }

        public long elapsedNow() {
            return 0;
        }

        public List<Wire.ShelfItem> shelf() {
            return new ArrayList<>();
        }

        public List<Wire.AppItem> apps() {
            return new ArrayList<>();
        }

        public byte[] art(String id) {
            return "0123456789abcdef".equals(id) ? new byte[]{1, 2, 3} : null;
        }

        public boolean control(String a, long ms) {
            lastAction = a;
            lastMs = ms;
            return controls;
        }

        public boolean tvOn() {
            return tvOn;
        }

        public void tvOn(boolean on) {
            tvOn = on;
        }
    }

    private static final String HELLO = "{\"t\":\"hello\",\"v\":1,\"id\":\"p1\",\"name\":\"Galaxy\"";
    private final List<String> out = new ArrayList<>();
    private boolean closed;
    private final PhoneRegistry registry = new PhoneRegistry(new PhoneRegistryTest.MapStore(), new SecureRandom(), () -> 0L);
    private final FakeHost host = new FakeHost();
    private final PhoneSession session = new PhoneSession(registry, host, out::add, () -> closed = true);

    private List<String> types() throws Exception {
        List<String> t = new ArrayList<>();
        for (String line : out) t.add(new JSONObject(line).getString("t"));
        return t;
    }

    private JSONObject last() throws Exception {
        return new JSONObject(out.get(out.size() - 1));
    }

    private String authed() throws Exception {
        String token = registry.issueToken("p1", "Galaxy");
        session.onLine(HELLO + ",\"token\":\"" + token + "\"}");
        out.clear();
        return token;
    }

    @Test
    public void pingIsAnsweredBeforeHello() throws Exception {
        session.onLine("{\"t\":\"ping\"}");
        assertEquals(Collections.singletonList("pong"), types());
    }

    @Test
    public void helloWithoutTokenGetsANonceThatFindsThisSession() throws Exception {
        session.onLine(HELLO + "}");
        String nonce = last().getString("nonce");
        assertTrue(nonce.matches("[0-9a-f]{32}"));
        assertSame(session, registry.takeNonce(nonce));
    }

    @Test
    public void completingPairingSendsTokenThenWelcomeNowShelf() throws Exception {
        session.onLine(HELLO + "}");
        session.completePairing();
        assertEquals(Arrays.asList("pair", "paired", "welcome", "now", "shelf", "tv", "lampa_state"), types());
        assertTrue(registry.check("p1", new JSONObject(out.get(1)).getString("token")));
        assertTrue(session.isAuthed());
    }

    @Test
    public void closedSessionIgnoresLatePairing() throws Exception {
        session.onLine(HELLO + "}");
        session.markClosed();
        session.completePairing();
        assertEquals(Collections.singletonList("pair"), types());
        assertFalse(session.isAuthed());
    }

    @Test
    public void helloWithValidTokenIsWelcomed() throws Exception {
        String token = registry.issueToken("p1", "Galaxy");
        session.onLine(HELLO + ",\"token\":\"" + token + "\"}");
        assertEquals(Arrays.asList("welcome", "now", "shelf", "tv", "lampa_state"), types());
        assertEquals("p1", session.phoneId());
    }

    @Test
    public void helloWithWrongTokenIsRefusedAndClosed() throws Exception {
        session.onLine(HELLO + ",\"token\":\"" + "0".repeat(64) + "\"}");
        assertEquals("unauthorized", last().getString("code"));
        assertTrue(closed);
    }

    @Test
    public void commandsBeforeHelloAreRefused() throws Exception {
        session.onLine("{\"t\":\"ctl\",\"a\":\"pause\"}");
        assertEquals("unauthorized", last().getString("code"));
        assertTrue(closed);
    }

    @Test
    public void brokenLineIsABadRequestButKeepsTheConnection() throws Exception {
        session.onLine("not json");
        assertEquals("bad_request", last().getString("code"));
        assertFalse(closed);
    }

    @Test
    public void secondHelloIsABadRequest() throws Exception {
        String token = authed();
        session.onLine(HELLO + ",\"token\":\"" + token + "\"}");
        assertEquals("bad_request", last().getString("code"));
    }

    @Test
    public void ctlRepliesWithFreshNow() throws Exception {
        authed();
        session.onLine("{\"t\":\"ctl\",\"a\":\"seek\",\"ms\":60000}");
        assertEquals("seek", host.lastAction);
        assertEquals(60_000, host.lastMs);
        assertEquals("now", last().getString("t"));
    }

    @Test
    public void ctlWithoutSessionIsNoSession() throws Exception {
        authed();
        host.controls = false;
        session.onLine("{\"t\":\"ctl\",\"a\":\"pause\"}");
        assertEquals("no_session", last().getString("code"));
    }

    @Test
    public void getArt() throws Exception {
        authed();
        session.onLine("{\"t\":\"get\",\"what\":\"art\",\"id\":\"0123456789abcdef\"}");
        assertEquals("AQID", last().getString("data"));
        session.onLine("{\"t\":\"get\",\"what\":\"art\",\"id\":\"ffffffffffffffff\"}");
        assertEquals("bad_request", last().getString("code"));
    }

    @Test
    public void welcomeSaysWhetherTheTvIsOn() throws Exception {
        host.tvOn = false;
        String token = registry.issueToken("p1", "Galaxy");
        session.onLine(HELLO + ",\"token\":\"" + token + "\"}");
        JSONObject tv = new JSONObject(out.get(out.size() - 2));
        assertEquals("tv", tv.getString("t"));
        assertFalse(tv.getBoolean("on"));
    }

    @Test
    public void aPhoneThatTurnedTheTvOnSaysSo() throws Exception {
        host.tvOn = false;
        authed();
        session.onLine("{\"t\":\"tv\",\"on\":true}");
        assertTrue(host.tvOn);
        assertTrue(out.isEmpty());
    }

    @Test
    public void tvBeforeHelloIsRefused() throws Exception {
        session.onLine("{\"t\":\"tv\",\"on\":true}");
        assertEquals("unauthorized", last().getString("code"));
        assertTrue(host.tvOn);
    }

    @Test
    public void pushTvGoesOnlyToAPhoneLetIn() throws Exception {
        session.pushTv(false);
        assertTrue(out.isEmpty());
        authed();
        session.pushTv(false);
        assertEquals("tv", last().getString("t"));
        assertFalse(last().getBoolean("on"));
    }

    @Test
    public void pushNowIsSilentBeforeAuth() {
        session.pushNow(NowState.IDLE);
        assertTrue(out.isEmpty());
    }

    @Test
    public void secondHelloBeforePairingIsABadRequest() throws Exception {
        session.onLine(HELLO + "}");
        session.onLine(HELLO + "}");
        assertEquals(Arrays.asList("pair", "err"), types());
        assertEquals("bad_request", last().getString("code"));
    }

    @Test
    public void closedSessionIgnoresLines() {
        session.markClosed();
        session.onLine("{\"t\":\"ping\"}");
        assertTrue(out.isEmpty());
    }

    @Test(timeout = 10_000)
    public void pushNowDoesNotWaitForASlowRequest() throws Exception {
        CountDownLatch inApps = new CountDownLatch(1), release = new CountDownLatch(1);
        FakeHost slow = new FakeHost() {
            @Override
            public List<Wire.AppItem> apps() {
                inApps.countDown();
                try {
                    release.await();
                } catch (InterruptedException ignored) {
                }
                return new ArrayList<>();
            }
        };
        List<String> lines = Collections.synchronizedList(new ArrayList<>());
        PhoneSession s = new PhoneSession(registry, slow, lines::add, () -> { });
        s.onLine(HELLO + ",\"token\":\"" + registry.issueToken("p1", "Galaxy") + "\"}");
        Thread reader = new Thread(() -> s.onLine("{\"t\":\"get\",\"what\":\"apps\"}"));
        reader.start();
        assertTrue(inApps.await(2, TimeUnit.SECONDS));
        Thread pusher = new Thread(() -> s.pushNow(NowState.IDLE));
        pusher.start();
        pusher.join(1_000);
        boolean pushed = !pusher.isAlive();
        release.countDown();
        reader.join(1_000);
        pusher.join(1_000);
        assertTrue("pushNow waited for a request that was still running", pushed);
    }

    @Test
    public void welcomeEndsWithLampaState() throws Exception {
        host.lampaConnected = true;
        host.lampaSettings = false;
        String token = registry.issueToken("p1", "Galaxy");
        session.onLine(HELLO + ",\"token\":\"" + token + "\"}");
        JSONObject l = last();
        assertEquals("lampa_state", l.getString("t"));
        assertTrue(l.getBoolean("connected"));
        assertFalse(l.getBoolean("settings"));
        assertEquals("tv", new JSONObject(out.get(out.size() - 2)).getString("t"));
    }

    @Test
    public void lampaAnswerOk() throws Exception {
        authed();
        host.lampaAnswer = new LampaHub.Answer(LampaHub.Outcome.OK,
                new JSONObject().put("ok", true).put("screen", new JSONObject().put("title", "Dune")));
        session.onLine("{\"t\":\"lampa\",\"op\":\"open_card\",\"id\":7,\"type\":\"tv\"}");
        JSONObject r = last();
        assertEquals("lampa", r.getString("t"));
        assertTrue(r.getBoolean("ok"));
        assertEquals("Dune", r.getJSONObject("screen").getString("title"));
        assertEquals("open_card", host.lastLampa.getString("cmd"));
        assertEquals(7, host.lastLampa.getInt("card"));
    }

    @Test
    public void lampaOffline() throws Exception {
        authed();
        host.lampaAnswer = new LampaHub.Answer(LampaHub.Outcome.OFFLINE, null);
        session.onLine("{\"t\":\"lampa\",\"op\":\"screen\"}");
        assertEquals("err", last().getString("t"));
        assertEquals("lampa_offline", last().getString("code"));
    }

    @Test
    public void lampaTimeout() throws Exception {
        authed();
        host.lampaAnswer = new LampaHub.Answer(LampaHub.Outcome.TIMEOUT, null);
        session.onLine("{\"t\":\"lampa\",\"op\":\"screen\"}");
        assertEquals("lampa_timeout", last().getString("code"));
    }

    @Test
    public void lampaBadRequestNeverReachesTheHost() throws Exception {
        authed();
        session.onLine("{\"t\":\"lampa\",\"op\":\"nav\",\"dir\":\"x\"}");
        assertEquals("bad_request", last().getString("code"));
        assertEquals(null, host.lastLampa);
    }

    @Test
    public void lampaBeforeAuthIsRefused() throws Exception {
        session.onLine("{\"t\":\"lampa\",\"op\":\"screen\"}");
        assertEquals("unauthorized", last().getString("code"));
        assertTrue(closed);
        assertEquals(null, host.lastLampa);
    }

    @Test
    public void pushLampaState() throws Exception {
        session.pushLampaState(true, true);
        assertTrue(out.isEmpty());
        authed();
        out.clear();
        session.pushLampaState(false, true);
        JSONObject l = last();
        assertEquals("lampa_state", l.getString("t"));
        assertFalse(l.getBoolean("connected"));
        assertTrue(l.getBoolean("settings"));
    }
}
