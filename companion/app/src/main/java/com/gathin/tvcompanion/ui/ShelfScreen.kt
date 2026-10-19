package com.gathin.tvcompanion.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gathin.tvcompanion.bridge.ShelfItem
import com.gathin.tvcompanion.tv.TvLink

/**
 * The TV's "continue watching" shelf, in the bridge's order: cover, title, subtitle and how far in,
 * when the length is known. A tap reopens the item on the TV through the Remote service; while that
 * is not connected nothing opens and [onRemoteOffline] says so.
 */
@Composable
fun ShelfScreen(link: TvLink, onRemoteOffline: () -> Unit) {
    val shelf by link.bridge.shelf.collectAsStateWithLifecycle()
    val apps by link.bridge.apps.collectAsStateWithLifecycle()
    val labels = remember(apps) { apps.associate { it.pkg to it.label } }
    val view = LocalView.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(160.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // No item keys: nothing on the wire promises unique ones, and a repeated key would crash the grid.
        items(shelf) { item ->
            ShelfCard(item, Shelf.title(item, labels), link) {
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (!link.openShelfItem(item)) onRemoteOffline()
            }
        }
    }
}

/** What a shelf card says besides its cover. */
internal object Shelf {

    /** The item's own title; for one without (VK names none), its app's name from [labels], else its package. */
    fun title(item: ShelfItem, labels: Map<String, String>): String =
        item.title?.takeIf { it.isNotBlank() } ?: labels[item.app] ?: item.app

    /** How far in the item was left, 0 to 1; null when its length is not known (a `dur` of 0). */
    fun progress(item: ShelfItem): Float? =
        if (item.dur > 0) (item.pos.toFloat() / item.dur).coerceIn(0f, 1f) else null
}

@Composable
private fun ShelfCard(item: ShelfItem, title: String, link: TvLink, onClick: () -> Unit) {
    val progress = Shelf.progress(item)
    Column(
        Modifier.clip(TileShape).clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(TileShape)) {
            ArtImage(item.art, link, Modifier.matchParentSize())
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp),
                    trackColor = MaterialTheme.colorScheme.outline,
                    strokeCap = StrokeCap.Butt,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            }
        }
        Column(Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            item.subtitle?.takeIf { it.isNotBlank() }?.let {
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
}

private val TileShape = RoundedCornerShape(12.dp)
