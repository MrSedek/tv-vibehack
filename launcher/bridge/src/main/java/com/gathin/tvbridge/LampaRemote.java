package com.gathin.tvbridge;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Handler;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;

/**
 * lampa-remote on the stick itself (lampa-remote/README.md): the Lampa plugin loads from and reports
 * to http://127.0.0.1:&lt;lampa_port&gt;/ here, no other server needed, and {@link LampaMirror} turns what
 * it reports into a media session. Listens on loopback only unless lampa_lan is set (the protocol
 * has no password). Started and stopped with the notification listener.
 */
final class LampaRemote {

    private static final String TAG = "TvBridge";
    private static LampaRemote running;

    private final LampaHttpServer server;
    private final LampaMirror mirror;

    private LampaRemote(LampaHttpServer server, LampaMirror mirror) {
        this.server = server;
        this.mirror = mirror;
    }

    static synchronized void start(Context context, Handler handler) {
        if (running != null) return;
        Context ctx = context.getApplicationContext();
        int port = ctx.getResources().getInteger(R.integer.lampa_port);
        if (port <= 0) return;
        boolean lan = ctx.getResources().getBoolean(R.bool.lampa_lan);
        String app = ctx.getString(R.string.lampa_package);
        LampaHub hub = new LampaHub();
        AssetManager assets = ctx.getAssets();
        LampaHttpServer server = new LampaHttpServer(hub, name -> readAll(assets.open(name)), m -> Log.i(TAG, m));
        LampaMirror mirror = new LampaMirror(ctx, handler, hub, app);
        mirror.start();
        running = new LampaRemote(server, mirror);
        // Bind off the main thread: the listener's callbacks run there.
        new Thread(() -> {
            try {
                // 127.0.0.1 itself, as in the plugin URL: on Android getLoopbackAddress() can be ::1,
                // and a socket on ::1 doesn't take connections to 127.0.0.1.
                InetAddress loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
                server.start(lan ? null : loopback, port);
            } catch (IOException e) {
                Log.w(TAG, "lampa-remote: can't listen on " + port, e);
            }
        }, "lampa-start").start();
    }

    static synchronized void stop() {
        if (running == null) return;
        running.server.stop();
        running.mirror.stop();
        running = null;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
