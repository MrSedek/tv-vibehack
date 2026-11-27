package com.gathin.tvbridge;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Lampa plays in a WebView and tells Android nothing, so this media session tells it instead, from
 * what the lampa-remote plugin reports ({@link LampaHub}). Everything that follows media sessions
 * then sees Lampa: the phone companion (through {@link NowSource}, which reports this session as
 * the Lampa app, see {@link #EXTRA_APP}), the Google TV app's remote, the system. Its transport
 * controls become lampa-remote commands, which the plugin picks up and runs in Lampa's player.
 * Runs on the service's handler.
 */
final class LampaMirror implements LampaHub.Listener {

    /** Session extra naming the app the session stands for; {@link NowSource} shows that app. */
    static final String EXTRA_APP = "com.gathin.tvbridge.APP";
    /** While shown, look again this often: the plugin going quiet (Lampa closed) ends the session. */
    private static final long CHECK_MS = 5_000;
    /** Fast forward and rewind from controllers that use them rather than seeking. */
    private static final double STEP_S = 10;

    private final Context ctx;
    private final Handler handler;
    private final LampaHub hub;
    private final String app;
    private final Runnable sync = this::sync;
    private MediaSession session;
    private LampaNow metadataShown;
    private LampaNow playbackShown;
    private long playbackShownAt;

    LampaMirror(Context ctx, Handler handler, LampaHub hub, String app) {
        this.ctx = ctx;
        this.handler = handler;
        this.hub = hub;
        this.app = app;
    }

    void start() {
        session = new MediaSession(ctx, "lampa-remote");
        Bundle extras = new Bundle();
        extras.putString(EXTRA_APP, app);
        session.setExtras(extras);
        PackageManager pm = ctx.getPackageManager();
        Intent open = pm.getLeanbackLaunchIntentForPackage(app);
        if (open == null) open = pm.getLaunchIntentForPackage(app);
        if (open != null) {
            session.setSessionActivity(PendingIntent.getActivity(ctx, 0, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        }
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                command("play", null);
            }

            @Override
            public void onPause() {
                command("pause", null);
            }

            @Override
            public void onSeekTo(long pos) {
                command("seek", Math.max(0, pos) / 1000.0);
            }

            @Override
            public void onFastForward() {
                command("rewind", STEP_S);
            }

            @Override
            public void onRewind() {
                command("rewind", -STEP_S);
            }

            @Override
            public void onSkipToNext() {
                command("next", null);
            }

            @Override
            public void onSkipToPrevious() {
                command("prev", null);
            }

            @Override
            public void onStop() {
                command("close", null);
            }
        }, handler);
        hub.setListener(this);
        handler.post(sync);
    }

    void stop() {
        hub.setListener(null);
        handler.removeCallbacks(sync);
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        metadataShown = playbackShown = null;
    }

    @Override
    public void onLampaChanged() {
        handler.removeCallbacks(sync);
        handler.post(sync);
    }

    private void command(String cmd, Double value) {
        JSONObject c = new JSONObject();
        try {
            c.put("cmd", cmd);
            if (value != null) c.put("value", value);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        hub.push(c);
    }

    private void sync() {
        handler.removeCallbacks(sync);
        if (session == null) return;
        LampaNow next = LampaNow.from(hub.state(), hub.connected());
        if (!next.active) {
            if (session.isActive() || playbackShown != null) {
                session.setPlaybackState(new PlaybackState.Builder()
                        .setState(PlaybackState.STATE_NONE, 0, 0f).build());
                session.setActive(false);
            }
            metadataShown = playbackShown = null;
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!next.sameMetadata(metadataShown)) {
            MediaMetadata.Builder md = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, next.title)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, next.title)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, next.durationMs);
            if (next.subtitle != null) {
                md.putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, next.subtitle);
                md.putString(MediaMetadata.METADATA_KEY_ARTIST, next.subtitle);
            }
            if (next.mediaId != null) md.putString(MediaMetadata.METADATA_KEY_MEDIA_ID, next.mediaId);
            session.setMetadata(md.build());
            metadataShown = next;
        }
        if (LampaNow.needsPlayback(playbackShown, playbackShownAt, next, now)) {
            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND
                    | PlaybackState.ACTION_STOP;
            if (next.canNext) actions |= PlaybackState.ACTION_SKIP_TO_NEXT;
            if (next.canPrev) actions |= PlaybackState.ACTION_SKIP_TO_PREVIOUS;
            int state = next.playing ? PlaybackState.STATE_PLAYING
                    : next.loading ? PlaybackState.STATE_BUFFERING : PlaybackState.STATE_PAUSED;
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(state, next.positionMs, next.playing ? 1f : 0f, now)
                    .build());
            playbackShown = next;
            playbackShownAt = now;
        }
        if (!session.isActive()) session.setActive(true);
        handler.postDelayed(sync, CHECK_MS);
    }
}
