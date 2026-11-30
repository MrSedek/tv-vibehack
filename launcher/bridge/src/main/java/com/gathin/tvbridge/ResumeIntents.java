package com.gathin.tvbridge;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;

import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.List;

/** The intent that reopens a shelf item, for the launcher's shelf and for links from the phone alike. */
final class ResumeIntents {

    private ResumeIntents() {
    }

    /**
     * The intent a source prepared (Jellyfin opens the item's page), else a YouTube link that SmartTube
     * reopens at the saved second, else the app's own launch intent; null when the app is gone.
     */
    static Intent forItem(Context ctx, WatchItem w) {
        PackageManager pm = ctx.getPackageManager();
        if (w.pkg.equals(ctx.getString(R.string.lampa_package))) {
            // Lampa plays a title through its plugin (Online Mod); the trampoline queues that and starts the app.
            return new Intent(Intent.ACTION_VIEW, Uri.parse("tvbridge://open?k=" + Uri.encode(w.key())))
                    .setPackage(ctx.getPackageName());
        }
        if (w.intentUri != null) {
            try {
                Intent i = Intent.parseUri(w.intentUri, Intent.URI_INTENT_SCHEME);
                if (i.resolveActivity(pm) != null) return i;
            } catch (URISyntaxException ignored) {
            }
        }
        List<String> youtube = Arrays.asList(ctx.getResources().getStringArray(R.array.youtube_apps));
        if (youtube.contains(w.pkg) && w.mediaId != null && w.mediaId.matches("[A-Za-z0-9_-]{6,20}")) {
            String url = "https://www.youtube.com/watch?v=" + w.mediaId;
            if (w.positionMs >= 1000) url += "&t=" + (w.positionMs / 1000) + "s";
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(w.pkg);
            if (i.resolveActivity(pm) != null) return i;
        }
        Intent launch = pm.getLeanbackLaunchIntentForPackage(w.pkg);
        return launch != null ? launch : pm.getLaunchIntentForPackage(w.pkg);
    }
}
