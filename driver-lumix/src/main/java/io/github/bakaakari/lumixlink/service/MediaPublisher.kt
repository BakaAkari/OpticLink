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

    fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "rw2" -> "image/x-panasonic-rw2"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        else -> "application/octet-stream"
    }

    fun publish(ctx: Context, file: File, displayName: String): Uri? =
        file.inputStream().use { publish(ctx, it, displayName, file.lastModified()) }

    fun publish(ctx: Context, input: InputStream, displayName: String, modifiedMs: Long = System.currentTimeMillis()): Uri? {
        val mime = mimeFor(displayName)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return publishLegacy(ctx, input, displayName, mime)
        val resolver = ctx.contentResolver
        val collection = if (mime.startsWith("video/")) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/$ALBUM")
            put(MediaStore.MediaColumns.DATE_MODIFIED, modifiedMs / 1000)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull()
            // Some MediaProvider builds refuse the RW2 mime in Images; Files accepts it in DCIM.
            ?: resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("MediaStore insert failed for $displayName")
        try {
            resolver.openOutputStream(uri)?.use { out -> input.copyTo(out, 256 * 1024) } ?: throw IOException("no output stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun publishLegacy(ctx: Context, input: InputStream, name: String, mime: String): Uri? {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), ALBUM)
        dir.mkdirs()
        val out = File(dir, name)
        out.outputStream().use { input.copyTo(it, 256 * 1024) }
        MediaScannerConnection.scanFile(ctx, arrayOf(out.path), arrayOf(mime), null)
        return Uri.fromFile(out)
    }
}
