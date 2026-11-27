package com.gathin.tvcompanion.tv

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
import java.util.UUID

/**
 * What the phone remembers about its TV, in the private preferences "tv" (left out of backups):
 * where the TV is, whether its Remote service knows this phone, the bridge's token and pinned
 * certificate fingerprint, what the home Wi-Fi looks like, and how far the setup got. The Remote
 * client key itself is in AndroidKeyStore.
 */
class TvStore(ctx: Context) {

    private val prefs = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)
    private val resolver = ctx.contentResolver

    var host: String?
        get() = prefs.getString(HOST, null)
        set(value) = prefs.edit { putString(HOST, value) }

    var tvName: String?
        get() = prefs.getString(TV_NAME, null)
        set(value) = prefs.edit { putString(TV_NAME, value) }

    /** This phone to the bridge; made once. */
    val phoneId: String by lazy {
        prefs.getString(PHONE_ID, null) ?: UUID.randomUUID().toString().also { prefs.edit { putString(PHONE_ID, it) } }
    }

    /** The name the user gave the phone, else its model; the bridge and the TV's Remote service show it. */
    val phoneName: String
        get() = Settings.Global.getString(resolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL

    var remotePaired: Boolean
        get() = prefs.getBoolean(REMOTE_PAIRED, false)
        set(value) = prefs.edit { putBoolean(REMOTE_PAIRED, value) }

    val bridgeToken: String?
        get() = prefs.getString(BRIDGE_TOKEN, null)

    /** SHA-256 of the bridge's certificate, pinned when the bridge paired the phone. */
    val bridgeFingerprint: String?
        get() = prefs.getString(BRIDGE_FINGERPRINT, null)

    fun saveBridge(token: String, fingerprint: String) = prefs.edit {
        putString(BRIDGE_TOKEN, token)
        putString(BRIDGE_FINGERPRINT, fingerprint)
    }

    /** The bridge no longer takes the token; the pinned certificate stays. */
    fun forgetBridgeToken() = prefs.edit { remove(BRIDGE_TOKEN) }

    /** Token and pinned certificate both: the next connection pairs with the bridge from scratch. */
    fun forgetBridge() = prefs.edit {
        remove(BRIDGE_TOKEN)
        remove(BRIDGE_FINGERPRINT)
    }

    /** Both pairings are done; the setup may still have its last step to show ([setupFinished]). */
    val isSetUp: Boolean
        get() = host != null && remotePaired && bridgeToken != null

    /**
     * The user has been through the setup's last step, the background one, whatever they allowed
     * there. Until then the app opens on that step again, however it was left.
     */
    var setupFinished: Boolean
        get() = prefs.getBoolean(SETUP_FINISHED, false)
        set(value) = prefs.edit { putBoolean(SETUP_FINISHED, value) }

    /** The "TV" tile is in quick settings; the remote stops offering to add it. */
    var tileAdded: Boolean
        get() = prefs.getBoolean(TILE_ADDED, false)
        set(value) = prefs.edit { putBoolean(TILE_ADDED, value) }

    /**
     * What the home Wi-Fi looked like when the bridge last let the phone in over it, so that it is
     * known again after a reconnect or a restart; see [TvLink.isHomeWifi].
     */
    var homeWifi: WifiIdentity?
        get() = prefs.getString(HOME_WIFI, null)?.let(WifiIdentity::decode)
        set(value) = prefs.edit { if (value == null) remove(HOME_WIFI) else putString(HOME_WIFI, value.encode()) }

    private companion object {
        const val HOST = "host"
        const val TV_NAME = "tv_name"
        const val PHONE_ID = "phone_id"
        const val REMOTE_PAIRED = "remote_paired"
        const val BRIDGE_TOKEN = "bridge_token"
        const val BRIDGE_FINGERPRINT = "bridge_fingerprint"
        const val SETUP_FINISHED = "setup_finished"
        const val TILE_ADDED = "tile_added"
        const val HOME_WIFI = "home_wifi"
    }
}
