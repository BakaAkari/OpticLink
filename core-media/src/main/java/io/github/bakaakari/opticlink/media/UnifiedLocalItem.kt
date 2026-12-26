package io.github.bakaakari.opticlink.media

import android.net.Uri

/** Session-only document selected by the user. No persistent library or URI grants. */
data class UnifiedLocalItem(val id: Long, val uri: Uri, val name: String) {
    val isRaw get() = LocalMediaClassifier.isRaw(name)
    val isVideo get() = LocalMediaClassifier.isVideo(name)
}
