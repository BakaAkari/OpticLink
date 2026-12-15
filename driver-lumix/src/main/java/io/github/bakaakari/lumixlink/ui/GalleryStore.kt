package io.github.bakaakari.lumixlink.ui

import io.github.bakaakari.lumixlink.protocol.MediaItem

/** In-memory snapshot of the currently filtered gallery so PhotoViewerActivity can swipe smoothly. */
object GalleryStore {
    @Volatile
    var items: List<MediaItem> = emptyList()
}
