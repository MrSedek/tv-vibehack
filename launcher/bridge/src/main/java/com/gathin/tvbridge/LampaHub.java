package com.gathin.tvbridge;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * The lampa-remote protocol's state (lampa-remote/README.md): what the Lampa plugin last reported
 * and the commands waiting for it. The plugin posts its state and long-polls for commands; anything
 * on the stick (the media session, see {@link LampaMirror}) reads the state and queues commands.
 * Same behaviour as lampa-remote/server.py's Hub. Plain Java so it can be unit tested.
 */
final class LampaHub {

    interface Listener {
        /** The plugin reported a new state; called on the server's thread. */
        void onLampaChanged();
    }

    /** The plugin counts as connected this long after its last poll ended. */
    static final long CONNECTED_GRACE_MS = 10_000;
    static final long MAX_POLL_MS = 30_000;
    static final List<String> COMMANDS = Collections.unmodifiableList(Arrays.asList(
            "play", "pause", "playpause", "seek", "rewind", "next", "prev", "close"));

    private final LongSupplier clock;
    private final ArrayDeque<JSONObject> commands = new ArrayDeque<>();
    private JSONObject state = idle();
    /** Clock time of the last report, or -1. */
    private long stateAt = -1;
    private int pollers;
    private long lastPollEnd = -1;
    private volatile Listener listener;

    /** {@code clock}: monotonic milliseconds. */
    LampaHub(LongSupplier clock) {
        this.clock = clock;
    }

    LampaHub() {
        this(() -> System.nanoTime() / 1_000_000);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setState(JSONObject s) {
        synchronized (this) {
            state = s;
            stateAt = clock.getAsLong();
        }
        Listener l = listener;
        if (l != null) l.onLampaChanged();
    }

    /** A copy of the last reported state. */
    synchronized JSONObject state() {
        return copy(state);
    }

    /** The plugin is waiting for commands now, or was a moment ago. */
    synchronized boolean connected() {
        return pollers > 0 || (lastPollEnd >= 0 && clock.getAsLong() - lastPollEnd < CONNECTED_GRACE_MS);
    }

    /** What GET /now returns: the state plus tv_connected and updated_ago (seconds, or null). */
    synchronized JSONObject now() {
        JSONObject out = copy(state);
        try {
            out.put("tv_connected", connected());
            out.put("updated_ago", stateAt < 0 ? JSONObject.NULL : Math.round((clock.getAsLong() - stateAt) / 100.0) / 10.0);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    void push(JSONObject command) {
        synchronized (this) {
            commands.add(command);
            notifyAll();
        }
    }

    /** Waits up to {@code timeoutMs} for commands and hands them all over (each one once). */
    List<JSONObject> take(long timeoutMs) throws InterruptedException {
        long wait = Math.max(0, Math.min(timeoutMs, MAX_POLL_MS));
        synchronized (this) {
            pollers++;
            try {
                long deadline = System.nanoTime() / 1_000_000 + wait;
                while (commands.isEmpty()) {
                    long left = deadline - System.nanoTime() / 1_000_000;
                    if (left <= 0) break;
                    wait(left);
                }
                List<JSONObject> out = new ArrayList<>(commands);
                commands.clear();
                return out;
            } finally {
                pollers--;
                lastPollEnd = clock.getAsLong();
            }
        }
    }

    /**
     * A validated command from the fields of a POST /cmd: {"cmd": "seek", "value": 90}. Throws
     * IllegalArgumentException with a message for the client otherwise.
     */
    static JSONObject parseCommand(JSONObject data) {
        String cmd = data.optString("cmd", null);
        if (cmd == null || !COMMANDS.contains(cmd)) {
            throw new IllegalArgumentException("unknown cmd " + cmd + ", expected one of: " + String.join(", ", COMMANDS));
        }
        JSONObject out = new JSONObject();
        try {
            out.put("cmd", cmd);
            if (!"seek".equals(cmd) && !"rewind".equals(cmd)) return out;
            double value;
            try {
                value = Double.parseDouble(String.valueOf(data.opt("value")));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(cmd + " needs a numeric value (seconds)");
            }
            if (Double.isNaN(value) || Double.isInfinite(value)) throw new IllegalArgumentException(cmd + " needs a finite value");
            if ("seek".equals(cmd) && value < 0) throw new IllegalArgumentException("seek value must be >= 0 seconds");
            if ("rewind".equals(cmd) && value == 0) {
                throw new IllegalArgumentException("rewind value must be non-zero seconds (negative = back)");
            }
            out.put("value", value);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    private static JSONObject idle() {
        try {
            return new JSONObject().put("active", false);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JSONObject copy(JSONObject o) {
        try {
            return new JSONObject(o.toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
