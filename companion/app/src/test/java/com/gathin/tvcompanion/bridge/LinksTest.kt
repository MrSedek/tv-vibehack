package com.gathin.tvcompanion.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class LinksTest {
    @Test fun shelfKeyRoundTripsThroughUrlDecoder() {
        val key = "org.smarttube.beta|t:C++ & Rust: 1+1=2? 100% да 🎬"
        val encoded = Links.openKey(key).removePrefix("tvbridge://open?k=")
        assertTrue(Links.openKey(key).startsWith("tvbridge://open?k="))
        for (c in listOf('+', ' ', '&', '=', '?', '|')) assertFalse("raw $c", encoded.contains(c))
        assertEquals(key, URLDecoder.decode(encoded, "UTF-8"))   // what TrampolineLink does on the TV
    }
    @Test fun pairLinkCarriesTheNonce() = assertEquals("tvbridge://pair?n=00ff", Links.pair("00ff"))
    @Test fun appLinkCarriesThePackage() = assertEquals("tvbridge://open?app=org.jellyfin.androidtv", Links.openApp("org.jellyfin.androidtv"))
    @Test fun packageOfAKey() = assertEquals("org.smarttube.beta", Links.packageOf("org.smarttube.beta|id:aqz-KE-bpKQ"))
}
