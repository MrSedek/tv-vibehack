package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public class PhoneRegistryTest {

    static final class MapStore implements PhoneRegistry.Store {
        final Map<String, String> map = new HashMap<>();

        public String get(String k) {
            return map.get(k);
        }

        public void put(String k, String v) {
            map.put(k, v);
        }

        public void remove(String k) {
            map.remove(k);
        }

        public Set<String> keys() {
            return new HashSet<>(map.keySet());
        }
    }

    private long now = 0;
    private final MapStore store = new MapStore();
    private final PhoneRegistry reg = new PhoneRegistry(store, new SecureRandom(), () -> now);

    @Test
    public void nonceIsThirtyTwoHexChars() {
        assertTrue(reg.newNonce("a").matches("[0-9a-f]{32}"));
    }

    @Test
    public void nonceIsSingleUse() {
        String n = reg.newNonce("owner");
        assertEquals("owner", reg.takeNonce(n));
        assertNull(reg.takeNonce(n));
    }

    @Test
    public void nonceExpiresAfterSixtySeconds() {
        String early = reg.newNonce("a"), late = reg.newNonce("b");
        now = 59_999;
        assertEquals("a", reg.takeNonce(early));
        now = 60_001;
        assertNull(reg.takeNonce(late));
    }

    @Test
    public void tokenChecksForItsPhoneOnly() {
        String t = reg.issueToken("p1", "Galaxy");
        assertTrue(t.matches("[0-9a-f]{64}"));
        assertTrue(reg.check("p1", t));
        assertFalse(reg.check("p2", t));
        // flip the first character: the forged token always differs, whatever the real one starts with
        String forged = (t.charAt(0) == '0' ? "1" : "0") + t.substring(1);
        assertFalse(reg.check("p1", forged));
        assertFalse(reg.check("p1", null));
    }

    @Test
    public void storesOnlyTheTokenHash() {
        String t = reg.issueToken("p1", "Galaxy");
        assertFalse(store.map.containsValue(t));
    }

    @Test
    public void repairingReplacesTheOldToken() {
        String first = reg.issueToken("p1", "Galaxy"), second = reg.issueToken("p1", "Galaxy");
        assertFalse(reg.check("p1", first));
        assertTrue(reg.check("p1", second));
    }

    @Test
    public void forgetRemovesOnePhone() {
        String a = reg.issueToken("a", "A"), b = reg.issueToken("b", "B");
        assertTrue(reg.forget("a"));
        assertFalse(reg.check("a", a));
        assertTrue(reg.check("b", b));
    }

    @Test
    public void forgetAllRemovesEveryone() {
        reg.issueToken("a", "A");
        reg.issueToken("b", "B");
        assertEquals(2, reg.forgetAll());
        assertTrue(store.map.isEmpty());
    }

    @Test
    public void countsPairedPhonesNotPendingOnes() {
        assertEquals(0, reg.count());
        reg.newNonce("waiting");
        reg.issueToken("a", "A");
        reg.issueToken("a", "A again");
        reg.issueToken("b", "B");
        assertEquals(2, reg.count());
        reg.forget("a");
        assertEquals(1, reg.count());
    }

    @Test
    public void survivesARestart() {
        String t = reg.issueToken("p1", "Galaxy");
        assertTrue(new PhoneRegistry(store, new SecureRandom(), () -> now).check("p1", t));
    }

    @Test
    public void keepsAtMostThirtyTwoPendingNonces() {
        String first = reg.newNonce("first");
        String last = null;
        for (int i = 0; i < 32; i++) last = reg.newNonce("other" + i);
        assertNull(reg.takeNonce(first));
        assertEquals("other31", reg.takeNonce(last));
    }
}
