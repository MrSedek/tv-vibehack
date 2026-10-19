package com.gathin.tvcompanion.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.gathin.tvcompanion.tv.TvLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/**
 * The bridge's picture [id], a cover or an app's banner, fitted into [modifier]'s bounds by
 * [contentScale]. Until it comes, and if it doesn't, the bounds show the surface colour. The bridge
 * sends none larger than 320 px, so it is decoded as it is.
 */
@Composable
fun ArtImage(id: String?, link: TvLink, modifier: Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val image by produceState<ImageBitmap?>(null, id, link) {
        // The state outlives a change of id; the old picture must not stand in for the new one.
        value = null
        if (id == null) return@produceState
        // A cached picture comes at once, bridge or not. Asking for one while the phone is not in
        // gives nothing, so until it has come it is asked for again whenever the bridge's link changes.
        link.bridge.link.collectLatest {
            if (value != null) return@collectLatest
            val jpeg = link.bridge.art(id) ?: return@collectLatest
            value = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap() }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        image?.let { Image(it, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = contentScale) }
    }
}
