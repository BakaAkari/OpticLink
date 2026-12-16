package io.github.bakaakari.lumixlink.service

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Publishes finished downloads to `DCIM/LumixLink` (JPG / RW2 / MP4). */
object MediaPublisher {
    const val ALBUM = "LumixLink"
    /** MediaStore RELATIVE_PATH of the shared legacy album; per-body albums live below it. */
    val DEFAULT_DIR: String = "${Environment.DIRECTORY_DCIM}/$ALBUM"

    fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "rw2" -> "image/x-panasonic-rw2"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        else -> "application/octet-stream"
    }

    fun publish(ctx: Context, file: File, displayName: String, relativeDir: String = DEFAULT_DIR): Uri? =
        file.inputStream().use { publish(ctx, it, displayName, file.lastModified(), relativeDir, file.length()) }

    fun publish(
        ctx: Context,
        input: InputStream,
        displayName: String,
        modifiedMs: Long = System.currentTimeMillis(),
        relativeDir: String = DEFAULT_DIR,
        expected: Long = -1,
    ): Uri? {
        val mime = mimeFor(displayName)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return publishLegacy(ctx, input, displayName, mime, relativeDir, expected)
        val resolver = ctx.contentResolver
        val collection = if (mime.startsWith("video/")) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            put(MediaStore.MediaColumns.DATE_MODIFIED, modifiedMs / 1000)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull()
            // Some MediaProvider builds refuse the RW2 mime in Images; Files accepts it in DCIM.
            ?: resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("MediaStore insert failed for $displayName")
        try {
            val copied = resolver.openOutputStream(uri)?.use { out -> input.copyTo(out, 256 * 1024) } ?: throw IOException("no output stream")
            if (copied <= 0 || (expected >= 0 && copied != expected)) throw IOException("Incomplete media")
            resolver.openFileDescriptor(uri, "r")?.use { fd ->
                if (fd.statSize >= 0 && fd.statSize != copied) throw IOException("Incomplete media")
            } ?: throw IOException("Unreadable media")
            if (resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) != 1)
                throw IOException("Media not published")
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun publishLegacy(ctx: Context, input: InputStream, name: String, mime: String, relativeDir: String, expected: Long): Uri? {
        val dir = File(Environment.getExternalStorageDirectory(), relativeDir.trim('/'))
        dir.mkdirs()
        var out = File(dir, name)
        var suffix = 0
        while (!out.createNewFile()) {
            suffix++
            out = File(dir, "${name.substringBeforeLast('.')} ($suffix).${name.substringAfterLast('.')}")
        }
        try {
            val copied = out.outputStream().use { input.copyTo(it, 256 * 1024) }
            if (copied <= 0 || copied != out.length() || (expected >= 0 && copied != expected)) throw IOException("Incomplete media")
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        MediaScannerConnection.scanFile(ctx, arrayOf(out.path), arrayOf(mime), null)
        return Uri.fromFile(out)
    }
}
