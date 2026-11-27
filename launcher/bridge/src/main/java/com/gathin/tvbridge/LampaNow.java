package com.gathin.tvbridge;

import org.json.JSONObject;

import java.util.Objects;

/**
 * What the Lampa media session shows (see {@link LampaMirror}), made from the state the lampa-remote
 * plugin reports (lampa-remote/README.md, GET /now). Plain Java so it can be unit tested.
 */
final class LampaNow {

    /** A reported position further than this from where the session's clock has it is a seek. */
    static final long DRIFT_MS = 1_500;

    static final LampaNow NONE = new LampaNow(false, false, false, null, null, null, 0, 0, false, false);

    /** The player is open and the plugin is connected. */
    final boolean active;
    final boolean playing;
    /** Open but nothing to show yet: no duration and not running. */
    final boolean loading;
    /** The film or series, e.g. "Ганнибал". */
    final String title;
    /** The episode, e.g. "Сезон 1 · Серия 2", or null for a film. */
    final String subtitle;
    /** Stable id for this film or episode, or null when Lampa gave no card. */
    final String mediaId;
    final long positionMs;
    final long durationMs;
    final boolean canNext;
    final boolean canPrev;

    LampaNow(boolean active, boolean playing, boolean loading, String title, String subtitle, String mediaId,
             long positionMs, long durationMs, boolean canNext, boolean canPrev) {
        this.active = active;
        this.playing = playing;
        this.loading = loading;
        this.title = title;
        this.subtitle = subtitle;
        this.mediaId = mediaId;
        this.positionMs = positionMs;
        this.durationMs = durationMs;
        this.canNext = canNext;
        this.canPrev = canPrev;
    }

    static LampaNow from(JSONObject s, boolean connected) {
        if (s == null || !connected || !s.optBoolean("active")) return NONE;
        JSONObject card = s.optJSONObject("card");
        String cardTitle = card != null ? emptyToNull(card.optString("title", null)) : null;
        String playerTitle = emptyToNull(s.optString("title", null));
        Integer season = intOrNull(s, "season"), episode = intOrNull(s, "episode");

        String title = cardTitle != null ? cardTitle : firstNonNull(emptyToNull(s.optString("display", null)), playerTitle, "Lampa");
        String subtitle = null;
        if (season != null && episode != null) subtitle = "Сезон " + season + " · Серия " + episode;
        else if (episode != null) subtitle = "Серия " + episode;
        else if (playerTitle != null && !playerTitle.equals(title)) subtitle = playerTitle;

        String mediaId = null;
        if (card != null && card.has("id") && !card.isNull("id")) {
            mediaId = "lampa:" + card.opt("id");
            if (season != null) mediaId += ":s" + season;
            if (episode != null) mediaId += ":e" + episode;
        }

        long dur = seconds(s.optDouble("duration", 0));
        long pos = seconds(s.optDouble("current", 0));
        boolean playing = s.optBoolean("playing");
        int episodes = s.optInt("episodes", 0);
        Integer index = intOrNull(s, "episode_index");
        boolean list = episodes > 1;
        boolean next = list && (index == null || index < episodes - 1);
        boolean prev = list && (index == null || index > 0);
        return new LampaNow(true, playing, !playing && dur == 0, title, subtitle, mediaId,
                dur > 0 ? Math.min(pos, dur) : pos, dur, next, prev);
    }

    /** Where this state has the video at {@code nowMs}, published at {@code publishedAtMs}. */
    long positionAt(long publishedAtMs, long nowMs) {
        long pos = positionMs + (playing ? Math.max(0, nowMs - publishedAtMs) : 0);
        return durationMs > 0 ? Math.min(pos, durationMs) : pos;
    }

    /** Title, episode, id and length are unchanged: the metadata can stay. */
    boolean sameMetadata(LampaNow o) {
        return o != null && Objects.equals(title, o.title) && Objects.equals(subtitle, o.subtitle)
                && Objects.equals(mediaId, o.mediaId) && durationMs == o.durationMs;
    }

    /**
     * Whether the playback state needs publishing again: a different state or set of actions, or a
     * position that has left the published state's clock (a seek, a stall).
     */
    static boolean needsPlayback(LampaNow published, long publishedAtMs, LampaNow next, long nowMs) {
        if (published == null || !published.active) return true;
        if (published.playing != next.playing || published.loading != next.loading
                || published.canNext != next.canNext || published.canPrev != next.canPrev) {
            return true;
        }
        return Math.abs(published.positionAt(publishedAtMs, nowMs) - next.positionMs) > DRIFT_MS;
    }

    private static long seconds(double s) {
        return Double.isNaN(s) || Double.isInfinite(s) || s < 0 ? 0 : Math.round(s * 1000);
    }

    private static Integer intOrNull(JSONObject o, String key) {
        if (!o.has(key) || o.isNull(key)) return null;
        Object v = o.opt(key);
        return v instanceof Number ? ((Number) v).intValue() : null;
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() || "null".equals(s) ? null : s;
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T v : values) if (v != null) return v;
        return null;
    }
}
