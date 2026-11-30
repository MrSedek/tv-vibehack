package com.gathin.tvbridge;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.os.Process;
import android.util.Log;

/**
 * The app in front, read from usage stats (the bridge needs usage access, which build-and-install.sh
 * gives it). Each look reads the events since the last one, so every user keeps an instance of its own.
 * Touched on one thread only.
 */
final class FrontApp {

    private static final String TAG = "TvBridge";
    /** How far back the first look goes. */
    private static final long LOOK_BACK_MS = 3_600_000;
    /** Usage events are recorded a little after their timestamp; each look re-reads this much of the last one. */
    static final long OVERLAP_MS = 2_000;

    private final Context ctx;
    private final UsageStatsManager usage;
    /** The package of the last activity that came to the front, as far as usage events have said. */
    private String front;
    private long eventsUpTo;
    private boolean warned;

    FrontApp(Context ctx) {
        this.ctx = ctx;
        this.usage = ctx.getSystemService(UsageStatsManager.class);
    }

    /** Where a look starts reading: the first look goes back an hour, later ones overlap the last by OVERLAP_MS. */
    static long queryStart(long eventsUpTo, long now) {
        return eventsUpTo > 0 ? eventsUpTo - OVERLAP_MS : now - LOOK_BACK_MS;
    }

    /** The app in front, from the usage events since the last look; null until one has come to the front. */
    // MOVE_TO_FOREGROUND is ACTIVITY_RESUMED (API 29) by another name; checkOpNoThrow is unsafeCheckOpNoThrow (API 29).
    @SuppressWarnings("deprecation")
    String look() {
        long now = System.currentTimeMillis();
        UsageEvents events = usage.queryEvents(queryStart(eventsUpTo, now), now);
        UsageEvents.Event e = new UsageEvents.Event();
        while (events.hasNextEvent()) {
            events.getNextEvent(e);
            if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) front = e.getPackageName();
        }
        eventsUpTo = now;
        if (front == null && !warned) {
            warned = true;
            AppOpsManager ops = ctx.getSystemService(AppOpsManager.class);
            if (ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName())
                    != AppOpsManager.MODE_ALLOWED) {
                Log.w(TAG, "no usage access, so players without a media session go unseen and Lampa's"
                        + " media session stays off; appops set " + ctx.getPackageName() + " GET_USAGE_STATS allow");
            }
        }
        return front;
    }
}
