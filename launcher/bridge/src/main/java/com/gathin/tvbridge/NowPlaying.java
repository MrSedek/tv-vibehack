package com.gathin.tvbridge;

import java.util.List;

/** Which session the phone shows, and when a change is worth sending. */
final class NowPlaying {

    /** At most four "now" messages a second. */
    static final long MIN_INTERVAL_MS = 250;
    /** The phone runs the clock itself; only a jump bigger than this is news. */
    static final long DRIFT_MS = 2_000;

    private NowPlaying() {
    }

    /** The newest playing session, else the newest paused or buffering one, else idle. */
    static NowState choose(List<NowState> sessions) {
        NowState playing = null, other = null;
        for (NowState s : sessions) {
            if ("playing".equals(s.state)) {
                if (playing == null || s.stateChangedAt > playing.stateChangedAt) playing = s;
            } else if ("paused".equals(s.state) || "buffering".equals(s.state)) {
                if (other == null || s.stateChangedAt > other.stateChangedAt) other = s;
            }
        }
        if (playing != null) return playing;
        return other != null ? other : NowState.IDLE;
    }

    static boolean needsSend(NowState lastSent, NowState next, long nowElapsed) {
        if (lastSent == null || !lastSent.sameExceptPosition(next)) return true;
        return Math.abs(lastSent.positionAt(nowElapsed) - next.positionAt(nowElapsed)) > DRIFT_MS;
    }

    static long delayBeforeSend(long lastSentAt, long nowElapsed) {
        return Math.max(0, lastSentAt + MIN_INTERVAL_MS - nowElapsed);
    }
}
