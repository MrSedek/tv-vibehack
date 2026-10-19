package com.gathin.tvcompanion.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.gathin.tvcompanion.CompanionApp
import com.gathin.tvcompanion.tv.Presence
import com.gathin.tvcompanion.tv.WifiWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * After the phone starts or the app is updated: asks again to be woken when Wi-Fi comes up, and
 * starts the link service if the phone is home, the TV on or not.
 */
class StartReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        val reason = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> "boot"
            Intent.ACTION_MY_PACKAGE_REPLACED -> "update"
            else -> return
        }
        WifiWatch.registerWakeups(ctx)
        startIfHome(ctx, reason, null)
    }
}

/** A Wi-Fi network came up ([WifiWatch.registerWakeups]): starts the link service if it is the home one. */
class WifiUpReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        startIfHome(ctx, "wifi", intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK, Network::class.java))
    }
}

/**
 * Starts the link service for [reason] if the app is set up and [HomeProbe] finds the phone home
 * over [network]: the bridge answers, or the TV is in standby on the home Wi-Fi, where the service
 * waits for it asleep, so the card comes by itself once the TV is on and plays. The probe runs
 * past onReceive, the bridge getting [PROBE_LIMIT_MS] of it.
 */
private fun BroadcastReceiver.startIfHome(ctx: Context, reason: String, network: Network?) {
    if (!CompanionApp.link.store.isSetUp) return
    val app = ctx.applicationContext
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
        try {
            when (HomeProbe.probe(app, network, PROBE_LIMIT_MS)) {
                Presence.HOME -> {
                    Log.i(TAG, "probe $reason: home")
                    TvLinkService.start(app, reason)
                }
                Presence.ASLEEP -> {
                    Log.i(TAG, "probe $reason: asleep")
                    TvLinkService.start(app, reason, asleep = true)
                }
                else -> Log.i(TAG, "probe $reason: not home")
            }
        } finally {
            pending.finish()
        }
    }
}

/** With the look at the home Wi-Fi after it, well inside the ten seconds a receiver gets. */
private const val PROBE_LIMIT_MS = 9_000L
private const val TAG = "TvCompanion"
