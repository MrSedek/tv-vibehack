package com.gathin.tvcompanion.tv

import com.gathin.tvcompanion.remote.RemoteClient.State
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import org.junit.Assert.assertEquals
import org.junit.Test

class TvPowerTest {
    @Test fun withoutTheRemoteServiceThereIsNoPowerKey() {
        assertEquals(TvPower.UNAVAILABLE, tvPower(State.Off, tvOn = true))
        assertEquals(TvPower.UNAVAILABLE, tvPower(State.Connecting, tvOn = false))
        assertEquals(TvPower.UNAVAILABLE, tvPower(State.Unpaired, tvOn = null))
    }
    @Test fun theBridgeSaysWhenTheTvIsOff() = assertEquals(TvPower.OFF, tvPower(State.Ready(isOn = true), tvOn = false))
    @Test fun aStickWithItsScreenOffMeansTheTvIsOff() = assertEquals(TvPower.OFF, tvPower(State.Ready(isOn = false), tvOn = null))
    @Test fun aScreenOnIsOnUnlessTheBridgeSaysOtherwise() {
        assertEquals(TvPower.ON, tvPower(State.Ready(isOn = true), tvOn = true))
        assertEquals(TvPower.ON, tvPower(State.Ready(isOn = true), tvOn = null))
    }
    // An awake stick turns the TV on with Home (One Touch Play); a sleeping one with the power key, which wakes it.
    @Test fun theKeyThatTurnsTheTvOn() {
        assertEquals(RemoteKeyCode.KEYCODE_HOME, turnOnKey(State.Ready(isOn = true)))
        assertEquals(RemoteKeyCode.KEYCODE_POWER, turnOnKey(State.Ready(isOn = false)))
    }
}
