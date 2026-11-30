package com.gathin.tvbridge;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Lampa on the continue-watching shelf: decides from two successive plugin states when to file a
 * snapshot, and builds the plugin command that plays an item. Plain Java so it can be unit tested.
 */
final class LampaShelf {

    private static final String PREFIX = "tmdb:";

    private LampaShelf() {
    }

    /**
     * The snapshot to file when the plugin state went from {@code before} to {@code after}, else null:
     * a pause files the new state; a new episode in the open player or a closed player files the old one.
     */
    static WatchItem snapshot(JSONObject before, JSONObject after, String pkg, long wallNow) {
        if (before == null || after == null || !before.optBoolean("active")) return null;
        if (!after.optBoolean("active")) return from(before, pkg, wallNow);
        if (!before.optString("title", "").equals(after.optString("title", ""))) return from(before, pkg, wallNow);
        boolean paused = !after.optBoolean("playing");
        boolean moved = before.optDouble("current", 0) != after.optDouble("current", 0);
        // Paused again with nothing new (the plugin repeats its state) is not worth a write.
        if (paused && (before.optBoolean("playing") || moved)) return from(after, pkg, wallNow);
        return null;
    }

    /** The plugin command that plays a shelf item's title; null when the item has no TMDB id. */
    static JSONObject watchCommand(String mediaId) {
        if (mediaId == null || !mediaId.startsWith(PREFIX)) return null;
        String[] p = mediaId.substring(PREFIX.length()).split(":", -1);
        if (p.length != 2 || p[0].isEmpty() || !p[1].matches("[0-9]+")) return null;
        try {
            return new JSONObject().put("cmd", "watch").put("card", Long.parseLong(p[1])).put("type", p[0]);
        } catch (JSONException e) {
            return null;
        }
    }

    /** The id prefix of a Lampa shelf item that {@code watch} can resume. */
    static String idPrefix() {
        return PREFIX;
    }

    /**
     * A snapshot without a TMDB card id is not filed: {@code watch} cannot resume it, and the item
     * keyed by title would sit next to the TMDB one for the same title.
     */
    private static WatchItem from(JSONObject state, String pkg, long wallNow) {
        NowState now = LampaNow.from(state, true, pkg, null, 0, 0);
        if (now == null) return null;
        JSONObject cardId = state.optJSONObject("card");
        if (cardId == null || cardId.optString("id", "").isEmpty() || cardId.optString("type", "").isEmpty()) return null;
        WatchItem w = new WatchItem();
        w.pkg = pkg;
        w.title = now.title;
        w.subtitle = now.subtitle;
        w.positionMs = now.posMs;
        w.durationMs = now.durMs;
        w.updatedAt = wallNow;
        JSONObject card = state.optJSONObject("card");
        if (card != null) {
            String id = card.optString("id", ""), type = card.optString("type", "");
            if (!id.isEmpty() && !type.isEmpty()) w.mediaId = PREFIX + type + ":" + id;
            String poster = card.optString("poster", "");
            if (!poster.isEmpty() && !"null".equals(poster)) w.artUrl = poster;
            w.keepWhenFinished = "tv".equals(type);
        }
        return w;
    }
}
