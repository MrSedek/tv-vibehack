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
    }

    private final PhoneRegistry registry;
    private final Host host;
    private final Consumer<String> out;
    private final Runnable close;
    private String id;
    private String name;
    private boolean authed;
    private boolean closed;

    PhoneSession(PhoneRegistry registry, Host host, Consumer<String> out, Runnable close) {
        this.registry = registry;
        this.host = host;
        this.out = out;
        this.close = close;
    }

    synchronized void onLine(String line) {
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
                } else {
                    get(m);
                }
        }
    }

    /** The trampoline delivered this session's nonce: the phone proved it can drive the TV. */
    synchronized void completePairing() {
        if (closed || authed || id == null) return;
        out.accept(Wire.paired(registry.issueToken(id, name)));
        authed = true;
        welcome();
    }

    synchronized void markClosed() {
        closed = true;
    }

    synchronized boolean isAuthed() {
        return authed;
    }

    synchronized String phoneId() {
        return id;
    }

    synchronized void pushNow(NowState s) {
        if (authed && !closed) out.accept(now(s));
    }

    synchronized void pushShelf(List<Wire.ShelfItem> items) {
        if (authed && !closed) out.accept(Wire.shelf(items));
    }

    private void hello(Wire.Incoming m) {
        if (authed) {
            out.accept(Wire.err("bad_request"));
            return;
        }
        id = m.id;
        name = m.name;
        if (m.token == null) {
            out.accept(Wire.pair(registry.newNonce(this)));
        } else if (registry.check(id, m.token)) {
            authed = true;
            welcome();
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
    }

    private void refuse() {
        out.accept(Wire.err("unauthorized"));
        close.run();
    }

    private String now(NowState s) {
        return Wire.now(s, host.elapsedNow());
    }
}
