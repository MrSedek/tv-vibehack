package com.gathin.tvcompanion.bridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeSessionTest {
    private class Host : BridgeSession.Host {
        val sent = mutableListOf<String>(); val links = mutableListOf<String>(); var linkOk = true
        var token: String? = null; var tokenForgotten = false; var hungUp: String? = null
        var welcomed = false; var now: NowInfo? = null; var tvOn: Boolean? = null
        override fun send(line: String) { sent += line }
        override fun openLink(uri: String) = linkOk.also { links += uri }
        override fun paired(token: String) { this.token = token }
        override fun forgetToken() { tokenForgotten = true }
        override fun hangUp(reason: String) { hungUp = reason }
        override fun welcomed() { welcomed = true }
        override fun now(info: NowInfo) { now = info }
        override fun shelf(items: List<ShelfItem>) {}
        override fun apps(items: List<AppItem>) {}
        override fun art(id: String, jpeg: ByteArray) {}
        override fun tv(on: Boolean) { tvOn = on }
    }
    private val nonce = "0123456789abcdef0123456789abcdef"
    private var clock = 0L
    private val host = Host()
    private fun session(token: String?) = BridgeSession(BridgeSession.Credentials("p-1", "Galaxy", token), host) { clock }.apply { start() }
    private fun hellos() = host.sent.count { JSONObject(it).getString("t") == "hello" }
    private fun pings() = host.sent.count { JSONObject(it).getString("t") == "ping" }

    @Test fun unpairedHelloCarriesNoToken() { session(null); assertFalse(JSONObject(host.sent.single()).has("token")) }
    @Test fun nonceIsOpenedThroughTheRemoteService() {
        session(null).onLine("""{"t":"pair","nonce":"$nonce"}""")
        assertEquals(listOf("tvbridge://pair?n=$nonce"), host.links)
    }
    @Test fun pairedTokenIsKeptThenWelcomed() {
        val s = session(null)
        s.onLine("""{"t":"pair","nonce":"$nonce"}"""); s.onLine("""{"t":"paired","token":"ab"}"""); s.onLine("""{"t":"welcome"}""")
        assertEquals("ab", host.token); assertTrue(host.welcomed)
    }
    @Test fun pairingThatNeverCompletesHangsUp() {
        val s = session(null)
        s.onLine("""{"t":"pair","nonce":"$nonce"}""")
        clock = 19_999; s.tick(); assertNull(host.hungUp)
        clock = 20_000; s.tick(); assertEquals("pairing timed out", host.hungUp)
        assertEquals(1, hellos())
    }
    @Test fun remoteDownHangsUpAtOnce() {
        host.linkOk = false
        session(null).onLine("""{"t":"pair","nonce":"$nonce"}""")
        assertEquals("remote not connected", host.hungUp)
    }
    @Test fun revokedPhoneForgetsTokenAndHangsUp() {
        session("ab").onLine("""{"t":"err","code":"unauthorized"}""")
        assertTrue(host.tokenForgotten); assertEquals("unauthorized", host.hungUp)
    }
    @Test fun tvReachesTheHost() { session("ab").onLine("""{"t":"tv","on":false}"""); assertEquals(false, host.tvOn) }
    @Test fun busyBridgeHangsUp() { session("ab").onLine("""{"t":"err","code":"busy"}"""); assertEquals("busy", host.hungUp) }
    @Test fun noSessionTurnsTheCardIdle() {
        session("ab").onLine("""{"t":"err","code":"no_session"}""")
        assertEquals(NowInfo.IDLE, host.now)
    }
    @Test fun helloGoesOutOnce() { session(null).start(); assertEquals(1, hellos()) }
    @Test fun pairedPhoneIgnoresANonce() {
        session("ab").onLine("""{"t":"pair","nonce":"$nonce"}""")
        assertEquals(emptyList<String>(), host.links)
    }
    @Test fun nothingAfterHangingUp() {
        val s = session(null)
        s.onLine("""{"t":"pair","nonce":"$nonce"}""")
        clock = 20_000; s.tick(); host.hungUp = null
        clock = 80_000; s.tick(); s.onLine("""{"t":"welcome"}""")
        assertNull(host.hungUp); assertEquals(0, pings()); assertFalse(host.welcomed)
    }
    @Test fun pingsEveryMinute() {
        val s = session("ab")
        clock = 59_999; s.tick(); assertEquals(0, pings())
        clock = 60_000; s.tick(); assertEquals(1, pings())
        clock = 119_999; s.tick(); assertEquals(1, pings())
        clock = 120_000; s.tick(); assertEquals(2, pings())
    }
}
