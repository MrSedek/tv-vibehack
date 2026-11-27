package com.gathin.tvcompanion.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.gathin.tvcompanion.CompanionApp

/** The quiet notification's "Turn on" button: turns the TV on over the link the service keeps up. */
class PowerReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == TURN_ON) CompanionApp.link.turnTvOn()
    }

    companion object {
        const val TURN_ON = "com.gathin.tvcompanion.TURN_TV_ON"
    }
}
