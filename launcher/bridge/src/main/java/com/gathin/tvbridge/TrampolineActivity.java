package com.gathin.tvbridge;

import android.app.Activity;
import android.app.SearchManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import org.json.JSONObject;

/**
 * Invisible stop for tvbridge:// links, which a phone opens through the TV's own Remote service.
 * The system starts it in the foreground, so it may open other apps; it never shows anything.
 */
public class TrampolineActivity extends Activity {

    private static final String TAG = "TvBridge";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String uri = getIntent().getDataString();
        TrampolineLink link = TrampolineLink.parse(uri);
        if (link == null || link.kind != TrampolineLink.Kind.PAIR) Log.i(TAG, "trampoline " + uri);
        if (link == null) {
            Log.i(TAG, "trampoline: not a link of ours");
        } else if (link.kind == TrampolineLink.Kind.PAIR) {
            CompanionServer server = CompanionServer.running();
            if (server != null) server.deliverNonce(link.value);
            else Log.i(TAG, "trampoline: pair link while the companion server is off");
        } else {
            open(intentFor(link), uri);
        }
        finish();
    }

    private void open(Intent intent, String uri) {
        if (intent == null) {
            Log.i(TAG, "trampoline: nothing to open for " + uri);
            return;
        }
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "trampoline: could not open " + uri, e);
        }
    }

    private Intent intentFor(TrampolineLink link) {
        switch (link.kind) {
            case OPEN_KEY:
                return shelfItem(link.value);
            case OPEN_APP_URL:
                return installed(link.value)
                        ? new Intent(Intent.ACTION_VIEW, Uri.parse(link.extra)).setPackage(link.value) : null;
            case OPEN_APP_SEARCH:
                return installed(link.value)
                        ? new Intent(Intent.ACTION_SEARCH).setPackage(link.value).putExtra(SearchManager.QUERY, link.extra)
                        : null;
            default:
                return app(link.value);
        }
    }

    /** Like {@link #app}: ours never open, and an app that is not installed is nothing to open. */
    private boolean installed(String pkg) {
        if (pkg.startsWith("com.gathin.")) return false;
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private Intent shelfItem(String key) {
        for (WatchItem w : HistoryStore.get(this).items()) {
            if (!w.key().equals(key)) continue;
            if (w.pkg.equals(getString(R.string.lampa_package))) return lampa(w);
            return ResumeIntents.forItem(this, w);
        }
        return null;
    }

    /** Lampa: queue "play this title" for the plugin (it picks it up once Lampa is running), then start Lampa. */
    private Intent lampa(WatchItem w) {
        JSONObject command = LampaShelf.watchCommand(w.mediaId);
        LampaHub hub = MediaWatchService.lampaHub();
        if (command != null && hub != null) hub.enqueue(command);
        return app(w.pkg);
    }

    private Intent app(String pkg) {
        if (pkg.startsWith("com.gathin.")) return null;
        PackageManager pm = getPackageManager();
        Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
        return launch != null ? launch : pm.getLaunchIntentForPackage(pkg);
    }
}
