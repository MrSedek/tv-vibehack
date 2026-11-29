package com.gathin.tvbridge;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Players that tell Android nothing about what they play (no media session) but take media keys, like
 * HDrezka; res/values/config.xml lists them as key_players. What one does is read from the app in front
 * (usage stats, see {@link FrontApp}) and from whether a media player is playing (AudioManager's playback
 * configurations, which an app gets only for the started ones; isMusicActive trails a pause by up to
 * three seconds): playing while one plays with it
 * in front, paused once it has played there. There is no title or position. The phone drives it with media keys through the TV's Remote
 * service, since the bridge has no way to press them.
 */
final class KeyPlayers {

    private static final String TAG = "TvBridge";
    /** How often the app in front is looked at while a key player is shown: leaving it paused makes no sound to tell. */
    private static final long POLL_MS = 3_000;

    private final Handler handler;
    private final Set<String> apps;
    private final Runnable changed;
    private final AudioManager audio;
    private final FrontApp frontApp;
    private final Runnable check = this::check;
    private final AudioManager.AudioPlaybackCallback playback = new AudioManager.AudioPlaybackCallback() {
        @Override
        public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
            handler.removeCallbacks(check);
            handler.post(check);
        }
    };
    // Touched on the handler only.
    /** The app in front at the last look. */
    private String front;
    /** The key player in front has played since it came there. */
    private boolean played;
    // Read from the server's threads too.
    private volatile String state;
    private volatile String app;
    private volatile long stateChangedAt;

    /** {@code changed} runs on {@code handler} whenever {@link #state()} or {@link #app()} changes. */
    KeyPlayers(Context ctx, Handler handler, Set<String> apps, Runnable changed) {
        this.handler = handler;
        this.apps = apps;
        this.changed = changed;
        this.audio = ctx.getSystemService(AudioManager.class);
        this.frontApp = new FrontApp(ctx);
    }

    void start() {
        audio.registerAudioPlaybackCallback(playback, handler);
        handler.post(check);
    }

    void stop() {
        audio.unregisterAudioPlaybackCallback(playback);
        handler.removeCallbacks(check);
        state = null;
        app = null;
    }

    /**
     * What a player in front shows: "playing" while music plays, "paused" once it has played
     * ({@code played}) and the music stopped, else null; null too when no key player is in front.
     */
    static String stateOf(boolean keyPlayerInFront, boolean music, boolean played) {
        if (!keyPlayerInFront) return null;
        if (music) return "playing";
        return played ? "paused" : null;
    }

    /** "playing", "paused", or null while no key player is shown. */
    String state() {
        return state;
    }

    /** The key player shown, or null. */
    String app() {
        return app;
    }

    long stateChangedAt() {
        return stateChangedAt;
    }

    private void check() {
        String before = front;
        String now = frontApp.look();
        front = now;
        if (!Objects.equals(now, before)) played = false;
        boolean inFront = now != null && apps.contains(now);
        boolean music = mediaPlaying(audio.getActivePlaybackConfigurations());
        if (inFront && music) played = true;
        String s = stateOf(inFront, music, played);
        String a = s != null ? now : null;
        if (!Objects.equals(s, state) || !Objects.equals(a, app)) {
            state = s;
            app = a;
            stateChangedAt = SystemClock.elapsedRealtime();
            Log.i(TAG, "key player " + now + " " + s);
            changed.run();
        }
        handler.removeCallbacks(check);
        if (s != null) handler.postDelayed(check, POLL_MS);
    }

    /** Whether one of {@code started} (the players an app is told about are the started ones) plays media. */
    private static boolean mediaPlaying(List<AudioPlaybackConfiguration> started) {
        for (AudioPlaybackConfiguration c : started) {
            if (c.getAudioAttributes().getUsage() == AudioAttributes.USAGE_MEDIA) return true;
        }
        return false;
    }
}
