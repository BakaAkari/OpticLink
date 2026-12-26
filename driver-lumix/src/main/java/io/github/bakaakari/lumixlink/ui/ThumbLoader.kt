package io.github.bakaakari.lumixlink.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import io.github.bakaakari.lumixlink.protocol.MediaItem
import io.github.bakaakari.lumixlink.protocol.UrlOpener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Grid and pager share decoded tiles, disk previews and in-flight limits. */
class ThumbLoader(context: Context, private val camera: String) {
    private val dir = File(context.cacheDir, "lumix-images")
    data class Preview(val bitmap: Bitmap, val bytes: ByteArray)

    private fun key(item: MediaItem, url: String) =
        listOf(camera, item.id, item.date, item.title, item.originalSize, item.rawSize, url).joinToString("|")

    private fun cacheFile(key: String) = File(dir, MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        .joinToString("") { "%02x".format(it) })

    // Only evict URLs owned by this body's preceding catalogue. Never touch MediaStore.
    suspend fun pruneRemoved(previous: List<MediaItem>, current: List<MediaItem>) = withContext(Dispatchers.IO) {
        fun keys(items: List<MediaItem>) = items.asSequence().flatMap { item ->
            listOfNotNull(item.thumbUrl, item.largeUrl, item.originalUrl).map { key(item, it) }
        }
        val remaining = keys(current).toHashSet()
        for (oldKey in keys(previous)) {
            if (oldKey in remaining) continue
            lock(oldKey).withLock {
                tiles.remove(oldKey)
                cacheFile(oldKey).delete()
            }
        }
    }

    fun cached(item: MediaItem): Bitmap? = (item.thumbUrl ?: item.largeUrl)?.let { tiles.get(key(item, it)) }

    suspend fun tile(item: MediaItem, opener: UrlOpener): Bitmap? {
        cached(item)?.let { return it }
        val url = item.thumbUrl ?: item.largeUrl ?: return null
        val key = key(item, url)
        return withContext(Dispatchers.IO) {
            tileSlots.withPermit {
                lock(key).withLock {
                    tiles.get(key) ?: read(key, url, opener, 384)?.bitmap?.also { tiles.put(key, it) }
                }
            }
        }
    }

    suspend fun preview(item: MediaItem, opener: UrlOpener, allowOriginal: Boolean): Preview? =
        withContext(Dispatchers.IO) {
            // Never prefetch full camera files, RAWs or video streams.
            val original = item.originalUrl?.takeIf { allowOriginal && item.hasJpg &&
                it.substringBefore('?').endsWith(".jpg", true) && item.originalSize <= MAX_BYTES }
            for (url in listOfNotNull(item.largeUrl, original.takeIf { item.largeUrl == null }, item.thumbUrl).distinct()) {
                val k = key(item, url)
                val result = previewSlot.withPermit { lock(k).withLock { read(k, url, opener, 2048) } }
                if (result != null) return@withContext result
            }
            null
        }

    private suspend fun read(key: String, url: String, opener: UrlOpener, edge: Int): Preview? {
        val file = cacheFile(key)
        if (file.isFile) {
            val bytes = runCatching { file.readBytes() }.getOrNull()
            bytes?.let { decode(it, edge) }?.let {
                file.setLastModified(System.currentTimeMillis())
                return Preview(it, bytes)
            }
            file.delete()
        }
        currentCoroutineContext().ensureActive()
        val bytes = try { fetchBytes(url, opener) } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            return null
        }
        val bitmap = decode(bytes, edge) ?: return null
        // Failure to persist a cache entry must not hide a successfully decoded image.
        runCatching {
            dir.mkdirs()
            val tmp = File.createTempFile("img", ".part", dir)
            try {
                tmp.writeBytes(bytes)
                tmp.renameTo(file)
            } finally { tmp.delete() }
            if (writes.incrementAndGet() % 32 == 1 || bytes.size > 4 * 1024 * 1024) trim()
        }
        return Preview(bitmap, bytes)
    }

    private fun trim() {
        val files = dir.listFiles()?.filterNot { it.name.endsWith(".part") } ?: return
        var size = files.sumOf { it.length() }
        if (size <= DISK_LIMIT) return
        for (file in files.sortedBy { it.lastModified() }) {
            val length = file.length()
            if (file.delete()) size -= length
            if (size <= DISK_LIMIT * 3 / 4) break
        }
    }

    companion object {
        private const val MAX_BYTES = 24 * 1024 * 1024
        private const val DISK_LIMIT = 192L * 1024 * 1024
        private val writes = java.util.concurrent.atomic.AtomicInteger()
        private val tiles = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }
        private val tileSlots = Semaphore(2)
        private val previewSlot = Semaphore(1)
        private val locks = Array(64) { Mutex() }
        private fun lock(key: String) = locks[key.hashCode() and 63]
        fun clearMemory() = tiles.evictAll()

        private fun decode(bytes: ByteArray, edge: Int): Bitmap? {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            opts.inJustDecodeBounds = false
            opts.inSampleSize = 1
            while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > edge) opts.inSampleSize *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }

        private suspend fun fetchBytes(url: String, opener: UrlOpener): ByteArray {
            val c = opener.open(URL(url)) as HttpURLConnection
            try {
                c.connectTimeout = 4000
                c.readTimeout = 8000
                if (c.responseCode !in 200..299 || c.contentLengthLong > MAX_BYTES) throw IOException("Image unavailable")
                return c.inputStream.use { input ->
                    val out = ByteArrayOutputStream(c.contentLength.coerceIn(4096, 1024 * 1024))
                    val buffer = ByteArray(32768)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (out.size() + n > MAX_BYTES) throw IOException("Image too large")
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                }
            } finally { c.disconnect() }
        }
    }
}
