package com.gathin.tvbridge;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Follows the media sessions of every app (not only the players the shelf records) and keeps the one
 * the phone should show. Callbacks arrive on the service's handler; the server reads from its threads.
 */
final class NowSource {

    interface Listener {
        void onNowChanged();
    }

    private static final String TAG = "TvBridge";

    private final Context ctx;
    private final Handler handler;
    private final ArtCache art;
    private final Listener listener;
    private final Map<MediaSession.Token, Watched> watched = new HashMap<>();
    private final Map<String, String> labels = new HashMap<>();
    /** Art ids of the app banners shown for key players, by package. */
    private final Map<String, String> banners = new HashMap<>();
    private final KeyPlayers keyPlayers;
    private NowState current = NowState.IDLE;
    private MediaController currentController;
    /** What Lampa showed at the last recompute, chosen or not; null while it is off. */
    private NowState lampaNow;
    /** Lampa: when its position was last reported and when it last started or stopped playing. */
    private long lampaReceivedAt, lampaChangedAt;
    private Boolean lampaPlaying;
    /** Lampa's poster: fetched once per URL, off the handler thread; the art id once it is in the cache. */
    private String posterUrl, posterId;
    private final java.util.concurrent.ExecutorService posterIo = java.util.concurrent.Executors.newSingleThreadExecutor();

    /** {@code keyApps}: the players without a media session that take media keys; see {@link KeyPlayers}. */
    NowSource(Context ctx, Handler handler, ArtCache art, Set<String> keyApps, Listener listener) {
        this.ctx = ctx;
        this.handler = handler;
        this.art = art;
        this.listener = listener;
        this.keyPlayers = new KeyPlayers(ctx, handler, keyApps, this::recompute);
        keyPlayers.start();
    }

    /** The active sessions changed; called on the handler. */
    void update(List<MediaController> controllers) {
        Set<MediaSession.Token> alive = new HashSet<>();
        for (MediaController c : controllers) {
            // The bridge's own sessions (LampaSession) stay out: Lampa comes from its plugin, see lampa().
            if (ctx.getPackageName().equals(c.getPackageName())) continue;
            alive.add(c.getSessionToken());
            if (!watched.containsKey(c.getSessionToken())) watched.put(c.getSessionToken(), new Watched(c));
        }
        watched.entrySet().removeIf(e -> {
            if (alive.contains(e.getKey())) return false;
            e.getValue().controller.unregisterCallback(e.getValue());
            return true;
        });
        recompute();
    }

    void release() {
        keyPlayers.stop();
        posterIo.shutdownNow();
        for (Watched w : watched.values()) w.controller.unregisterCallback(w);
        watched.clear();
        synchronized (this) {
            current = NowState.IDLE;
            currentController = null;
            lampaNow = null;
        }
    }

    synchronized NowState current() {
        return current;
    }

    synchronized MediaController currentController() {
        return currentController;
    }

    /**
     * What the phone is shown for Lampa when Lampa is what it shows, as of the last recompute; null while
     * Lampa's player is closed or its plugin is quiet. {@link LampaSession} shows the same.
     */
    synchronized NowState lampaNow() {
        return lampaNow;
    }

    ArtCache art() {
        return art;
    }

    /** The Lampa plugin reported (any thread): takes the report's time and recomputes on the handler. */
    void lampaChanged() {
        long at = SystemClock.elapsedRealtime();
        handler.post(() -> {
            lampaReceivedAt = at;
            recompute();
        });
    }

    void recompute() {
        List<NowState> states = new ArrayList<>();
        Map<NowState, MediaController> owners = new HashMap<>();
        for (Watched w : watched.values()) {
            NowState s = w.snapshot();
            if (s == null) continue;
            states.add(s);
            owners.put(s, w.controller);
        }
        NowState key = keyPlayer();
        if (key != null) states.add(key);
        NowState lampa = lampa();
        if (lampa != null) states.add(lampa);
        NowState chosen = NowPlaying.choose(states);
        NowState before;
        synchronized (this) {
            before = current;
            current = chosen;
            currentController = owners.get(chosen);
            lampaNow = lampa;
        }
        if (!chosen.sameExceptPosition(before)) Log.i(TAG, "now " + chosen.state + " " + chosen.app + " " + chosen.title);
        listener.onNowChanged();
    }

    /** What the phone shows for the key player in front: its name and banner, playing or paused, and ±10 s. */
    private NowState keyPlayer() {
        String state = keyPlayers.state(), pkg = keyPlayers.app();
        if (state == null || pkg == null) return null;
        String artId = banners.get(pkg);
        if (artId == null && !banners.containsKey(pkg)) {
            byte[] jpeg = bannerOf(pkg);
            artId = jpeg != null ? art.put(jpeg) : null;
            banners.put(pkg, artId);
        }
        return new NowState(state, pkg, label(pkg), null, null, 0, 0, 0f, SystemClock.elapsedRealtime(), artId,
                Arrays.asList("pause", "skip"), keyPlayers.stateChangedAt(), true);
    }

    /** What Lampa plays, from its plugin's last state; null when it is not on. */
    private NowState lampa() {
        LampaHub hub = MediaWatchService.lampaHub();
        if (hub == null) return null;
        JSONObject state = hub.state();
        boolean on = hub.connected() && state.optBoolean("active");
        if (!on) {
            lampaPlaying = null;
            lampaReceivedAt = 0;
            return null;
        }
        boolean playing = state.optBoolean("playing");
        if (lampaPlaying == null || lampaPlaying != playing) {
            lampaPlaying = playing;
            lampaChangedAt = SystemClock.elapsedRealtime();
            if (lampaReceivedAt == 0) lampaReceivedAt = lampaChangedAt;
        }
        JSONObject card = state.optJSONObject("card");
        String poster = card != null ? card.optString("poster", "") : "";
        if (!ArtFetch.isHttpUrl(poster)) poster = "";
        if (!poster.equals(posterUrl)) {
            posterUrl = poster;
            posterId = null;
            if (!poster.isEmpty()) fetchPoster(poster);
        }
        return LampaNow.from(state, true, ctx.getString(R.string.lampa_package), posterId, lampaReceivedAt, lampaChangedAt);
    }

    /** One download per poster URL, on its own thread; the result is put in the cache and the state recomputed. */
    private void fetchPoster(String url) {
        try {
            posterIo.execute(() -> {
                byte[] jpeg = null;
                try {
                    Bitmap bmp = ArtFetch.bitmap(url);
                    if (bmp != null) jpeg = ArtEncoder.toJpeg(bmp);
                } catch (Exception e) {
                    Log.i(TAG, "no poster from " + url + ": " + e.getMessage());
                }
                if (jpeg == null) return;
                String id = art.put(jpeg);
                handler.post(() -> {
                    if (!url.equals(posterUrl)) return;
                    posterId = id;
                    recompute();
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // released
        }
    }

    private String label(String pkg) {
        String label = labels.get(pkg);
        if (label != null) return label;
        try {
            PackageManager pm = ctx.getPackageManager();
            label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            label = pkg;
        }
        labels.put(pkg, label);
        return label;
    }

    private static String stateOf(PlaybackState ps) {
        if (ps == null) return null;
        switch (ps.getState()) {
            case PlaybackState.STATE_PLAYING:
            case PlaybackState.STATE_FAST_FORWARDING:
            case PlaybackState.STATE_REWINDING:
                return "playing";
            case PlaybackState.STATE_BUFFERING:
            case PlaybackState.STATE_CONNECTING:
            case PlaybackState.STATE_SKIPPING_TO_NEXT:
            case PlaybackState.STATE_SKIPPING_TO_PREVIOUS:
            case PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM:
                return "buffering";
            case PlaybackState.STATE_PAUSED:
                return "paused";
            default:
                return null;
        }
    }

    private static List<String> canOf(PlaybackState ps) {
        long a = ps.getActions();
        List<String> can = new ArrayList<>();
        if ((a & (PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE)) != 0) can.add("pause");
        if ((a & PlaybackState.ACTION_SEEK_TO) != 0) can.add("seek");
        if ((a & PlaybackState.ACTION_SKIP_TO_NEXT) != 0) can.add("next");
        if ((a & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0) can.add("prev");
        return can;
    }

    /** One session: its latest metadata and state, and where its artwork came from. */
    private final class Watched extends MediaController.Callback {
        final MediaController controller;
        private MediaMetadata metadata;
        private PlaybackState playback;
        private String state;
        private long stateChangedAt;
        private Object artSource;
        private String artId;

        Watched(MediaController c) {
            controller = c;
            metadata = c.getMetadata();
            playback = c.getPlaybackState();
            state = stateOf(playback);
            stateChangedAt = SystemClock.elapsedRealtime();
            c.registerCallback(this, handler);
        }

        @Override
        public void onMetadataChanged(MediaMetadata md) {
            metadata = md;
            recompute();
        }

        @Override
        public void onPlaybackStateChanged(PlaybackState ps) {
            playback = ps;
            String s = stateOf(ps);
            if (!Objects.equals(s, state)) {
                state = s;
                stateChangedAt = SystemClock.elapsedRealtime();
            }
            recompute();
        }

        @Override
        public void onSessionDestroyed() {
            controller.unregisterCallback(this);
            watched.remove(controller.getSessionToken());
            recompute();
        }

        /** What the phone would show for this session, or null when it isn't playing, paused or loading. */
        NowState snapshot() {
            if (state == null) return null;
            String pkg = controller.getPackageName();
            String title = null, subtitle = null, mediaId = null;
            long dur = 0;
            if (metadata != null) {
                title = MediaWatchService.firstText(metadata, MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE);
                subtitle = MediaWatchService.firstText(metadata, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, MediaMetadata.METADATA_KEY_ARTIST);
                mediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
                dur = Math.max(0, metadata.getLong(MediaMetadata.METADATA_KEY_DURATION));
            }
            long pos = Math.max(0, playback.getPosition());
            long posAt = playback.getLastPositionUpdateTime() > 0 ? playback.getLastPositionUpdateTime() : SystemClock.elapsedRealtime();
            return new NowState(state, pkg, label(pkg), title, subtitle, pos, dur, playback.getPlaybackSpeed(), posAt,
                    artFor(pkg, mediaId, title), canOf(playback), stateChangedAt);
        }

        /** The player's own image, else the shelf's file for this video, else the app's banner. */
        private String artFor(String pkg, String mediaId, String title) {
            Bitmap bmp = metadata != null ? MediaWatchService.firstBitmap(metadata) : null;
            if (bmp != null) {
                if (bmp != artSource) remember(bmp, ArtEncoder.toJpeg(bmp));
                return artId;
            }
            WatchItem w = new WatchItem();
            w.pkg = pkg;
            w.mediaId = mediaId;
            w.title = title;
            File f = HistoryStore.get(ctx).artFile(w.key());
            if (f.exists()) {
                String source = f.getPath() + ":" + f.lastModified();
                if (!source.equals(artSource)) {
                    Bitmap fromFile = BitmapFactory.decodeFile(f.getPath());
                    remember(source, fromFile != null ? ArtEncoder.toJpeg(fromFile) : null);
                }
                return artId;
            }
            String source = "app:" + pkg;
            if (!source.equals(artSource)) remember(source, bannerOf(pkg));
            return artId;
        }

        private void remember(Object source, byte[] jpeg) {
            artSource = source;
            artId = jpeg != null ? art.put(jpeg) : null;
        }
    }

    /** The app's TV banner, else its icon, as a JPEG; null when the app is gone. */
    byte[] bannerOf(String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            Drawable d = ai.loadBanner(pm);
            return ArtEncoder.toJpeg(d != null ? d : ai.loadIcon(pm));
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }
}
