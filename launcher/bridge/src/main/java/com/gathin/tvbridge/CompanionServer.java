package com.gathin.tvbridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.security.auth.x500.X500Principal;

/**
 * The phone companion's server: TLS on port 47321, one JSON line per message (see {@link Wire}),
 * advertised as _gathin-tv._tcp. Lives in the notification listener's process, so it costs one
 * waiting thread while no phone is connected.
 */
final class CompanionServer {

    static final int PORT = 47321;
    static final int MAX_CLIENTS = 4;
    static final int WRITE_QUEUE = 64;
    static final int HANDSHAKE_TIMEOUT_MS = 10_000;
    static final int IDLE_TIMEOUT_MS = 180_000;
    static final String SERVICE_TYPE = "_gathin-tv._tcp";
    /** Connections still in their TLS handshake; more than this are dropped at once. */
    private static final int MAX_HANDSHAKES = 8;

    private static final String TAG = "TvBridge";
    private static final String KEY_ALIAS = "companion";
    private static final String PREFS = "companion";
    private static final String PHONES = "companion_phones";
    /** Tells a writer to flush and hang up; compared by identity. */
    @SuppressWarnings("StringOperationCanBeSimplified")
    private static final String HANG_UP = new String("hang up");

    private static CompanionServer instance;

    private final Context ctx;
    private final NowSource now;
    private final TvHost host;
    private final PhoneRegistry registry;
    private final KeepAwake awake;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Client> clients = new HashSet<>();
    private final AtomicInteger handshakes = new AtomicInteger();
    private volatile boolean running = true;
    private SSLServerSocket server;
    private NsdManager.RegistrationListener nsdListener;
    private final ContentObserver shelfObserver;
    // Touched on the main thread only.
    /** When KeepAwake last woke the stick, elapsedRealtime. */
    private long wokeAt = -KeepAwake.RESUME_WINDOW_MS;
    private NowState lastSent;
    private long lastSentAt;
    private boolean nowPending;
    /** The last Lampa state pushed (bit 0 connected, bit 1 settings); -1 before the first; guarded by this. */
    private int lampaSent = -1;

    static synchronized void start(Context ctx, NowSource now) {
        if (instance != null) return;
        instance = new CompanionServer(ctx.getApplicationContext(), now);
        new Thread(instance::serve, "companion-accept").start();
    }

    static synchronized void stop() {
        if (instance == null) return;
        instance.close();
        instance = null;
    }

    static synchronized CompanionServer running() {
        return instance;
    }

    static boolean enabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", true);
    }

    static void setEnabled(Context ctx, boolean on) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply();
    }

    /** Whether the stick stays awake in standby for the paired phones; see {@link KeepAwake}. */
    static boolean keepAwake(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("keep_awake", true);
    }

    static void setKeepAwake(Context ctx, boolean on) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("keep_awake", on).apply();
    }

    /** Forgets a phone (or "all") while the server isn't running. */
    static void forgetStored(Context ctx, String phoneIdOrAll) {
        PhoneRegistry r = new PhoneRegistry(prefsStore(ctx), new SecureRandom(), SystemClock::elapsedRealtime);
        if ("all".equals(phoneIdOrAll)) r.forgetAll();
        else r.forget(phoneIdOrAll);
    }

    private CompanionServer(Context ctx, NowSource now) {
        this.ctx = ctx;
        this.now = now;
        this.host = new TvHost(ctx, now, now.art(), this::pushTv);
        this.registry = new PhoneRegistry(prefsStore(ctx), new SecureRandom(), SystemClock::elapsedRealtime);
        this.awake = new KeepAwake(ctx, this::wokeUp);
        this.shelfObserver = new ContentObserver(main) {
            @Override
            public void onChange(boolean selfChange) {
                pushShelf();
            }
        };
    }

    // ---- what the rest of the bridge calls -------------------------------------------------------

    /** The trampoline got tvbridge://pair?n=...: finish that phone's pairing. */
    void deliverNonce(String nonce) {
        Object owner = registry.takeNonce(nonce);
        if (owner instanceof PhoneSession) {
            ((PhoneSession) owner).completePairing();
            updateAwake();
        } else {
            Log.i(TAG, "companion: unknown or expired pairing link");
        }
    }

    /** Forgets a phone, or every phone with "all", and hangs up on it. */
    void forget(String phoneIdOrAll) {
        boolean all = "all".equals(phoneIdOrAll);
        if (all) registry.forgetAll();
        else registry.forget(phoneIdOrAll);
        for (Client c : clients()) {
            if (all || phoneIdOrAll.equals(c.session.phoneId())) c.close("forgotten");
        }
        Log.i(TAG, "companion: forgot " + phoneIdOrAll);
        updateAwake();
    }

    /** Holds or lets go of the stick's wake lock after a pairing, a forget or a change of the setting. */
    void updateAwake() {
        synchronized (this) {
            if (running) awake.update(keepAwake(ctx), registry.count());
        }
    }

    /** A session changed; sends "now" to the phones, at most four times a second. Main thread. */
    void nowChanged() {
        if (nowPending) return;
        nowPending = true;
        main.postDelayed(this::publishNow, NowPlaying.delayBeforeSend(lastSentAt, SystemClock.elapsedRealtime()));
    }

    private void publishNow() {
        nowPending = false;
        NowState s = now.current();
        long t = SystemClock.elapsedRealtime();
        if (!NowPlaying.needsSend(lastSent, s, t)) return;
        lastSent = s;
        lastSentAt = t;
        for (Client c : clients()) c.session.pushNow(s);
        if (!"playing".equals(s.state)) return;
        if (!host.tvOn() && KeepAwake.resumedByWakeUp(wokeAt, t)) {
            host.control("pause", 0);
            Log.i(TAG, "companion: paused " + s.app + ", which started again with the TV off");
        } else {
            host.tvOn(true);
        }
    }

    /** KeepAwake has woken the stick back up: the TV went off. Main thread. */
    private void wokeUp() {
        wokeAt = SystemClock.elapsedRealtime();
        host.tvOn(false);
    }

    /**
     * The Lampa plugin's state may have changed (any thread): tells the phones when the pair of
     * values differs from the last one sent.
     */
    void lampaChanged() {
        boolean connected = host.lampaConnected();
        boolean settings = host.lampaSettings();
        synchronized (this) {
            int state = (connected ? 1 : 0) | (settings ? 2 : 0);
            if (state == lampaSent) return;
            lampaSent = state;
        }
        for (Client c : clients()) c.session.pushLampaState(connected, settings);
    }

    private void pushTv(boolean on) {
        Log.i(TAG, "companion: TV " + (on ? "on" : "off"));
        for (Client c : clients()) c.session.pushTv(on);
    }

    private void pushShelf() {
        List<Client> list = clients();
        if (list.isEmpty()) return;
        List<Wire.ShelfItem> items = host.shelf();
        for (Client c : list) c.session.pushShelf(items);
    }

    // ---- sockets ---------------------------------------------------------------------------------

    private void serve() {
        try {
            SSLContext tls = SSLContext.getInstance("TLS");
            tls.init(new KeyManager[]{keyManager()}, null, null);
            SSLServerSocket s = (SSLServerSocket) tls.getServerSocketFactory().createServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(PORT));
            synchronized (this) {
                if (!running) {
                    closeQuietly(s);
                    return;
                }
                server = s;
            }
            advertise();
            ctx.getContentResolver().registerContentObserver(HistoryProvider.ITEMS, false, shelfObserver);
            Log.i(TAG, "companion: listening on " + PORT);
            updateAwake();
        } catch (Exception e) {
            Log.w(TAG, "companion: could not start the server", e);
            synchronized (CompanionServer.class) {
                if (instance == this) instance = null;
            }
            close();
            return;
        }
        while (running) {
            Socket socket;
            try {
                socket = server.accept();
            } catch (IOException e) {
                if (running) Log.w(TAG, "companion: accept failed", e);
                return;
            }
            if (handshakes.incrementAndGet() > MAX_HANDSHAKES) {
                handshakes.decrementAndGet();
                closeQuietly(socket);
                continue;
            }
            new Thread(() -> welcome((SSLSocket) socket), "companion-handshake").start();
        }
    }

    /** Finishes the TLS handshake and takes the phone on, unless four are connected already. */
    private void welcome(SSLSocket socket) {
        try {
            socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            socket.startHandshake();
        } catch (IOException e) {
            closeQuietly(socket);
            return;
        } finally {
            handshakes.decrementAndGet();
        }
        Client c;
        synchronized (this) {
            if (!running || clients.size() >= MAX_CLIENTS) {
                c = null;
            } else {
                c = new Client(socket);
                clients.add(c);
            }
        }
        if (c == null) {
            try {
                OutputStream out = socket.getOutputStream();
                out.write((Wire.err("busy") + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException ignored) {
            }
            closeQuietly(socket);
            Log.i(TAG, "companion: busy, turned a phone away");
            return;
        }
        c.start();
    }

    private synchronized List<Client> clients() {
        return new ArrayList<>(clients);
    }

    private synchronized void dropped(Client c) {
        clients.remove(c);
    }

    private void close() {
        synchronized (this) {
            running = false;
            closeQuietly(server);
            awake.release();
        }
        for (Client c : clients()) c.close("server stopped");
        ctx.getContentResolver().unregisterContentObserver(shelfObserver);
        if (nsdListener != null) {
            try {
                ctx.getSystemService(NsdManager.class).unregisterService(nsdListener);
            } catch (IllegalArgumentException ignored) {
            }
        }
        main.removeCallbacksAndMessages(null);
    }

    /** One connected phone: a reader thread, a writer thread and a bounded queue between them. */
    private final class Client {
        final SSLSocket socket;
        final PhoneSession session;
        private final ArrayBlockingQueue<String> queue = new ArrayBlockingQueue<>(WRITE_QUEUE + 1);
        private volatile boolean closed;

        Client(SSLSocket socket) {
            this.socket = socket;
            this.session = new PhoneSession(registry, host, this::send, () -> hangUp("refused"));
        }

        void start() {
            try {
                socket.setSoTimeout(IDLE_TIMEOUT_MS);
            } catch (IOException e) {
                close(e.getMessage());
                return;
            }
            new Thread(this::read, "companion-read").start();
            new Thread(this::write, "companion-write").start();
        }

        /** A phone that stops reading must not hold the others up: a full queue hangs up on it. */
        private void send(String line) {
            if (!closed && !queue.offer(line)) close("too slow");
        }

        private void read() {
            try {
                InputStream in = new BufferedInputStream(socket.getInputStream());
                for (String line; !closed && (line = Wire.readLine(in)) != null; ) session.onLine(line);
                close("gone");
            } catch (Wire.LineTooLong e) {
                close("line too long");
            } catch (SocketTimeoutException e) {
                close("silent");
            } catch (IOException e) {
                close(e.getMessage());
            }
        }

        private void write() {
            try {
                OutputStream out = new BufferedOutputStream(socket.getOutputStream());
                while (true) {
                    String line = queue.take();
                    //noinspection StringEquality
                    if (line == HANG_UP) {
                        out.flush();
                        break;
                    }
                    out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                    if (queue.isEmpty()) out.flush();
                }
            } catch (IOException | InterruptedException ignored) {
            }
            close("hung up");
        }

        /** Sends what is queued, then closes (after an "err unauthorized"). */
        private void hangUp(String why) {
            Log.i(TAG, "phone " + session.phoneId() + " " + why);
            session.markClosed();
            if (!queue.offer(HANG_UP)) close(why);
        }

        void close(String why) {
            synchronized (this) {
                if (closed) return;
                closed = true;
            }
            session.markClosed();
            dropped(this);
            queue.clear();
            queue.offer(HANG_UP);
            closeQuietly(socket);
            Log.i(TAG, "phone " + session.phoneId() + " closed: " + why);
        }
    }

    // ---- setup -----------------------------------------------------------------------------------

    private void advertise() {
        String name = Settings.Global.getString(ctx.getContentResolver(), Settings.Global.DEVICE_NAME);
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName(name != null && !name.isEmpty() ? name : Build.MODEL);
        info.setServiceType(SERVICE_TYPE);
        info.setPort(PORT);
        nsdListener = new NsdManager.RegistrationListener() {
            @Override
            public void onServiceRegistered(NsdServiceInfo i) {
                Log.i(TAG, "companion: advertised as " + i.getServiceName());
            }

            @Override
            public void onRegistrationFailed(NsdServiceInfo i, int error) {
                Log.w(TAG, "companion: mDNS registration failed " + error);
            }

            @Override
            public void onServiceUnregistered(NsdServiceInfo i) {
            }

            @Override
            public void onUnregistrationFailed(NsdServiceInfo i, int error) {
            }
        };
        ctx.getSystemService(NsdManager.class).registerService(info, NsdManager.PROTOCOL_DNS_SD, nsdListener);
    }

    /** The server's EC key and self-signed certificate, made once in AndroidKeyStore. */
    private static X509ExtendedKeyManager keyManager() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(KEY_ALIAS)) {
            Calendar end = Calendar.getInstance();
            end.add(Calendar.YEAR, 30);
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                    .setCertificateSubject(new X500Principal("CN=tvbridge companion"))
                    .setCertificateSerialNumber(BigInteger.ONE)
                    .setCertificateNotBefore(new Date())
                    .setCertificateNotAfter(end.getTime())
                    .build());
            g.generateKeyPair();
            Log.i(TAG, "companion: made the server key");
        }
        PrivateKey key = (PrivateKey) ks.getKey(KEY_ALIAS, null);
        Certificate[] chain = ks.getCertificateChain(KEY_ALIAS);
        X509Certificate[] x509 = new X509Certificate[chain.length];
        for (int i = 0; i < chain.length; i++) x509[i] = (X509Certificate) chain[i];
        return new X509ExtendedKeyManager() {
            @Override
            public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
                return keyType != null && keyType.startsWith("EC") ? KEY_ALIAS : null;
            }

            @Override
            public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
                return chooseServerAlias(keyType, issuers, null);
            }

            @Override
            public String[] getServerAliases(String keyType, Principal[] issuers) {
                String alias = chooseServerAlias(keyType, issuers, null);
                return alias != null ? new String[]{alias} : null;
            }

            @Override
            public X509Certificate[] getCertificateChain(String alias) {
                return KEY_ALIAS.equals(alias) ? x509 : null;
            }

            @Override
            public PrivateKey getPrivateKey(String alias) {
                return KEY_ALIAS.equals(alias) ? key : null;
            }

            @Override
            public String[] getClientAliases(String keyType, Principal[] issuers) {
                return null;
            }

            @Override
            public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
                return null;
            }
        };
    }

    private static PhoneRegistry.Store prefsStore(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PHONES, Context.MODE_PRIVATE);
        return new PhoneRegistry.Store() {
            @Override
            public String get(String key) {
                return p.getString(key, null);
            }

            @Override
            public void put(String key, String value) {
                p.edit().putString(key, value).apply();
            }

            @Override
            public void remove(String key) {
                p.edit().remove(key).apply();
            }

            @Override
            public Set<String> keys() {
                return new HashSet<>(p.getAll().keySet());
            }
        };
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }
}
