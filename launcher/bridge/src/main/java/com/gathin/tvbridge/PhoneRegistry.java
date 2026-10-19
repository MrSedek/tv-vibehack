package com.gathin.tvbridge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Paired phones. A phone earns a token by delivering a nonce through the TV's Remote service; the
 * registry keeps only the token's SHA-256. Nonces live in memory for a minute and work once.
 */
final class PhoneRegistry {

    static final long NONCE_TTL_MS = 60_000;
    /** Pending nonces kept at most; the oldest goes first, so no client can grow the map. */
    static final int MAX_PENDING = 32;
    private static final String TOKEN = "token.";
    private static final String NAME = "name.";

    /** Where tokens survive restarts (SharedPreferences on the TV, a map in tests). */
    interface Store {
        String get(String key);

        void put(String key, String value);

        void remove(String key);

        Set<String> keys();
    }

    private static final class Pending {
        final Object owner;
        final long createdAt;

        Pending(Object owner, long createdAt) {
            this.owner = owner;
            this.createdAt = createdAt;
        }
    }

    private final Store store;
    private final SecureRandom random;
    private final LongSupplier clock;
    private final Map<String, Pending> nonces = new LinkedHashMap<>();

    PhoneRegistry(Store store, SecureRandom random, LongSupplier clock) {
        this.store = store;
        this.random = random;
        this.clock = clock;
    }

    /** A fresh nonce for whoever asked; {@link #takeNonce} hands the owner back. */
    synchronized String newNonce(Object owner) {
        long now = clock.getAsLong();
        for (Iterator<Pending> it = nonces.values().iterator(); it.hasNext(); ) {
            if (expired(it.next(), now)) it.remove();
        }
        for (Iterator<String> it = nonces.keySet().iterator(); nonces.size() >= MAX_PENDING; ) {
            it.next();
            it.remove();
        }
        String nonce = randomHex(16);
        nonces.put(nonce, new Pending(owner, now));
        return nonce;
    }

    /** The owner of a live nonce, or null; the nonce is used up either way. */
    synchronized Object takeNonce(String nonce) {
        Pending p = nonces.remove(nonce);
        return p == null || expired(p, clock.getAsLong()) ? null : p.owner;
    }

    /** A new token for the phone, replacing any earlier one. */
    synchronized String issueToken(String phoneId, String name) {
        String token = randomHex(32);
        store.put(TOKEN + phoneId, sha256(token));
        store.put(NAME + phoneId, name);
        return token;
    }

    synchronized boolean check(String phoneId, String token) {
        String stored = store.get(TOKEN + phoneId);
        if (stored == null || token == null) return false;
        return MessageDigest.isEqual(stored.getBytes(StandardCharsets.US_ASCII),
                sha256(token).getBytes(StandardCharsets.US_ASCII));
    }

    synchronized boolean forget(String phoneId) {
        boolean known = store.get(TOKEN + phoneId) != null;
        store.remove(TOKEN + phoneId);
        store.remove(NAME + phoneId);
        return known;
    }

    /** How many phones are paired. */
    synchronized int count() {
        int phones = 0;
        for (String key : store.keys()) {
            if (key.startsWith(TOKEN)) phones++;
        }
        return phones;
    }

    /** Forgets every phone; returns how many there were. */
    synchronized int forgetAll() {
        int phones = 0;
        for (String key : store.keys()) {
            if (key.startsWith(TOKEN)) phones++;
            if (key.startsWith(TOKEN) || key.startsWith(NAME)) store.remove(key);
        }
        return phones;
    }

    private static boolean expired(Pending p, long now) {
        return now - p.createdAt >= NONCE_TTL_MS;
    }

    private String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return hex(b);
    }

    private static String sha256(String s) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
