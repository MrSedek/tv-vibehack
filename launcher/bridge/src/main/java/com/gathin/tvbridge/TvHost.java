package com.gathin.tvbridge;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.session.MediaController;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** What the phones get from the TV: the shown session, the shelf, the apps and their artwork. */
final class TvHost implements PhoneSession.Host {

    private final Context ctx;
    private final NowSource now;
    private final ArtCache art;
    /** Artwork already encoded, by its source (shelf file and its date, package and its update time). */
    private final Map<String, String> artIds = new HashMap<>();
    /** See {@link #tvOn()}. */
    private final AtomicBoolean tvOn = new AtomicBoolean(true);
    private final Consumer<Boolean> tvChanged;

    /** {@code tvChanged} hears every change of {@link #tvOn()}, on the thread that made it. */
    TvHost(Context ctx, NowSource now, ArtCache art, Consumer<Boolean> tvChanged) {
        this.ctx = ctx;
        this.now = now;
        this.art = art;
        this.tvChanged = tvChanged;
    }

    @Override
    public NowState now() {
        return now.current();
    }

    @Override
    public long elapsedNow() {
        return SystemClock.elapsedRealtime();
    }

    /** The launcher's shelf: entries whose app can still open them, newest first. */
    @Override
    public synchronized List<Wire.ShelfItem> shelf() {
        List<Wire.ShelfItem> out = new ArrayList<>();
        HistoryStore store = HistoryStore.get(ctx);
        for (WatchItem w : store.items()) {
            if (ResumeIntents.forItem(ctx, w) == null) continue;
            Wire.ShelfItem i = new Wire.ShelfItem();
            i.key = w.key();
            i.app = w.pkg;
            i.title = w.title;
            i.subtitle = w.subtitle;
            i.pos = w.positionMs;
            i.dur = w.durationMs;
            File f = store.artFile(i.key);
            if (f.exists()) i.art = artId("shelf:" + f.getPath() + ":" + f.lastModified(), () -> {
                Bitmap bmp = BitmapFactory.decodeFile(f.getPath());
                return bmp != null ? ArtEncoder.toJpeg(bmp) : null;
            });
            out.add(i);
        }
        return out;
    }

    /** Apps with a TV launcher entry, by name; the bridge and the launcher themselves left out. */
    @Override
    public synchronized List<Wire.AppItem> apps() {
        PackageManager pm = ctx.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        Set<String> seen = new HashSet<>();
        List<Wire.AppItem> out = new ArrayList<>();
        for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.startsWith("com.gathin.") || !seen.add(pkg)) continue;
            Wire.AppItem a = new Wire.AppItem();
            a.pkg = pkg;
            a.label = ri.loadLabel(pm).toString();
            long updated;
            try {
                updated = pm.getPackageInfo(pkg, 0).lastUpdateTime;
            } catch (PackageManager.NameNotFoundException e) {
                continue;
            }
            a.art = artId("app:" + pkg + ":" + updated, () -> now.bannerOf(pkg));
            out.add(a);
        }
        Collator collator = Collator.getInstance();
        out.sort((x, y) -> collator.compare(x.label, y.label));
        return out;
    }

    @Override
    public byte[] art(String id) {
        return art.get(id);
    }

    @Override
    public boolean control(String action, long ms) {
        NowState shown = now.current();
        if (ctx.getString(R.string.lampa_package).equals(shown.app)) {
            LampaHub hub = MediaWatchService.lampaHub();
            JSONObject cmd = hub != null ? LampaNow.command(action, ms) : null;
            if (cmd == null) return false;
            hub.enqueue(cmd);
            return true;
        }
        MediaController c = now.currentController();
        if (c == null) return false;
        MediaController.TransportControls tc = c.getTransportControls();
        NowState s = now.current();
        switch (action) {
            case "play":
                tc.play();
                break;
            case "pause":
                tc.pause();
                break;
            case "toggle":
                if ("playing".equals(s.state)) tc.pause();
                else tc.play();
                break;
            case "seek":
                tc.seekTo(ms);
                break;
            case "skip":
                long target = Math.max(0, s.positionAt(SystemClock.elapsedRealtime()) + ms);
                tc.seekTo(s.durMs > 0 ? Math.min(target, s.durMs) : target);
                break;
            case "next":
                tc.skipToNext();
                break;
            case "prev":
                tc.skipToPrevious();
                break;
            default:
                return false;
        }
        return true;
    }

    /**
     * Whether the TV is on, as far as the bridge can tell: off once {@link KeepAwake} has woken the
     * stick back up after the TV turned off (the stick can't ask the TV), on again when something
     * plays or a phone has turned it on. A TV turned on with its own remote counts as off until then.
     */
    @Override
    public boolean tvOn() {
        return tvOn.get();
    }

    @Override
    public void tvOn(boolean on) {
        if (tvOn.getAndSet(on) != on) tvChanged.accept(on);
    }

    @Override
    public LampaHub.Answer lampa(JSONObject command) {
        LampaHub hub = MediaWatchService.lampaHub();
        if (hub == null) return new LampaHub.Answer(LampaHub.Outcome.OFFLINE, null);
        try {
            return "watch".equals(command.optString("cmd")) ? hub.ask(command, LampaHub.WATCH_WAIT_MS) : hub.ask(command);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new LampaHub.Answer(LampaHub.Outcome.TIMEOUT, null);
        }
    }

    @Override
    public boolean lampaConnected() {
        LampaHub hub = MediaWatchService.lampaHub();
        return hub != null && hub.connected();
    }

    @Override
    public boolean lampaSettings() {
        LampaHub hub = MediaWatchService.lampaHub();
        return hub != null && hub.settings();
    }

    private interface Jpeg {
        byte[] make();
    }

    /** The cached id for a source, encoding again when the source is new or the cache let it go. */
    private String artId(String source, Jpeg jpeg) {
        String id = artIds.get(source);
        if (id != null && art.get(id) != null) return id;
        byte[] bytes = jpeg.make();
        if (bytes == null) return null;
        if (artIds.size() > 256) artIds.clear();
        id = art.put(bytes);
        artIds.put(source, id);
        return id;
    }
}
