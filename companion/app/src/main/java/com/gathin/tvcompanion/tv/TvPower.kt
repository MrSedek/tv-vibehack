package com.gathin.tvcompanion.tv

import com.gathin.tvcompanion.remote.RemoteClient
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode

/** Whether the TV is on, for the power buttons: the tile, the notification's button and the remote. */
enum class TvPower {
    ON,
    /** Off, with its stick still up: the stick's screen is off, or the bridge says the TV went off. */
    OFF,
    /** No key reaches the stick: the Remote service is not connected (away, not paired, stick in standby). */
    UNAVAILABLE,
}

/**
 * The [TvPower] of a TV whose Remote service is [remote] and whose bridge says [tvOn] (null while it
 * has not said). The bridge keeps its stick awake when the TV turns off, so the stick's screen stays
 * on and only the bridge can tell.
 */
fun tvPower(remote: RemoteClient.State, tvOn: Boolean?): TvPower = when {
    remote !is RemoteClient.State.Ready -> TvPower.UNAVAILABLE
    !remote.isOn || tvOn == false -> TvPower.OFF
    else -> TvPower.ON
}

/**
 * The key that turns the TV on over HDMI-CEC (One Touch Play): Home on an awake stick, the power key
 * on one with its screen off, which wakes it.
 */
fun turnOnKey(remote: RemoteClient.State.Ready): RemoteKeyCode =
    if (remote.isOn) RemoteKeyCode.KEYCODE_HOME else RemoteKeyCode.KEYCODE_POWER
