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

    @Test
    public void parsesAppWithUrl() {
        TrampolineLink l = TrampolineLink.parse(
                "tvbridge://open?app=org.jellyfin.androidtv&url=https%3A%2F%2Fexample.com%2Fv%3Fid%3D1");
        assertEquals(TrampolineLink.Kind.OPEN_APP_URL, l.kind);
        assertEquals("org.jellyfin.androidtv", l.value);
        assertEquals("https://example.com/v?id=1", l.extra);
        assertEquals("http://example.com/", TrampolineLink.parse("tvbridge://open?app=a.b&url=http%3A%2F%2Fexample.com%2F").extra);
    }

    @Test
    public void rejectsAUrlThatIsNotHttp() {
        assertNull(TrampolineLink.parse("tvbridge://open?app=a.b&url=file%3A%2F%2F%2Fsdcard%2Fx"));
        assertNull(TrampolineLink.parse("tvbridge://open?app=a.b&url=intent%3A%2F%2Fx"));
        assertNull(TrampolineLink.parse("tvbridge://open?app=a.b&url=example.com"));
        assertNull(TrampolineLink.parse("tvbridge://open?app=a.b&url="));
    }

    @Test
    public void parsesAppWithSearch() {
        TrampolineLink l = TrampolineLink.parse("tvbridge://open?app=com.vk.tv&search=%D0%93%D0%B0%D0%BD%D0%BD%D0%B8%D0%B1%D0%B0%D0%BB");
        assertEquals(TrampolineLink.Kind.OPEN_APP_SEARCH, l.kind);
        assertEquals("com.vk.tv", l.value);
        assertEquals("Ганнибал", l.extra);
    }

    @Test
    public void rejectsBadSearchOrExtras() {
        assertNull(TrampolineLink.parse("tvbridge://open?app=a.b&search="));
        assertNull(TrampolineLink.parse("tvbridge://open?app=a.b&search=" + "x".repeat(201)));
        assertEquals("x".repeat(200), TrampolineLink.parse("tvbridge://open?app=a.b&search=" + "x".repeat(200)).extra);
        assertNull(TrampolineLink.parse("tvbridge://open?app=a.b&search=x&url=https%3A%2F%2Fe.com"));
        assertNull(TrampolineLink.parse("tvbridge://open?app=a.b&other=x"));
        assertNull(TrampolineLink.parse("tvbridge://open?k=abc&search=x"));
    }
}
