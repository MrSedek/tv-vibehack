package com.gathin.tvcompanion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.gathin.tvcompanion.remote.ClientIdentity
import com.gathin.tvcompanion.service.TvLinkService

/**
 * Debug only: breaks the phone's pairings on purpose and stops or starts the link service, so the
 * error cases can be walked from adb. One action per broadcast:
 *
 *     adb shell am broadcast -n com.gathin.tvcompanion/.DebugReceiver -a com.gathin.tvcompanion.DEBUG --es forget remote
 *     adb shell am broadcast -n com.gathin.tvcompanion/.DebugReceiver -a com.gathin.tvcompanion.DEBUG --es pin bogus
 *     adb shell am broadcast -n com.gathin.tvcompanion/.DebugReceiver -a com.gathin.tvcompanion.DEBUG --es service stop
 *     adb shell am broadcast -n com.gathin.tvcompanion/.DebugReceiver -a com.gathin.tvcompanion.DEBUG --es service start
 *
 * `forget remote` deletes the Remote client key, as if the TV had been reset; `pin bogus` pins the
 * bridge to a certificate it does not have. Both restart the service, so the link comes up again
 * with the change. The release service is not exported, so `am stopservice` can't reach it; `service`
 * does that instead.
 */
class DebugReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val app = ctx.applicationContext
        when {
            intent.getStringExtra(EXTRA_FORGET) == "remote" -> {
                ClientIdentity.forget()
                Log.i(TAG, "debug: forgot the remote client key")
                restart(app)
            }
            intent.getStringExtra(EXTRA_PIN) == "bogus" -> {
                val store = CompanionApp.link.store
                val token = store.bridgeToken
                if (token == null) {
                    Log.i(TAG, "debug: no bridge token, nothing to pin")
                    return
                }
                store.saveBridge(token, BOGUS_PIN)
                Log.i(TAG, "debug: pinned the bridge to a bogus certificate")
                restart(app)
            }
            intent.getStringExtra(EXTRA_SERVICE) == "stop" -> {
                app.stopService(Intent(app, TvLinkService::class.java))
                Log.i(TAG, "debug: service stopped")
            }
            intent.getStringExtra(EXTRA_SERVICE) == "start" -> TvLinkService.start(app, "debug")
            else -> Log.i(TAG, "debug: nothing to do for ${intent.extras?.keySet()}")
        }
    }

    /**
     * Stops the link service, which closes both connections, and starts it again. The stop and the
     * start reach the app in this order, so the new service finds the link down and brings it up.
     */
    private fun restart(app: Context) {
        app.stopService(Intent(app, TvLinkService::class.java))
        TvLinkService.start(app, "debug")
    }

    private companion object {
        const val TAG = "TvCompanion"
        const val ACTION = "com.gathin.tvcompanion.DEBUG"
        const val EXTRA_FORGET = "forget"
        const val EXTRA_PIN = "pin"
        const val EXTRA_SERVICE = "service"
        val BOGUS_PIN = "0".repeat(64)
    }
}
