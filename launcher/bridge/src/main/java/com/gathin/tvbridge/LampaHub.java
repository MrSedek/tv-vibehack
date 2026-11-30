package com.gathin.tvbridge;

import org.json.JSONException;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

/**
 * What the Lampa plugin and the bridge share: the plugin's last reported state, the commands waiting
 * for it to poll, and commands that wait for its answer. Pure Java; one monitor guards all state.
 * Behaves like {@code Hub} in lampa-remote/server.py.
 */
final class LampaHub {

    /** Milliseconds since some fixed point; a fake in tests. Used for expiry and "connected", not for waits. */
    interface Clock {
        long elapsedMs();
    }

    enum Outcome { OK, OFFLINE, TIMEOUT }

    static final class Answer {
        final Outcome outcome;
        /** The plugin's answer without its "id"; null unless {@link #outcome} is OK. */
        final JSONObject result;

        Answer(Outcome outcome, JSONObject result) {
            this.outcome = outcome;
            this.result = result;
        }
    }

    static final long ANSWER_WAIT_MS = 5_000;
    /** A "watch" resolves a card, picks a source and starts the player, so it gets longer. */
    static final long WATCH_WAIT_MS = 30_000;
    /** The plugin counts as connected this long after its last poll ended. */
    static final long CONNECTED_GRACE_MS = 10_000;
    /** A command without an answer id is dropped from the queue after this long. */
    static final long QUEUED_TTL_MS = 60_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final class Queued {
        final JSONObject command;
        final long at;

        Queued(JSONObject command, long at) {
            this.command = command;
            this.at = at;
        }
    }

    private final Clock clock;
    private final Runnable changed;
    private final long answerWaitMs;
    private final Object lock = new Object();

    private JSONObject state = new JSONObject();
    private final List<Queued> queue = new ArrayList<>();
    private int pollers;
    private long lastPollEnd = -1;
    private boolean reportedConnected;
    /** Ids of commands somebody waits for. */
    private final Set<String> waiting = new HashSet<>();
    private final Map<String, JSONObject> results = new HashMap<>();

    LampaHub(Clock clock, Runnable changed) {
        this(clock, changed, ANSWER_WAIT_MS);
    }

    LampaHub(Clock clock, Runnable changed, long answerWaitMs) {
        this.clock = clock;
        this.changed = changed;
        this.answerWaitMs = answerWaitMs;
        try {
            state.put("active", false);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    void putState(JSONObject newState) {
        synchronized (lock) {
            state = copy(newState);
        }
        changed.run();
    }

    JSONObject state() {
        synchronized (lock) {
            return copy(state);
        }
    }

    boolean connected() {
        synchronized (lock) {
            return connectedLocked();
        }
    }

    boolean settings() {
        synchronized (lock) {
            return state.optBoolean("settings");
        }
    }

    /** The plugin's long poll: waits up to {@code timeoutMs} for commands and takes all queued. */
    List<JSONObject> take(long timeoutMs) throws InterruptedException {
        boolean notify;
        synchronized (lock) {
            pollers++;
            notify = connectionChangedLocked();
        }
        if (notify) changed.run();
        List<JSONObject> out = new ArrayList<>();
        try {
            synchronized (lock) {
                long end = System.nanoTime() + timeoutMs * 1_000_000L;
                while (true) {
                    expireLocked();
                    if (!queue.isEmpty()) break;
                    long left = end - System.nanoTime();
                    if (left <= 0) break;
                    lock.wait(left / 1_000_000L, (int) (left % 1_000_000L));
                }
                for (Queued q : queue) out.add(q.command);
                queue.clear();
            }
        } finally {
            synchronized (lock) {
                pollers--;
                lastPollEnd = clock.elapsedMs();
                notify = connectionChangedLocked();
            }
            if (notify) changed.run();
        }
        return out;
    }

    /** Queues a command that needs no answer; it is dropped if the plugin does not poll within the TTL. */
    void enqueue(JSONObject command) {
        synchronized (lock) {
            queue.add(new Queued(copy(command), clock.elapsedMs()));
            lock.notifyAll();
        }
    }

    /** Sends a command stamped with an "id" and waits for the plugin's answer. */
    Answer ask(JSONObject command) throws InterruptedException {
        return ask(command, answerWaitMs);
    }

    /** As {@link #ask(JSONObject)}, waiting up to {@code waitMs} for the answer. */
    Answer ask(JSONObject command, long waitMs) throws InterruptedException {
        String id = newId();
        JSONObject stamped = copy(command);
        try {
            stamped.put("id", id);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        synchronized (lock) {
            if (!connectedLocked()) return new Answer(Outcome.OFFLINE, null);
            waiting.add(id);
            queue.add(new Queued(stamped, clock.elapsedMs()));
            lock.notifyAll();
            try {
                long end = System.nanoTime() + waitMs * 1_000_000L;
                while (!results.containsKey(id)) {
                    long left = end - System.nanoTime();
                    if (left <= 0) break;
                    lock.wait(left / 1_000_000L, (int) (left % 1_000_000L));
                }
                JSONObject result = results.remove(id);
                return result == null ? new Answer(Outcome.TIMEOUT, null) : new Answer(Outcome.OK, result);
            } finally {
                // On timeout or interrupt: forget the id and pull the command back if nobody took it yet.
                waiting.remove(id);
                results.remove(id);
                for (Iterator<Queued> it = queue.iterator(); it.hasNext(); ) {
                    if (id.equals(it.next().command.optString("id"))) {
                        it.remove();
                        break;
                    }
                }
            }
        }
    }

    /** The plugin's answer to a command with an id; answers nobody waits for are dropped. */
    void putResult(JSONObject result) {
        synchronized (lock) {
            Object id = result.opt("id");
            if (!(id instanceof String) || !waiting.contains(id)) return;
            JSONObject answer = copy(result);
            answer.remove("id");
            results.put((String) id, answer);
            lock.notifyAll();
        }
    }

    /** Re-evaluates "connected" (time passing is the only change nobody reports) and reports a change. */
    void tick() {
        boolean notify;
        synchronized (lock) {
            notify = connectionChangedLocked();
        }
        if (notify) changed.run();
    }

    private boolean connectedLocked() {
        return pollers > 0 || (lastPollEnd >= 0 && clock.elapsedMs() - lastPollEnd < CONNECTED_GRACE_MS);
    }

    private boolean connectionChangedLocked() {
        boolean now = connectedLocked();
        if (now == reportedConnected) return false;
        reportedConnected = now;
        return true;
    }

    /** Drops commands without an answer id that have waited longer than the TTL. */
    private void expireLocked() {
        long now = clock.elapsedMs();
        for (Iterator<Queued> it = queue.iterator(); it.hasNext(); ) {
            Queued q = it.next();
            if (!q.command.has("id") && now - q.at > QUEUED_TTL_MS) it.remove();
        }
    }

    private static String newId() {
        byte[] bytes = new byte[6];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(12);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private static JSONObject copy(JSONObject o) {
        try {
            return new JSONObject(o.toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
