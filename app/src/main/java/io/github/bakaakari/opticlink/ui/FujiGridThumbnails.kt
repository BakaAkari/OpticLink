package io.github.bakaakari.opticlink.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import pl.mwgo.ffsync.CameraPhotos

/**
 * Compose bridge to the Fujifilm grid pipeline that PhotoViewerActivity drives from its
 * RecyclerView: phone copies first, RAF tiles through the sibling JPEG, camera tiles through
 * [CameraPhotos.thumbnail] with batch/rank so the newest viewport wins the single PTP socket,
 * cancelled when the tile leaves composition.
 */
@Composable
internal fun rememberFujiGridThumbnails(photos: List<CameraPhotos.Photo>, all: List<CameraPhotos.Photo>): FujiGridThumbnails {
    val context = LocalContext.current.applicationContext
    val thumbs = remember(context) { FujiGridThumbnails(context) }
    val siblings = remember(all) { CameraPhotos.previewSiblings(all) }
    thumbs.siblings = siblings
    val ready = CameraPhotos.state is CameraPhotos.State.Ready
    LaunchedEffect(photos, ready) {
        if (ready && photos.isNotEmpty()) {
            CameraPhotos.prefetch(context, photos, siblings, batch = thumbs.renewBatch())
        }
    }
    DisposableEffect(thumbs) { onDispose { thumbs.clear() } }
    return thumbs
}

internal class FujiGridThumbnails(private val context: Context) {

    internal var siblings: Map<String, CameraPhotos.Photo> = emptyMap()

    /** Per-key stamp read by [bitmap] so only the tile whose picture landed recomposes. */
    private val stamps = mutableStateMapOf<String, Long>()

    private val cache = object : LruCache<String, Bitmap>(cacheKb()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            // LruCache calls this outside its lock, possibly off main; state writes go to main.
            if (newValue == null) main.post { stamps.remove(key) }
        }
    }

    private var batch = CameraPhotos.nextPreviewBatch()
    private var lastRequestAt = 0L

    internal fun renewBatch(): Long {
        batch = CameraPhotos.nextPreviewBatch()
        lastRequestAt = SystemClock.uptimeMillis()
        return batch
    }

    /**
     * A tile requested after a quiet gap belongs to a new viewport: a fresh batch outranks
     * every older queued tile, and within it the lower grid index reads first.
     */
    private fun currentBatch(): Long {
        val now = SystemClock.uptimeMillis()
        if (now - lastRequestAt > WAVE_GAP_MS) batch = CameraPhotos.nextPreviewBatch()
        lastRequestAt = now
        return batch
    }

    @Composable
    fun bitmap(photo: CameraPhotos.Photo, index: Int): Bitmap? {
        val key = cacheKey(photo)
        stamps[key]
        val cached = cache.get(key)
        val ready = CameraPhotos.state is CameraPhotos.State.Ready
        DisposableEffect(key, photo.handle, ready, cached == null) {
            val cancel = if (cached == null) request(photo, key, index) else NO_CANCEL
            onDispose { cancel() }
        }
        return cached
    }

    internal fun clear() {
        cache.evictAll()
        stamps.clear()
    }

    private fun request(photo: CameraPhotos.Photo, key: String, index: Int): () -> Unit {
        val cancelled = AtomicBoolean(false)
        val uri = photo.uri
        val siblingUri = siblings[photo.key]?.uri?.takeIf { photo.isRaw }
        if (uri != null || siblingUri != null) {
            decoder.execute {
                if (cancelled.get()) return@execute
                val bitmap = runCatching {
                    when {
                        uri != null && photo.isVideo -> loadLocal(uri)
                        uri != null && photo.isRaw ->
                            siblingUri?.let(::loadLocal) ?: CameraPhotos.rafJpeg(context, uri)?.let(::decodeSampled)
                        uri != null -> loadLocal(uri)
                        else -> siblingUri?.let(::loadLocal)
                    }
                }.getOrNull()
                main.post { if (!cancelled.get() && bitmap != null) deliver(key, bitmap) }
            }
            return { cancelled.set(true) }
        }
        val cancelPtp = CameraPhotos.thumbnail(
            context,
            photo,
            sibling = siblings[photo.key],
            batch = currentBatch(),
            rank = index.coerceAtLeast(0),
        ) { bytes ->
            if (bytes == null || cancelled.get()) return@thumbnail
            decoder.execute {
                if (cancelled.get()) return@execute
                val bitmap = runCatching { decodeSampled(bytes) }.getOrNull()
                main.post { if (!cancelled.get() && bitmap != null) deliver(key, bitmap) }
            }
        }
        return {
            cancelled.set(true)
            cancelPtp()
        }
    }

    private fun deliver(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
        stamps[key] = SystemClock.uptimeMillis()
    }

    private fun loadLocal(uri: Uri): Bitmap? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.loadThumbnail(uri, Size(TILE_SIDE, TILE_SIDE), null)
        } else {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let(::decodeSampled)
        }

    private companion object {
        const val TILE_SIDE = 384
        const val WAVE_GAP_MS = 120L
        val NO_CANCEL: () -> Unit = {}
        val main = Handler(Looper.getMainLooper())
        val decoder = Executors.newFixedThreadPool(2) { Thread(it, "fuji-grid-decode").apply { isDaemon = true } }

        fun cacheKb(): Int = (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt().coerceIn(16 * 1024, 96 * 1024)

        /** Key includes the phone copy so a tile flips from camera preview to local copy after import. */
        fun cacheKey(photo: CameraPhotos.Photo): String = photo.key + "|" + (photo.uri?.toString() ?: "cam")

        fun decodeSampled(bytes: ByteArray): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= TILE_SIDE) sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
}
