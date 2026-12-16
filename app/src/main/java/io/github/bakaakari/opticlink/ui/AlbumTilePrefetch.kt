package io.github.bakaakari.opticlink.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.bakaakari.lumixlink.CameraSession
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.protocol.MediaItem
import io.github.bakaakari.lumixlink.ui.ThumbLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Warm small thumbnails only. Leave a loader slot for scrolling and pause in the viewer. */
@Composable
internal fun WarmAlbumTiles(items: List<MediaItem>, session: CameraSession?, importing: Boolean) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current.applicationContext
    val camera = LumixHub.activeCamera?.id ?: return
    if (session == null || importing || items.isEmpty()) return
    LaunchedEffect(owner, camera, session, items) {
        val loader = ThumbLoader(context, camera)
        var next = 0
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(850)
            while (next < items.size) {
                coroutineContext.ensureActive()
                if (LumixHub.session.value !== session || camera != LumixHub.activeCamera?.id ||
                    session.mode != "play") break
                if (LumixHub.downloads.isActive) {
                    delay(500)
                    continue
                }
                val item = items[next]
                if (item.thumbUrl != null && loader.cached(item) == null) {
                    loader.tile(item, session.opener)
                    delay(65)
                }
                next++
            }
        }
    }
}
