package com.gathin.tvbridge;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Small JPEGs for the phones, by content id; the least recently used go first. */
final class ArtCache {

    /** Now playing, the shelf (20) and the app banners fit with room to spare: about 2 MB. */
    static final int CAPACITY = 128;

    private final LinkedHashMap<String, byte[]> entries;

    ArtCache(int capacity) {
        entries = new LinkedHashMap<String, byte[]>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                return size() > capacity;
            }
        };
    }

    /** Stores the JPEG and returns its id. */
    synchronized String put(byte[] jpeg) {
        String id = idOf(jpeg);
        entries.put(id, jpeg);
        return id;
    }

    synchronized byte[] get(String id) {
        return entries.get(id);
    }

    /** The first 16 hex characters of the SHA-256 of the bytes. */
    static String idOf(byte[] jpeg) {
        try {
            return PhoneRegistry.hex(MessageDigest.getInstance("SHA-256").digest(jpeg)).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
