package com.gathin.tvbridge;

import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/**
 * Sends the Lampa state only when the (connected, settings) pair differs from the last one sent.
 * Reading and sending happen under one lock, so concurrent callers cannot push a stale pair after
 * a newer one. The sink must not block (the server's sink only queues lines).
 */
final class LampaStateGate {

    private final BooleanSupplier connected;
    private final BooleanSupplier settings;
    private final BiConsumer<Boolean, Boolean> sink;
    private int sent = -1;

    LampaStateGate(BooleanSupplier connected, BooleanSupplier settings, BiConsumer<Boolean, Boolean> sink) {
        this.connected = connected;
        this.settings = settings;
        this.sink = sink;
    }

    synchronized void update() {
        boolean c = connected.getAsBoolean();
        boolean s = settings.getAsBoolean();
        int state = (c ? 1 : 0) | (s ? 2 : 0);
        if (state == sent) return;
        sent = state;
        sink.accept(c, s);
    }
}
