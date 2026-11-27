package com.gathin.tvcompanion.bridge

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class BridgeWireTest {
    @Test fun unpairedHelloHasNoTokenKeyAtAll() {
        val o = JSONObject(BridgeWire.hello("p-1", "Galaxy S26", token = null))
        assertEquals("hello", o.getString("t")); assertEquals(1, o.getInt("v")); assertEquals("p-1", o.getString("id"))
        assertFalse(o.has("token"))
    }
    @Test fun pairedHelloCarriesTheToken() = assertEquals("ab", JSONObject(BridgeWire.hello("p-1", "Galaxy", "ab")).getString("token"))
    @Test fun seekCarriesMs() {
        val o = JSONObject(BridgeWire.ctl(Ctl("seek", 42_000)))
        assertEquals("ctl", o.getString("t")); assertEquals("seek", o.getString("a")); assertEquals(42_000L, o.getLong("ms"))
    }
    @Test fun pauseHasNoMs() = assertFalse(JSONObject(BridgeWire.ctl(Ctl("pause"))).has("ms"))
    @Test fun getArtCarriesTheId() {
        val o = JSONObject(BridgeWire.get("art", "0123456789abcdef"))
        assertEquals("get", o.getString("t")); assertEquals("art", o.getString("what")); assertEquals("0123456789abcdef", o.getString("id"))
    }
    @Test fun tvSaysTheTvIsOn() {
        val o = JSONObject(BridgeWire.tv(true))
        assertEquals("tv", o.getString("t")); assertEquals(true, o.getBoolean("on"))
    }
    @Test fun parsesTvOff() = assertEquals(FromBridge.Tv(false), BridgeWire.parse("""{"t":"tv","on":false}"""))
    @Test fun tvWithoutABooleanIsDropped() = assertNull(BridgeWire.parse("""{"t":"tv","on":"no"}"""))
    @Test fun linesStaySingleLine() = assertFalse(BridgeWire.hello("p-1", "Galaxy\n\"S26\"", null).contains('\n'))
    @Test fun parsesNowPlaying() {
        val m = BridgeWire.parse("""{"t":"now","state":"playing","app":"org.smarttube.beta","label":"SmartTube","title":"Big Buck Bunny","pos":10000,"dur":600000,"speed":1.0,"art":"0123456789abcdef","can":["pause","seek"]}""")
        assertEquals(FromBridge.Now(NowInfo("playing", "org.smarttube.beta", "SmartTube", "Big Buck Bunny", null,
            10_000, 600_000, 1f, "0123456789abcdef", setOf("pause", "seek"))), m)
    }
    @Test fun aKeyPlayerSaysSo() {
        val m = BridgeWire.parse("""{"t":"now","state":"paused","app":"ru.astroapps.hdrezka","label":"HDrezka","pos":0,"dur":0,"speed":0,"can":["pause","skip"],"keys":true}""")
        assertEquals(true, (m as FromBridge.Now).info.keys); assertEquals(setOf("pause", "skip"), m.info.can)
    }
    @Test fun idleNowHasOnlyTheState() = assertEquals(FromBridge.Now(NowInfo.IDLE), BridgeWire.parse("""{"t":"now","state":"idle"}"""))
    @Test fun parsesArt() {
        val m = BridgeWire.parse("""{"t":"art","id":"0123456789abcdef","data":"/9j/"}""") as FromBridge.Art
        assertEquals("0123456789abcdef", m.id); assertArrayEquals(byteArrayOf(-1, -40, -1), m.jpeg)
    }
    @Test fun parsesShelfAndApps() {
        assertEquals(FromBridge.Shelf(listOf(ShelfItem("org.smarttube.beta|id:x", "org.smarttube.beta", "A", null, 5, 10, null))),
            BridgeWire.parse("""{"t":"shelf","items":[{"key":"org.smarttube.beta|id:x","app":"org.smarttube.beta","title":"A","pos":5,"dur":10}]}"""))
        assertEquals(FromBridge.Apps(listOf(AppItem("org.jellyfin.androidtv", "Jellyfin", "fedcba9876543210"))),
            BridgeWire.parse("""{"t":"apps","items":[{"pkg":"org.jellyfin.androidtv","label":"Jellyfin","art":"fedcba9876543210"}]}"""))
    }
    @Test fun parsesSimpleMessages() {
        assertEquals(FromBridge.Welcome, BridgeWire.parse("""{"t":"welcome"}"""))
        assertEquals(FromBridge.Pong, BridgeWire.parse("""{"t":"pong"}"""))
        assertEquals(FromBridge.Nonce("00ff"), BridgeWire.parse("""{"t":"pair","nonce":"00ff"}"""))
        assertEquals(FromBridge.Paired("ab"), BridgeWire.parse("""{"t":"paired","token":"ab"}"""))
        assertEquals(FromBridge.Err("busy"), BridgeWire.parse("""{"t":"err","code":"busy"}"""))
    }
    @Test fun ignoresUnknownAndMalformedLines() {
        assertNull(BridgeWire.parse("""{"t":"later"}""")); assertNull(BridgeWire.parse("not json"))
    }
    @Test fun readLineSplitsOnNewlines() {
        val input = "a\r\nб\n".byteInputStream()
        assertEquals("a", BridgeWire.readLine(input)); assertEquals("б", BridgeWire.readLine(input)); assertNull(BridgeWire.readLine(input))
    }
    @Test fun readLineRefusesHugeLines() {
        assertThrows(IOException::class.java) { BridgeWire.readLine(ByteArray(BridgeWire.MAX_LINE + 1) { 'a'.code.toByte() }.inputStream()) }
    }
}
