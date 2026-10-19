package com.gathin.tvcompanion.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.gathin.tvcompanion.CompanionApp
import com.gathin.tvcompanion.tv.WifiWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * After the phone starts or the app is updated: asks again to be woken when Wi-Fi comes up, and
 * starts the link service if the phone is home.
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

/** A Wi-Fi network came up ([WifiWatch.registerWakeups]): starts the link service if the bridge answers on it. */
class WifiUpReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        startIfHome(ctx, "wifi", intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK, Network::class.java))
    }
}

/**
 * Starts the link service for [reason] if the app is set up and [HomeProbe] finds the bridge over
 * [network]. The probe runs past onReceive, within [PROBE_LIMIT_MS].
 */
private fun BroadcastReceiver.startIfHome(ctx: Context, reason: String, network: Network?) {
    if (!CompanionApp.link.store.isSetUp) return
    val app = ctx.applicationContext
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
        try {
            val home = withTimeoutOrNull(PROBE_LIMIT_MS) { HomeProbe.isHome(app, network) } == true
            Log.i(TAG, "probe $reason: " + if (home) "home" else "not home")
            if (home) TvLinkService.start(app, reason)
        } finally {
            pending.finish()
        }
    }
}

/** Well inside the ten seconds a receiver gets. */
private const val PROBE_LIMIT_MS = 9_000L
private const val TAG = "TvCompanion"
