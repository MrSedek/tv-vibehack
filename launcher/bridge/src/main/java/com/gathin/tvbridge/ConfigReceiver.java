package com.gathin.tvbridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Settings over adb. The receiver requires android.permission.DUMP, which the adb shell holds and
 * ordinary apps can't get.
 * <pre>
 *   am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.CONFIGURE \
 *       --es jellyfin_url http://192.168.1.10:8096 --es jellyfin_key &lt;api key&gt; [--es jellyfin_user &lt;user id&gt;]
 *   am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.SYNC
 *
 *   # phone companion: forget one paired phone (or all of them), switch the server off or on
 *   am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.CONFIGURE --es forget &lt;phone id&gt;|all
 *   am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.CONFIGURE --ez companion false|true
 *
 *   # let the stick sleep in standby (off the network) even with phones paired, or keep it awake again
 *   am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.CONFIGURE --ez keep_awake false|true
 * </pre>
 */
public class ConfigReceiver extends BroadcastReceiver {

    static final String ACTION_CONFIGURE = "com.gathin.tvbridge.CONFIGURE";
    static final String ACTION_SYNC = "com.gathin.tvbridge.SYNC";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        if (ACTION_CONFIGURE.equals(intent.getAction())) {
            // Only when asked: configure() with nothing in it would drop the chosen Jellyfin user.
            if (intent.hasExtra("jellyfin_url") || intent.hasExtra("jellyfin_key") || intent.hasExtra("jellyfin_user")) {
                JellyfinSync.configure(context, intent.getStringExtra("jellyfin_url"), intent.getStringExtra("jellyfin_key"),
                        intent.getStringExtra("jellyfin_user"));
            }
            String forget = intent.getStringExtra("forget");
            if (forget != null && !forget.isEmpty()) {
                CompanionServer server = CompanionServer.running();
                if (server != null) server.forget(forget);
                else CompanionServer.forgetStored(context, forget);
            }
            if (intent.hasExtra("companion")) {
                boolean on = intent.getBooleanExtra("companion", true);
                CompanionServer.setEnabled(context, on);
                NowSource now = MediaWatchService.nowSource();
                if (!on) CompanionServer.stop();
                else if (now != null) CompanionServer.start(context, now);
            }
            if (intent.hasExtra("keep_awake")) {
                CompanionServer.setKeepAwake(context, intent.getBooleanExtra("keep_awake", true));
                CompanionServer server = CompanionServer.running();
                if (server != null) server.updateAwake();
            }
        } else if (ACTION_SYNC.equals(intent.getAction())) {
            JellyfinSync.get(context).syncSoon(0);
        }
    }
}
