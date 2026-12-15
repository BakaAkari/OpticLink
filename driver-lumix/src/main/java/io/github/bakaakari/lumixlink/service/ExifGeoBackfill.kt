package io.github.bakaakari.lumixlink.service

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import io.github.bakaakari.lumixlink.protocol.GpsTrack
import io.github.bakaakari.lumixlink.protocol.InterpolatedFix
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Automatic & batch EXIF GPS backfill engine using [GpsTrackStore].
 * Strict rule: NEVER overwrites existing camera GPS coordinates.
 */
object ExifGeoBackfill {

    fun isJpegName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext == "jpg" || ext == "jpeg"
    }

    /** Backfills a local JPEG file in-place if it lacks GPS coordinates and a track fix matches. */
    fun backfillFile(file: File, store: GpsTrackStore): Boolean {
        if (!store.hasPoints() || !file.exists() || !isJpegName(file.name)) return false
        return runCatching {
            val exif = ExifInterface(file.absolutePath)
            applyIfMissing(exif, store)
        }.getOrDefault(false)
    }

    /**
     * Scans `DCIM/LumixLink` JPEGs in MediaStore and backfills missing EXIF GPS tags.
     * Returns `(backfilledCount, scannedCount)`.
     */
    fun backfillAlbum(context: Context, store: GpsTrackStore): Pair<Int, Int> {
        if (!store.hasPoints()) return 0 to 0
        var scanned = 0
        var updated = 0
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
        )
        val (selection, args) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Images.Media.MIME_TYPE} = ?" to
                arrayOf("%${Environment.DIRECTORY_DCIM}/${MediaPublisher.ALBUM}%", "image/jpeg")
        } else {
            "${MediaStore.Images.Media.MIME_TYPE} = ?" to arrayOf("image/jpeg")
        }
        resolver.query(collection, projection, selection, args, null)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            while (c.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, c.getLong(idCol))
                scanned++
                val ok = runCatching {
                    resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                        val exif = ExifInterface(pfd.fileDescriptor)
                        applyIfMissing(exif, store)
                    } ?: false
                }.getOrDefault(false)
                if (ok) updated++
            }
        }
        return updated to scanned
    }

    private fun applyIfMissing(exif: ExifInterface, store: GpsTrackStore): Boolean {
        // Strict rule: never overwrite camera-written GPS tags
        if (exif.latLong != null) return false
        val dt = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            ?: return false
        val offset = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_OFFSET_TIME)
        val ts = GpsTrack.parseExifDateTimeMs(dt, offset) ?: return false
        val fix = store.interpolate(ts) ?: return false
        writeFix(exif, fix, ts)
        exif.saveAttributes()
        return true
    }

    private fun writeFix(exif: ExifInterface, fix: InterpolatedFix, timestampMs: Long) {
        exif.setLatLong(fix.lat, fix.lon)
        fix.alt?.let { exif.setAltitude(it) }
        val utc = TimeZone.getTimeZone("UTC")
        val dateFmt = SimpleDateFormat("yyyy:MM:dd", Locale.US).apply { timeZone = utc }
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = utc }
        val d = Date(timestampMs)
        exif.setAttribute(ExifInterface.TAG_GPS_DATESTAMP, dateFmt.format(d))
        exif.setAttribute(ExifInterface.TAG_GPS_TIMESTAMP, timeFmt.format(d))
    }
}
