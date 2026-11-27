package com.gathin.tvbridge;

import java.util.List;
import java.util.function.Consumer;

/**
 * The protocol of one phone connection: hello, pairing, then commands and pushed updates. Knows
 * nothing about sockets; the server feeds it lines and sends what it writes to {@code out}.
 */
final class PhoneSession {

    /** What the session needs from the TV side. */
    interface Host {
        NowState now();

        long elapsedNow();

        List<Wire.ShelfItem> shelf();

        List<Wire.AppItem> apps();

        /** JPEG bytes, or null for an id the cache no longer has. */
        byte[] art(String id);

        /** Sends a transport command to the shown session; false when there is none. */
        boolean control(String action, long ms);

        /** Whether the TV is on, as far as the bridge knows. */
        boolean tvOn();

        /** Asks the Lampa plugin and waits for its answer (up to a few seconds). */
        LampaHub.Answer lampa(org.json.JSONObject command);

        /** Whether the Lampa plugin is polling. */
        boolean lampaConnected();

        /** Whether the Lampa plugin has its settings screen open. */
        boolean lampaSettings();

        /** A phone turned the TV on (or says it is off). */
        void tvOn(boolean on);
    }

    private final PhoneRegistry registry;
    private final Host host;
    private final Consumer<String> out;
    private final Runnable close;
    // Volatile so pushes from the main thread never wait on the lock a slow request holds.
    private volatile String id;
    private String name;
    private volatile boolean authed;
    private volatile boolean closed;

    PhoneSession(PhoneRegistry registry, Host host, Consumer<String> out, Runnable close) {
        this.registry = registry;
        this.host = host;
        this.out = out;
        this.close = close;
    }

    synchronized void onLine(String line) {
        if (closed) return;
        Wire.Incoming m;
        try {
            m = Wire.parse(line);
        } catch (Wire.BadRequest e) {
            out.accept(Wire.err("bad_request"));
            return;
        }
        switch (m.type) {
            case "ping":
                out.accept(Wire.pong());
                break;
            case "hello":
                hello(m);
                break;
            default:
                if (!authed) {
                    refuse();
                } else if ("ctl".equals(m.type)) {
                    out.accept(host.control(m.action, m.ms) ? now(host.now()) : Wire.err("no_session"));
                } else if ("tv".equals(m.type)) {
                    host.tvOn(m.on);
                } else if ("lampa".equals(m.type)) {
                    lampa(m);
                } else {
                    get(m);
                }
        }
    }

    /** The trampoline delivered this session's nonce: the phone proved it can drive the TV. */
    synchronized void completePairing() {
        if (closed || authed || id == null) return;
        out.accept(Wire.paired(registry.issueToken(id, name)));
        welcome();
        authed = true;
    }

    void markClosed() {
        closed = true;
    }

    boolean isAuthed() {
        return authed;
    }

    String phoneId() {
        return id;
    }

    /** Not synchronized: a request still being answered must not hold up pushes to this phone. */
    void pushNow(NowState s) {
        if (authed && !closed) out.accept(now(s));
    }

    void pushShelf(List<Wire.ShelfItem> items) {
        if (authed && !closed) out.accept(Wire.shelf(items));
    }

    void pushTv(boolean on) {
        if (authed && !closed) out.accept(Wire.tv(on));
    }

    void pushLampaState(boolean connected, boolean settings) {
        if (authed && !closed) out.accept(Wire.lampaState(connected, settings));
    }

    private void lampa(Wire.Incoming m) {
        LampaHub.Answer a = host.lampa(Wire.lampaCommand(m));
        switch (a.outcome) {
            case OK:
                out.accept(Wire.lampa(a.result));
                break;
            case OFFLINE:
                out.accept(Wire.err("lampa_offline"));
                break;
            default:
                out.accept(Wire.err("lampa_timeout"));
        }
    }

    private void hello(Wire.Incoming m) {
        // One hello per connection: a second one would mint another nonce.
        if (authed || id != null) {
            out.accept(Wire.err("bad_request"));
            return;
        }
        id = m.id;
        name = m.name;
        if (m.token == null) {
            out.accept(Wire.pair(registry.newNonce(this)));
        } else if (registry.check(id, m.token)) {
            welcome();
            authed = true;
        } else {
            refuse();
        }
    }

    private void get(Wire.Incoming m) {
        switch (m.what) {
            case "apps":
                out.accept(Wire.apps(host.apps()));
                break;
            case "shelf":
                out.accept(Wire.shelf(host.shelf()));
                break;
            default:
                byte[] jpeg = host.art(m.artId);
                out.accept(jpeg != null ? Wire.art(m.artId, jpeg) : Wire.err("bad_request"));
        }
    }

    private void welcome() {
        out.accept(Wire.welcome());
        out.accept(now(host.now()));
        out.accept(Wire.shelf(host.shelf()));
        out.accept(Wire.tv(host.tvOn()));
        out.accept(Wire.lampaState(host.lampaConnected(), host.lampaSettings()));
    }

    private void refuse() {
        out.accept(Wire.err("unauthorized"));
        close.run();
    }

    private String now(NowState s) {
        return Wire.now(s, host.elapsedNow());
    }
}
