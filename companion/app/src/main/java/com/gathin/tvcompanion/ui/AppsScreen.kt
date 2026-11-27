package com.gathin.tvcompanion.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.flowWithLifecycle
import com.gathin.tvcompanion.bridge.AppItem
import com.gathin.tvcompanion.bridge.BridgeClient
import com.gathin.tvcompanion.tv.TvLink

/**
 * The TV's apps as a grid of banners, by name, as the bridge lists them. A tap launches the app on
 * the TV through the Remote service; while that is not connected nothing opens and
 * [onRemoteOffline] says so.
 */
@Composable
fun AppsScreen(link: TvLink, onRemoteOffline: () -> Unit) {
    val apps by link.bridge.apps.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(link, lifecycle) {
        // The list is asked for each time the screen comes up with the bridge in, and again each time
        // the bridge lets the phone back in while it is up: a request made while the phone is out is dropped.
        link.bridge.link.flowWithLifecycle(lifecycle).collect {
            if (it == BridgeClient.Link.HOME) link.bridge.requestApps()
        }
    }
    val view = LocalView.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(160.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // No item keys: nothing on the wire promises unique ones, and a repeated key would crash the grid.
        items(apps) { app ->
            AppTile(app, link) {
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (!link.openApp(app.pkg)) onRemoteOffline()
            }
        }
    }
}

/** The app's 16:9 banner and its name; an app with only an icon shows it whole, on the surface colour. */
@Composable
private fun AppTile(app: AppItem, link: TvLink, onClick: () -> Unit) {
    Column(
        Modifier.clip(TileShape).clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ArtImage(app.art, link, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(TileShape), ContentScale.Fit)
        Text(
            app.label,
            Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val TileShape = RoundedCornerShape(12.dp)
