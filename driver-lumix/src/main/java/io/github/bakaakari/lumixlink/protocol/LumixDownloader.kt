package io.github.bakaakari.lumixlink.protocol

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException

data class DownloadProgress(val bytes: Long, val total: Long, val mbPerSec: Double) {
    val fraction: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/**
 * Streaming downloader with `Range` + `If-Range` resume. Partial data lives in
 * `<dest>.part`, the server validator (ETag or Last-Modified) in `<dest>.validator`.
 * Publishing to MediaStore is done by `service.MediaPublisher`.
 */
class LumixDownloader(
    private val opener: UrlOpener = UrlOpener.DEFAULT,
    private val bufferSize: Int = 256 * 1024,
    private val log: (String) -> Unit = {},
) {
    fun partFile(dest: File) = File(dest.path + ".part")
    fun validatorFile(dest: File) = File(dest.path + ".validator")

    fun download(
        url: String,
        dest: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (DownloadProgress) -> Unit = {},
    ): File {
        dest.parentFile?.mkdirs()
        val part = partFile(dest)
        val validatorFile = validatorFile(dest)
        val existing = if (part.exists()) part.length() else 0L
        val validator = if (existing > 0 && validatorFile.exists()) validatorFile.readText().trim().ifEmpty { null } else null

        val conn = opener.open(URL(url)) as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 15000
        conn.useCaches = false
        conn.setRequestProperty("Accept-Encoding", "identity")
        if (existing > 0 && validator != null) {
            conn.setRequestProperty("Range", "bytes=$existing-")
            conn.setRequestProperty("If-Range", validator)
        }
        try {
            val code = conn.responseCode
            val append = code == HttpURLConnection.HTTP_PARTIAL && existing > 0 && validator != null
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("HTTP $code for $url")
            }
            val newValidator = conn.getHeaderField("ETag") ?: conn.getHeaderField("Last-Modified")
            val rangeTotal = if (code == HttpURLConnection.HTTP_PARTIAL) {
                val range = validatedRange(conn.getHeaderField("Content-Range"), existing)
                if (!append || range == null || (newValidator != null && newValidator != validator)) {
                    validatorFile.delete()
                    throw IOException("Inconsistent resume response")
                }
                range
            } else null

            val start = if (append) existing else 0L
            val length = conn.contentLengthLong
            val total = rangeTotal ?: if (length >= 0) start + length else -1L
            if (append) log("Resume $url from $start") else if (existing > 0) log("Restart $url (validator changed)")

            val t0 = System.nanoTime()
            var got = start
            var lastReport = 0L
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    // Change the validator only after truncating a stale partial.
                    if (newValidator != null) validatorFile.writeText(newValidator) else validatorFile.delete()
                    val buf = ByteArray(bufferSize)
                    while (true) {
                        if (isCancelled()) throw CancellationException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        got += n
                        val now = System.nanoTime()
                        if (now - lastReport > 150_000_000L) {
                            lastReport = now
                            onProgress(DownloadProgress(got, total, speed(got - start, now - t0)))
                        }
                    }
                }
            }
            if (got == 0L || total >= 0 && got != total) throw IOException("Short read $got/$total")
            onProgress(DownloadProgress(got, if (total >= 0) total else got, speed(got - start, System.nanoTime() - t0)))
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) throw IOException("Cannot rename ${part.name}")
            validatorFile.delete()
            return dest
        } finally {
            conn.disconnect()
        }
    }

    private fun speed(bytes: Long, nanos: Long): Double =
        if (nanos <= 0) 0.0 else bytes / 1_048_576.0 / (nanos / 1e9)
}

internal fun validatedRange(header: String?, offset: Long): Long? {
    val fields = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)
        .matchEntire(header?.trim() ?: return null)?.groupValues ?: return null
    val total = fields[3].toLongOrNull() ?: return null
    return total.takeIf { offset > 0 && offset < total && fields[1].toLongOrNull() == offset &&
        fields[2].toLongOrNull() == total - 1 }
}
