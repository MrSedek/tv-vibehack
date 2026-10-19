package com.gathin.tvcompanion.remote

import com.gathin.tvcompanion.remote.proto.RemoteAppLinkLaunchRequest
import com.gathin.tvcompanion.remote.proto.RemoteConfigure
import com.gathin.tvcompanion.remote.proto.RemoteDeviceInfo
import com.gathin.tvcompanion.remote.proto.RemoteDirection
import com.gathin.tvcompanion.remote.proto.RemoteEditInfo
import com.gathin.tvcompanion.remote.proto.RemoteImeBatchEdit
import com.gathin.tvcompanion.remote.proto.RemoteImeObject
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import com.gathin.tvcompanion.remote.proto.RemoteKeyInject
import com.gathin.tvcompanion.remote.proto.RemoteMessage
import com.gathin.tvcompanion.remote.proto.RemotePingResponse
import com.gathin.tvcompanion.remote.proto.RemoteSetActive

/**
 * This phone's side of the command channel (port 6466), as androidtvremote2's RemoteProtocol speaks it:
 * answers the TV's configure, set-active and ping messages, passes on what the TV reports, and turns keys,
 * text and app links into messages. [host] owns the connection; its read thread calls [onMessage], the UI
 * the rest, so every method holds the session's lock.
 */
class RemoteSession(private val host: Host) {

    interface Host {
        /** Writes [m] to the TV. */
        fun send(m: RemoteMessage)
        /** The TV is ready for commands; [isOn] says whether its screen is on. Comes again when that changes. */
        fun started(isOn: Boolean)
        /** The app in front on the TV. */
        fun currentApp(pkg: String)
        /** The TV's volume as it reports it; a stick that leaves volume to HDMI-CEC reports 0 of 0. */
        fun volume(level: Int, max: Int, muted: Boolean)
    }

    /** [FEATURES] less what the TV said it lacks. */
    private var active = FEATURES
    /** The counters of the TV's last IME batch edit; a text edit has to carry them back. */
    private var imeCounter = 0
    private var fieldCounter = 0

    @Synchronized
    fun onMessage(m: RemoteMessage) {
        when {
            m.hasRemoteConfigure() -> {
                active = FEATURES and m.remoteConfigure.code1
                host.send(message().setRemoteConfigure(RemoteConfigure.newBuilder().setCode1(active).setDeviceInfo(DEVICE_INFO)).build())
            }
            m.hasRemoteSetActive() ->
                host.send(message().setRemoteSetActive(RemoteSetActive.newBuilder().setActive(active)).build())
            m.hasRemoteImeKeyInject() -> host.currentApp(m.remoteImeKeyInject.appInfo.appPackage)
            m.hasRemoteImeBatchEdit() -> {
                imeCounter = m.remoteImeBatchEdit.imeCounter
                fieldCounter = m.remoteImeBatchEdit.fieldCounter
            }
            m.hasRemoteSetVolumeLevel() -> with(m.remoteSetVolumeLevel) { host.volume(volumeLevel, volumeMax, volumeMuted) }
            m.hasRemoteStart() -> host.started(m.remoteStart.started)
            m.hasRemotePingRequest() ->
                host.send(message().setRemotePingResponse(RemotePingResponse.newBuilder().setVal1(m.remotePingRequest.val1)).build())
        }
    }

    @Synchronized
    fun key(code: RemoteKeyCode, direction: RemoteDirection = RemoteDirection.SHORT) =
        host.send(message().setRemoteKeyInject(RemoteKeyInject.newBuilder().setKeyCode(code).setDirection(direction)).build())

    /**
     * Puts [value] into the focused text field on the TV, as one IME edit with the TV's counters. Start and
     * end both point at the last character, as androidtvremote2 sends them, counted in UTF-16 units because
     * the TV's Java counts that way. [value] must not be empty.
     */
    @Synchronized
    fun text(value: String) {
        require(value.isNotEmpty()) { "text cannot be empty" }
        val cursor = value.length - 1
        val edit = RemoteEditInfo.newBuilder()
            .setInsert(1)
            .setTextFieldStatus(RemoteImeObject.newBuilder().setStart(cursor).setEnd(cursor).setValue(value))
        host.send(message().setRemoteImeBatchEdit(
            RemoteImeBatchEdit.newBuilder().setImeCounter(imeCounter).setFieldCounter(fieldCounter).addEditInfo(edit)).build())
    }

    /** Asks the TV to open [uri], an app's deep link. */
    @Synchronized
    fun link(uri: String) =
        host.send(message().setRemoteAppLinkLaunchRequest(RemoteAppLinkLaunchRequest.newBuilder().setAppLink(uri)).build())

    private fun message() = RemoteMessage.newBuilder()

    companion object {
        /** Ping, key, IME, power, volume and app link: what androidtvremote2 asks for, without voice. */
        const val FEATURES = 615

        private val DEVICE_INFO: RemoteDeviceInfo = RemoteDeviceInfo.newBuilder()
            .setUnknown1(1)
            .setUnknown2("1")
            .setPackageName("atvremote")
            .setAppVersion("1.0.0")
            .build()
    }
}
