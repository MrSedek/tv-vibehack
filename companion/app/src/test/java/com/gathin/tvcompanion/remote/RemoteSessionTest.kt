package com.gathin.tvcompanion.remote

import com.gathin.tvcompanion.remote.proto.RemoteAppInfo
import com.gathin.tvcompanion.remote.proto.RemoteConfigure
import com.gathin.tvcompanion.remote.proto.RemoteDirection
import com.gathin.tvcompanion.remote.proto.RemoteImeBatchEdit
import com.gathin.tvcompanion.remote.proto.RemoteImeKeyInject
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import com.gathin.tvcompanion.remote.proto.RemoteMessage
import com.gathin.tvcompanion.remote.proto.RemotePingRequest
import com.gathin.tvcompanion.remote.proto.RemoteSetActive
import com.gathin.tvcompanion.remote.proto.RemoteSetVolumeLevel
import com.gathin.tvcompanion.remote.proto.RemoteStart
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteSessionTest {
    private class Host : RemoteSession.Host {
        val sent = mutableListOf<RemoteMessage>()
        var on: Boolean? = null; var app: String? = null; var volume: Triple<Int, Int, Boolean>? = null
        override fun send(m: RemoteMessage) { sent += m }
        override fun started(isOn: Boolean) { on = isOn }
        override fun currentApp(pkg: String) { app = pkg }
        override fun volume(level: Int, max: Int, muted: Boolean) { volume = Triple(level, max, muted) }
    }
    private val host = Host()
    private val s = RemoteSession(host)
    private fun tv(build: RemoteMessage.Builder.() -> Unit) = s.onMessage(RemoteMessage.newBuilder().apply(build).build())
    private fun configure(code1: Int) = tv { remoteConfigure = RemoteConfigure.newBuilder().setCode1(code1).build() }

    @Test fun configureRepliesWithTheFeaturesBothSidesHave() {
        configure(639)   // what the stick sends
        val c = host.sent.single().remoteConfigure
        assertEquals(615, c.code1)
        assertEquals(1, c.deviceInfo.unknown1); assertEquals("1", c.deviceInfo.unknown2)
        assertEquals("atvremote", c.deviceInfo.packageName); assertEquals("1.0.0", c.deviceInfo.appVersion)
    }
    @Test fun configureDropsFeaturesTheTvLacks() { configure(0b11); assertEquals(0b11, host.sent.single().remoteConfigure.code1) }
    @Test fun setActiveRepliesWithTheActiveFeatures() {
        configure(639); tv { remoteSetActive = RemoteSetActive.getDefaultInstance() }
        assertEquals(615, host.sent.last().remoteSetActive.active)
    }
    @Test fun answersPings() {
        tv { remotePingRequest = RemotePingRequest.newBuilder().setVal1(7).build() }
        assertEquals(7, host.sent.single().remotePingResponse.val1)
    }
    @Test fun startReportsWhetherTheTvIsOn() { tv { remoteStart = RemoteStart.newBuilder().setStarted(false).build() }; assertEquals(false, host.on) }
    @Test fun volumeIsPassedOnAsIs() {
        tv { remoteSetVolumeLevel = RemoteSetVolumeLevel.newBuilder().setVolumeMax(0).setVolumeLevel(0).build() }
        assertEquals(Triple(0, 0, false), host.volume)
    }
    @Test fun imeKeyInjectTellsTheCurrentApp() {
        tv { remoteImeKeyInject = RemoteImeKeyInject.newBuilder().setAppInfo(RemoteAppInfo.newBuilder().setAppPackage("ru.astroapps.hdrezka").build()).build() }
        assertEquals("ru.astroapps.hdrezka", host.app)
    }
    @Test fun textUsesTheCountersTheTvSent() {
        tv { remoteImeBatchEdit = RemoteImeBatchEdit.newBuilder().setImeCounter(5).setFieldCounter(7).build() }
        s.text("привет")
        val e = host.sent.single().remoteImeBatchEdit
        assertEquals(5, e.imeCounter); assertEquals(7, e.fieldCounter)
        val info = e.getEditInfo(0)
        assertEquals(1, info.insert)
        assertEquals(5, info.textFieldStatus.start); assertEquals(5, info.textFieldStatus.end)
        assertEquals("привет", info.textFieldStatus.value)
    }
    @Test fun keyIsAShortPressByDefault() {
        s.key(RemoteKeyCode.KEYCODE_DPAD_UP)
        val k = host.sent.single().remoteKeyInject
        assertEquals(RemoteKeyCode.KEYCODE_DPAD_UP, k.keyCode); assertEquals(RemoteDirection.SHORT, k.direction)
    }
    @Test fun linkIsAnAppLinkLaunch() {
        s.link("tvbridge://open?app=org.jellyfin.androidtv")
        assertEquals("tvbridge://open?app=org.jellyfin.androidtv", host.sent.single().remoteAppLinkLaunchRequest.appLink)
    }
}
