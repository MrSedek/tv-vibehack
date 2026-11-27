package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;

public class ArtFetchTest {

    @Test
    public void onlyHttpAndHttps() {
        assertTrue(ArtFetch.isHttpUrl("http://a/b.jpg"));
        assertTrue(ArtFetch.isHttpUrl("https://a/b.jpg"));
        assertFalse(ArtFetch.isHttpUrl("httpx://a/b.jpg"));
        assertFalse(ArtFetch.isHttpUrl("file:///etc/passwd"));
        assertFalse(ArtFetch.isHttpUrl("/t/p/w500/x.jpg"));
        assertFalse(ArtFetch.isHttpUrl(null));
    }

    @Test
    public void readCappedStopsAtTheCap() throws Exception {
        assertEquals(100, ArtFetch.readCapped(new ByteArrayInputStream(new byte[100]), 100, 5000).length);
        assertNull(ArtFetch.readCapped(new ByteArrayInputStream(new byte[101]), 100, 5000));
    }
}
