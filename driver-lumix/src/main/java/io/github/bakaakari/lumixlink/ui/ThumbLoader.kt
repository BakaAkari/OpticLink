package io.github.bakaakari.lumixlink.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import io.github.bakaakari.lumixlink.protocol.UrlOpener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Memory + disk thumbnail cache; at most 4 concurrent fetches so the camera is not flooded. */
class ThumbLoader(context: Context) {
    private val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
    private val mem = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private val gate = Semaphore(4)

    fun cached(url: String?): Bitmap? = if (url == null) null else mem.get(url)

    suspend fun loadBitmap(url: String?, opener: UrlOpener): Bitmap? {
        if (url == null) return null
        mem.get(url)?.let { return it }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                mem.get(url)?.let { return@withPermit it }
                fetch(url, opener)
            }
        }
    }

    private fun fetch(url: String, opener: UrlOpener): Bitmap? = runCatching {
        val f = File(dir, sha1(url))
        if (!f.exists()) {
            val bytes = fetchBytes(url, opener)
            f.writeBytes(bytes)
        }
        BitmapFactory.decodeFile(f.path)?.also { mem.put(url, it) }
    }.getOrNull()

    companion object {
        fun fetchBytes(url: String, opener: UrlOpener): ByteArray {
            val c = opener.open(URL(url)) as HttpURLConnection
            c.connectTimeout = 6000
            c.readTimeout = 10000
            try {
                if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
                return c.inputStream.use { it.readBytes() }
            } finally {
                c.disconnect()
            }
        }

        private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
