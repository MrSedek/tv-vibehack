package com.gathin.tvbridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Keeps the stick on the network while the TV is off, so a paired phone can still reach its Remote
 * service and turn the TV on. The stick's firmware suspends it as soon as it sleeps and ignores
 * every wake lock then (its PowerManagerService drops the CPU suspend blocker while asleep), and in
 * suspend the Wi-Fi is off. So nothing keeps it awake asleep; instead, when its screen goes off (the
 * TV turned off over HDMI-CEC, the power key, the sleep timer), it is woken straight back up, while
 * the screen-off broadcast still holds the suspend off.
 *
 * A wake-up from an app is not a key press, so the stick doesn't send One Touch Play and the TV stays
 * off; going to sleep first has paused what played, though a player may start again as it comes back
 * to the front ({@link #resumedByWakeUp}). The stick then sits on its screensaver; HOME from the
 * phone's remote turns the TV on over CEC.
 *
 * The TV sends &lt;Standby&gt; more than once as it turns off: at once, some 15 s later as it drops the
 * HDMI port, and again two minutes on (measured 2026-10-19), so turning it off a couple of times in a
 * row is a dozen screen-offs. All are answered; a TV that keeps sending it faster than that is let
 * win. A wake-up never turns the TV back on, so the limit only stops a pointless fight.
 */
final class KeepAwake {

    private static final String TAG = "TvBridge";
    /** At most this many wake-ups in {@link #WINDOW_MS}; past that, something is fighting them. */
    static final int MAX_WAKES = 20;
    static final long WINDOW_MS = 5 * 60_000;
    private static final long HOLD_MS = 1_000;
    /** How long after a wake-up a player that starts playing is taken to be resuming by itself. */
    static final long RESUME_WINDOW_MS = 10_000;

    private final Context ctx;
    private final PowerManager power;
    private final Runnable wokeUp;
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            wakeUp();
        }
    };
    private boolean watching;
    /** When the recent wake-ups were, oldest first. */
    private final Deque<Long> wakes = new ArrayDeque<>();

    /** {@code wokeUp} runs on the main thread after each wake-up: the TV has gone off. */
    KeepAwake(Context ctx, Runnable wokeUp) {
        this.ctx = ctx;
        this.power = ctx.getSystemService(PowerManager.class);
        this.wokeUp = wokeUp;
    }

    /** Whether to keep the stick awake: switched on ({@code enabled}) and at least one phone paired. */
    static boolean wanted(boolean enabled, int phones) {
        return enabled && phones > 0;
    }

    /**
     * Whether a screen-off at {@code now} gets a wake-up, after the {@code recent} ones (oldest first);
     * forgets those older than {@link #WINDOW_MS}.
     */
    static boolean wakesAgain(Deque<Long> recent, long now) {
        while (!recent.isEmpty() && now - recent.peekFirst() >= WINDOW_MS) recent.pollFirst();
        return recent.size() < MAX_WAKES;
    }

    /**
     * Whether something that starts playing at {@code now} (elapsedRealtime), with the TV off, is a
     * player resuming by itself after the wake-up at {@code wokeAt}, rather than someone watching.
     */
    static boolean resumedByWakeUp(long wokeAt, long now) {
        return now - wokeAt < RESUME_WINDOW_MS;
    }

    synchronized void update(boolean enabled, int phones) {
        boolean want = wanted(enabled, phones);
        if (want == watching) return;
        if (want) {
            ctx.registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
            watching = true;
            Log.i(TAG, "companion: keeping the stick awake with the TV off for " + phones + " phone(s)");
        } else {
            release();
        }
    }

    synchronized void release() {
        if (!watching) return;
        ctx.unregisterReceiver(screenOff);
        watching = false;
        Log.i(TAG, "companion: letting the stick sleep with the TV");
    }

    private void wakeUp() {
        if (wakeUpLocked()) wokeUp.run();
    }

    @SuppressWarnings("deprecation") // SCREEN_DIM_WAKE_LOCK: the only kind ACQUIRE_CAUSES_WAKEUP works with
    private synchronized boolean wakeUpLocked() {
        if (!watching) return false;
        long now = SystemClock.elapsedRealtime();
        if (!wakesAgain(wakes, now)) {
            Log.w(TAG, "companion: screen off for the " + (MAX_WAKES + 1) + "th time in "
                    + (now - wakes.peekFirst()) / 1000 + " s; letting the stick sleep");
            return false;
        }
        wakes.addLast(now);
        power.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "tvbridge:awake")
                .acquire(HOLD_MS);
        Log.i(TAG, "companion: screen off, woke the stick back up");
        return true;
    }
}
