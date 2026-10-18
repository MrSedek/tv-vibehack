package com.gathin.tvbridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class ArtCacheTest {

    @Test
    public void idIsSixteenHexOfSha256() {
        assertEquals("ba7816bf8f01cfea", ArtCache.idOf("abc".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    public void returnsWhatWasPut() {
        ArtCache c = new ArtCache(4);
        String id = c.put(new byte[]{1, 2});
        assertArrayEquals(new byte[]{1, 2}, c.get(id));
        assertNull(c.get("ffffffffffffffff"));
    }

    @Test
    public void evictsTheLeastRecentlyUsed() {
        ArtCache c = new ArtCache(2);
        String a = c.put(new byte[]{1}), b = c.put(new byte[]{2});
        c.get(a);
        c.put(new byte[]{3});
        assertNotNull(c.get(a));
        assertNull(c.get(b));
    }
}
