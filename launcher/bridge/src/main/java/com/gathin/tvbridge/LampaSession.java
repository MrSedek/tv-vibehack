package com.gathin.tvbridge;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONObject;

import java.util.List;
import java.util.Objects;

/**
 * Lampa plays in a WebView and tells Android nothing, so this media session tells it instead: the system's
 * media panels see the {@link NowState} that {@link NowSource} shows the phone for Lampa, and their controls
 * become plugin commands ({@link LampaNow#command}). It is active only while Lampa's player is open, the
 * plugin is connected and Lampa is in front ({@link FrontApp}); a paused Lampa in the background would
 * otherwise take Play/Pause from the app in front. Media buttons are left alone: Lampa in front gets them
 * itself (stick spike: no media button session while Lampa plays, MEDIA_PLAY_PAUSE goes to its window), so
 * acting on them here as well would pause twice. Runs on the service's handler.
 */
final class LampaSession {

    /** While Lampa's player is open, look again this often: the app in front changes without a word. */
    static final long CHECK_MS = 5_000;
    /** Fast forward and rewind, from panels that use them rather than seeking. */
    static final long STEP_MS = 10_000;
    /** A position further than this from where the published state's clock has it is published again. */
    static final long DRIFT_MS = 1_500;

    private final Context ctx;
    private final Handler handler;
    private final LampaHub hub;
    private final String lampaPkg;
    private final FrontApp frontApp;
    private final Runnable sync = this::sync;
    private MediaSession session;
    /** What the session shows; null while it is off. */
    private NowState metadataShown, playbackShown;

    LampaSession(Context ctx, Handler handler, LampaHub hub, String lampaPkg) {
        this.ctx = ctx;
        this.handler = handler;
        this.hub = hub;
        this.lampaPkg = lampaPkg;
        this.frontApp = new FrontApp(ctx);
    }

    void start() {
        session = new MediaSession(ctx, "lampa-remote");
        PackageManager pm = ctx.getPackageManager();
        Intent open = pm.getLeanbackLaunchIntentForPackage(lampaPkg);
        if (open == null) open = pm.getLaunchIntentForPackage(lampaPkg);
        if (open != null) {
            session.setSessionActivity(PendingIntent.getActivity(ctx, 0, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        }
        session.setCallback(new MediaSession.Callback() {
            @Override
            public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
                return true; // taken and dropped: Lampa in front has the key already
            }

            @Override
            public void onPlay() {
                send("play", 0);
            }

            @Override
            public void onPause() {
                send("pause", 0);
            }

            @Override
            public void onSeekTo(long pos) {
                send("seek", Math.max(0, pos));
            }

            @Override
            public void onFastForward() {
                send("skip", STEP_MS);
            }

            @Override
            public void onRewind() {
                send("skip", -STEP_MS);
            }

            @Override
            public void onSkipToNext() {
                send("next", 0);
            }

            @Override
            public void onSkipToPrevious() {
                send("prev", 0);
            }

            @Override
            public void onStop() {
                send("close", 0);
            }
        }, handler);
        handler.post(sync);
    }

    void stop() {
        handler.removeCallbacks(sync);
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        metadataShown = playbackShown = null;
    }

    /**
     * The plugin reported or went quiet; any thread. Call it after {@link NowSource#lampaChanged()}: both
     * post to the handler, so the session reads the state NowSource has just made.
     */
    void lampaChanged() {
        handler.removeCallbacks(sync);
        handler.post(sync);
    }

    /** Whether the session is shown: Lampa's player is open with the plugin connected, and Lampa is in front. */
    static boolean shows(NowState lampa, String front, String lampaPkg) {
        return lampa != null && lampaPkg.equals(front);
    }

    /** Title, episode, length and poster are unchanged: the metadata can stay. */
    static boolean sameMetadata(NowState shown, NowState next) {
        return shown != null && Objects.equals(shown.title, next.title) && Objects.equals(shown.subtitle, next.subtitle)
                && shown.durMs == next.durMs && Objects.equals(shown.art, next.art);
    }

    /**
     * Whether the playback state needs publishing again: another state or set of actions, or a position
     * that has left the published state's clock (a seek, a stall).
     */
    static boolean needsPlayback(NowState shown, NowState next, long nowElapsed) {
        if (shown == null || !shown.state.equals(next.state) || !shown.can.equals(next.can)) return true;
        return Math.abs(shown.positionAt(nowElapsed) - next.positionAt(nowElapsed)) > DRIFT_MS;
    }

    static int stateOf(String state) {
        switch (state) {
            case "playing":
                return PlaybackState.STATE_PLAYING;
            case "buffering":
                return PlaybackState.STATE_BUFFERING;
            default:
                return PlaybackState.STATE_PAUSED;
        }
    }

    /** Play, pause, seek, ±10 s and close always; next and previous episode when the player has them. */
    static long actionsOf(List<String> can) {
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND
                | PlaybackState.ACTION_STOP;
        if (can.contains("next")) actions |= PlaybackState.ACTION_SKIP_TO_NEXT;
        if (can.contains("prev")) actions |= PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        return actions;
    }

    /** A control from a media panel; dropped while the session is off. */
    private void send(String action, long ms) {
        if (playbackShown == null) return;
        JSONObject command = LampaNow.command(action, ms);
        if (command != null) hub.enqueue(command);
    }

    private void sync() {
        handler.removeCallbacks(sync);
        if (session == null) return;
        NowSource source = MediaWatchService.nowSource();
        NowState lampa = source != null ? source.lampaNow() : null;
        // Usage stats are read only while the player is open.
        String front = lampa != null ? frontApp.look() : null;
        if (!shows(lampa, front, lampaPkg)) {
            off();
            if (lampa != null) handler.postDelayed(sync, CHECK_MS);
            return;
        }
        if (!sameMetadata(metadataShown, lampa)) {
            session.setMetadata(metadataOf(lampa, posterOf(lampa, source.art())));
            metadataShown = lampa;
        }
        if (needsPlayback(playbackShown, lampa, SystemClock.elapsedRealtime())) {
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(actionsOf(lampa.can))
                    .setState(stateOf(lampa.state), lampa.posMs, lampa.speed, lampa.posUpdatedAt)
                    .build());
            playbackShown = lampa;
        }
        if (!session.isActive()) session.setActive(true);
        handler.postDelayed(sync, CHECK_MS);
    }

    private void off() {
        if (playbackShown != null || session.isActive()) {
            session.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_NONE, 0, 0f).build());
            session.setMetadata(null);
            session.setActive(false);
        }
        metadataShown = playbackShown = null;
    }

    private static MediaMetadata metadataOf(NowState lampa, Bitmap poster) {
        String title = lampa.title != null ? lampa.title : lampa.label;
        MediaMetadata.Builder md = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, lampa.durMs);
        if (lampa.subtitle != null) {
            md.putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, lampa.subtitle);
            md.putString(MediaMetadata.METADATA_KEY_ARTIST, lampa.subtitle);
        }
        if (poster != null) md.putBitmap(MediaMetadata.METADATA_KEY_ART, poster);
        return md.build();
    }

    /** The poster, when the state has one and it is still in the bridge's cache; null otherwise. */
    private static Bitmap posterOf(NowState lampa, ArtCache art) {
        byte[] jpeg = lampa.art != null ? art.get(lampa.art) : null;
        return jpeg != null ? BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length) : null;
    }
}
