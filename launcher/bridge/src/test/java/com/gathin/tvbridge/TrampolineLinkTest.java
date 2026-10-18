package com.gathin.tvbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class TrampolineLinkTest {

    @Test
    public void parsesPair() {
        TrampolineLink l = TrampolineLink.parse("tvbridge://pair?n=0123456789abcdef0123456789abcdef");
        assertEquals(TrampolineLink.Kind.PAIR, l.kind);
        assertEquals("0123456789abcdef0123456789abcdef", l.value);
    }

    @Test
    public void rejectsAShortNonce() {
        assertNull(TrampolineLink.parse("tvbridge://pair?n=abc"));
    }

    @Test
    public void decodesTheShelfKey() {
        TrampolineLink l = TrampolineLink.parse("tvbridge://open?k=org.smarttube.beta%7Cid%3AaqzKEbpKQ12");
        assertEquals(TrampolineLink.Kind.OPEN_KEY, l.kind);
        assertEquals("org.smarttube.beta|id:aqzKEbpKQ12", l.value);
    }

    @Test
    public void keepsCyrillicTitleKeys() {
        TrampolineLink l = TrampolineLink.parse("tvbridge://open?k=com.vk.tv%7Ct%3A%D0%9A%D0%BB%D0%B8%D0%BF");
        assertEquals("com.vk.tv|t:Клип", l.value);
    }

    @Test
    public void parsesOpenApp() {
        assertEquals("org.jellyfin.androidtv", TrampolineLink.parse("tvbridge://open?app=org.jellyfin.androidtv").value);
    }

    @Test
    public void rejectsEverythingElse() {
        assertNull(TrampolineLink.parse("https://example.com/?n=0123456789abcdef0123456789abcdef"));
        assertNull(TrampolineLink.parse("tvbridge://other?k=x"));
        assertNull(TrampolineLink.parse("tvbridge://open?k=x&app=y"));
        assertNull(TrampolineLink.parse("tvbridge://open?app=a%20b"));
        assertNull(TrampolineLink.parse("tvbridge://open"));
        assertNull(TrampolineLink.parse("not a uri"));
        assertNull(TrampolineLink.parse(null));
    }
}
