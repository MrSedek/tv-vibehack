package com.gathin.tvbridge;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Lampa as a "now playing" source: turns the plugin's last state into a {@link NowState} and the
 * phone's transport actions into plugin commands. Plain Java so it can be unit tested.
 */
final class LampaNow {

    private LampaNow() {
    }

    /**
     * What the phone shows for Lampa; null when the plugin is not connected or no player is open.
     * {@code receivedAtElapsed} is when the position was reported, {@code stateChangedAt} when
     * playing last flipped (both elapsedRealtime ms).
     */
    static NowState from(JSONObject state, boolean connected, String pkg, String artId,
                         long receivedAtElapsed, long stateChangedAt) {
        if (state == null || !connected || !state.optBoolean("active")) return null;
        boolean playing = state.optBoolean("playing");
        String player = text(state, "title");
        JSONObject card = state.optJSONObject("card");
        String cardTitle = card != null ? text(card, "title") : null;
        String title, subtitle = null;
        if (cardTitle != null) {
            title = cardTitle;
            if (player != null && !player.equals(cardTitle)) subtitle = player;
        } else {
            title = player;
        }
        List<String> can = new ArrayList<>();
        can.add("pause");
        can.add("seek");
        can.add("skip");
        if (state.optInt("episodes") > 1) {
            can.add("next");
            can.add("prev");
        }
        return new NowState(playing ? "playing" : "paused", pkg, "Lampa", title, subtitle,
                Math.round(state.optDouble("current", 0) * 1000), Math.round(state.optDouble("duration", 0) * 1000),
                playing ? 1f : 0f, receivedAtElapsed, artId, can, stateChangedAt, false);
    }

    /** The plugin command for a transport action of the phone; null when there is none. */
    static JSONObject command(String action, long ms) {
        try {
            switch (action) {
                case "play":
                case "pause":
                case "next":
                case "prev":
                case "close":
                    return new JSONObject().put("cmd", action);
                case "toggle":
                    return new JSONObject().put("cmd", "playpause");
                case "seek":
                    return new JSONObject().put("cmd", "seek").put("value", ms / 1000.0);
                case "skip":
                    return new JSONObject().put("cmd", "rewind").put("value", ms / 1000.0);
                default:
                    return null;
            }
        } catch (JSONException e) {
            return null;
        }
    }

    private static String text(JSONObject o, String key) {
        String v = o.optString(key, "");
        return v.isEmpty() || "null".equals(v) ? null : v;
    }
}
