package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class LampaStateGateTest {

    private boolean connected, settings;
    private final List<String> sent = new ArrayList<>();
    private final LampaStateGate gate =
            new LampaStateGate(() -> connected, () -> settings, (c, s) -> sent.add(c + "/" + s));

    @Test
    public void sendsOnFirstCallAndOnlyOnChange() {
        gate.update();
        gate.update();
        connected = true;
        gate.update();
        gate.update();
        settings = true;
        gate.update();
        assertEquals(List.of("false/false", "true/false", "true/true"), sent);
    }

    @Test
    public void lastPushMatchesFinalStateUnderConcurrency() throws Exception {
        Thread[] ts = new Thread[8];
        for (int i = 0; i < ts.length; i++) {
            final int n = i;
            ts[i] = new Thread(() -> {
                for (int k = 0; k < 2000; k++) {
                    synchronized (this) {
                        connected = (k + n) % 2 == 0;
                        settings = (k + n) % 3 == 0;
                    }
                    gate.update();
                }
            });
            ts[i].start();
        }
        for (Thread t : ts) t.join();
        gate.update();
        assertEquals(connected + "/" + settings, sent.get(sent.size() - 1));
    }
}
