package com.gathin.tvcompanion.ui

import android.graphics.BitmapFactory
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gathin.tvcompanion.R
import com.gathin.tvcompanion.bridge.Ctl
import com.gathin.tvcompanion.player.Mirror
import com.gathin.tvcompanion.player.Playback
import com.gathin.tvcompanion.player.PlayerMapping
import com.gathin.tvcompanion.tv.TvLink
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * What the TV plays, while it plays anything: cover, title, subtitle and where it is, with play/pause
 * and, when the player seeks, 10 s back and forward. The buttons go to the bridge.
 */
@Composable
fun NowCard(link: TvLink) {
    val m by link.mirror.collectAsStateWithLifecycle()
    if (m.playback == Playback.IDLE) return
    val position = rememberPosition(m)
    val seek = "seek" in m.can
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Cover(m.artId, link, Modifier.width(128.dp).aspectRatio(16f / 9f))
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.title.orEmpty(), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    m.subtitle?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Progress(position, m.durationMs)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                if (seek) CardButton(R.drawable.ic_back10, R.string.cd_back10) { link.bridge.control(Ctl("skip", -PlayerMapping.SKIP_MS)) }
                // Buffering wants to play, as on the card in the Now Bar.
                if (m.playback == Playback.PAUSED) {
                    CardButton(R.drawable.ic_play, R.string.cd_play) { link.bridge.control(Ctl("toggle")) }
                } else {
                    CardButton(R.drawable.ic_pause, R.string.cd_pause) { link.bridge.control(Ctl("toggle")) }
                }
                if (seek) CardButton(R.drawable.ic_forward10, R.string.cd_forward10) { link.bridge.control(Ctl("skip", PlayerMapping.SKIP_MS)) }
            }
        }
    }
}

/** Where the TV's player is: [Mirror.positionMs] moved on at [Mirror.speed] since [m] came, worked out every [TICK_MS]. */
@Composable
private fun rememberPosition(m: Mirror): Long {
    val since = remember(m) { SystemClock.elapsedRealtime() }
    var now by remember(m) { mutableLongStateOf(since) }
    LaunchedEffect(m) {
        while (m.speed > 0f) {
            delay(TICK_MS)
            now = SystemClock.elapsedRealtime()
        }
    }
    val position = m.positionMs + ((now - since) * m.speed).toLong()
    return if (m.durationMs > 0) position.coerceIn(0, m.durationMs) else position.coerceAtLeast(0)
}

/** A bar when the length is known (a [durationMs] of 0 means it is not), and the times under it. */
@Composable
private fun Progress(positionMs: Long, durationMs: Long) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (durationMs > 0) {
            LinearProgressIndicator(
                progress = { positionMs.toFloat() / durationMs },
                modifier = Modifier.fillMaxWidth(),
                trackColor = MaterialTheme.colorScheme.outline,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        }
        Row(Modifier.fillMaxWidth()) {
            Text(clock(positionMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            if (durationMs > 0) {
                Text(clock(durationMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CardButton(@DrawableRes icon: Int, @StringRes description: Int, onClick: () -> Unit) {
    val view = LocalView.current
    IconButton(
        onClick = {
            onClick()
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        },
        modifier = Modifier.size(56.dp),
    ) {
        Icon(painterResource(icon), contentDescription = stringResource(description), modifier = Modifier.size(32.dp))
    }
}

/** The cover [id] from the bridge, cut to the card's 16:9; black until it comes, and if it doesn't. */
@Composable
private fun Cover(id: String?, link: TvLink, modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null, id) {
        value = null
        val jpeg = id?.let { link.bridge.art(it) } ?: return@produceState
        value = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap() }
    }
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.background)) {
        image?.let { Image(it, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
    }
}

/** 1:05 or 1:02:03. */
private fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) {
        String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    } else {
        String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }
}

/** How often the shown position moves on. */
private const val TICK_MS = 500L
