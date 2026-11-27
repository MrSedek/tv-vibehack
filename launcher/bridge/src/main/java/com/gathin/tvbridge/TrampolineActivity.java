package com.gathin.tvbridge;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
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
            open(link.kind == TrampolineLink.Kind.OPEN_KEY ? shelfItem(link.value) : app(link.value), uri);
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

    private Intent shelfItem(String key) {
        for (WatchItem w : HistoryStore.get(this).items()) {
            if (!w.key().equals(key)) continue;
            if (w.pkg.equals(getString(R.string.lampa_package))) return lampa(w);
            return ResumeIntents.forItem(this, w);
        }
        return null;
    }

    /** Lampa: queue "open this card" for the plugin (it picks it up once Lampa is running), then start Lampa. */
    private Intent lampa(WatchItem w) {
        JSONObject command = LampaShelf.openCommand(w.mediaId);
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
