package com.gathin.tvbridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * What one media session shows right now, as the phone sees it. Times are elapsedRealtime in ms.
 * Plain Java so the choice of session and the decision to resend can be unit tested.
 */
final class NowState {

    static final NowState IDLE = new NowState("idle", null, null, null, null, 0, 0, 0f, 0, null,
            Collections.emptyList(), 0);

    /** "playing", "paused", "buffering" or "idle". */
    final String state;
    final String app;
    final String label;
    final String title;
    final String subtitle;
    final long posMs;
    final long durMs;
    final float speed;
    /** When posMs was measured. */
    final long posUpdatedAt;
    /** Artwork id in the ArtCache, if any. */
    final String art;
    /** What the player accepts: a subset of "pause", "seek", "skip" (±10 s, no seek to a point), "next", "prev". */
    final List<String> can;
    /** When this session last changed state; the newest one wins. */
    final long stateChangedAt;
    /** A {@link KeyPlayers} player: the phone drives it with media keys rather than through the bridge. */
    final boolean keys;

    NowState(String state, String app, String label, String title, String subtitle, long posMs, long durMs,
             float speed, long posUpdatedAt, String art, List<String> can, long stateChangedAt) {
        this(state, app, label, title, subtitle, posMs, durMs, speed, posUpdatedAt, art, can, stateChangedAt, false);
    }

    NowState(String state, String app, String label, String title, String subtitle, long posMs, long durMs,
             float speed, long posUpdatedAt, String art, List<String> can, long stateChangedAt, boolean keys) {
        this.state = state;
        this.app = app;
        this.label = label;
        this.title = title;
        this.subtitle = subtitle;
        this.posMs = posMs;
        this.durMs = durMs;
        this.speed = speed;
        this.posUpdatedAt = posUpdatedAt;
        this.art = art;
        this.can = Collections.unmodifiableList(new ArrayList<>(can));
        this.stateChangedAt = stateChangedAt;
        this.keys = keys;
    }

    boolean isIdle() {
        return "idle".equals(state);
    }

    /** Where the player is at {@code nowElapsed}: runs on while playing, stops at the end when known. */
    long positionAt(long nowElapsed) {
        if (!"playing".equals(state)) return posMs;
        long pos = posMs + (long) (speed * (nowElapsed - posUpdatedAt));
        if (durMs > 0) pos = Math.min(pos, durMs);
        return Math.max(0, pos);
    }

    /** Everything the phone shows is the same, apart from where the position is. */
    boolean sameExceptPosition(NowState o) {
        return o != null && state.equals(o.state) && Objects.equals(app, o.app) && Objects.equals(label, o.label)
                && Objects.equals(title, o.title) && Objects.equals(subtitle, o.subtitle) && durMs == o.durMs
                && speed == o.speed && Objects.equals(art, o.art) && can.equals(o.can) && keys == o.keys;
    }
}
