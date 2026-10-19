package com.gathin.tvcompanion.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import com.gathin.tvcompanion.R
import com.gathin.tvcompanion.player.Mirror
import com.gathin.tvcompanion.ui.MainActivity

/**
 * The link service's one notification, [ID], in one of two looks: a quiet one on the channel
 * [LINK] while nothing plays, and a MediaStyle one on [PLAYING] for the media session, which One UI
 * shows as the card in the Now Bar. Both open the app.
 */
class Notifications(private val ctx: Context) {

    /** Brings the app to the front as the launcher would. */
    val open: PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    init {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(LINK, ctx.getString(R.string.channel_link), NotificationManager.IMPORTANCE_MIN).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
            NotificationChannel(PLAYING, ctx.getString(R.string.channel_playing), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        ))
    }

    /** Whether the system shows what is posted: the user has allowed notifications. */
    val allowed: Boolean
        get() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** What the link is doing ([title]: connected, looking, the TV asleep), under the TV's name. */
    fun quiet(title: String, tvName: String?): Notification = NotificationCompat.Builder(ctx, LINK)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentText(tvName)
        .setContentIntent(open)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setOngoing(true)
        .setSilent(true)
        .build()

    /** What the TV plays, as [session] has it; [art] is the cover. */
    @OptIn(UnstableApi::class)
    fun media(session: MediaSession, m: Mirror, art: Bitmap?): Notification = NotificationCompat.Builder(ctx, PLAYING)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(m.title)
        .setContentText(m.subtitle)
        .setLargeIcon(art)
        .setContentIntent(open)
        .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setOngoing(true)
        .setSilent(true)
        .setStyle(MediaStyleNotificationHelper.MediaStyle(session))
        .build()

    companion object {
        const val ID = 1
        const val LINK = "link"
        const val PLAYING = "playing"
    }
}
