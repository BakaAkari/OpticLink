package pl.mwgo.ffsync

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Automatically backfills missing GPS EXIF tags on imported JPEGs from the phone's
 * offline [LocationTrack], while strictly preserving any GPS coordinates already
 * written by the camera.
 */
object PhotoPlace {

    enum class Result {
        TAGGED,
        ALREADY_TAGGED,
        NO_TIMESTAMP,
        NO_TRACK_MATCH,
        ERROR,
    }

    data class BackfillSummary(
        val scanned: Int,
        val tagged: Int,
        val alreadyTagged: Int,
        val noMatch: Int,
    )

    /**
     * On a worker thread: writes GPSLatitude, GPSLongitude, GPSAltitude (if present),
     * GPSDateStamp, and GPSTimeStamp into the JPEG at [uri] ONLY when the file has
     * no existing GPS coordinates and [LocationTrack] resolves a fix for its capture time.
     *
     * Strictly never overwrites existing camera GPS metadata.
     */
    fun correct(
        context: Context,
        uri: Uri,
        name: String,
        preloadedTrack: List<LocationTrack.Fix>? = null,
    ): Result = runCatching {
        val (hasExistingGps, taken) = context.contentResolver.openInputStream(uri)?.use { stream ->
            val exif = ExifInterface(stream)
            (exif.latLong != null) to captureTime(exif)
        } ?: return Result.ERROR

        // Never overwrite valid GPS coordinates already stamped by the camera.
        if (hasExistingGps) return Result.ALREADY_TAGGED
        if (taken == null) return Result.NO_TIMESTAMP

        val candidates = preloadedTrack ?: LocationTrack.around(context, taken)
        val place = LocationTrack.placeAt(candidates, taken) ?: return Result.NO_TRACK_MATCH

        val written = context.contentResolver.openFileDescriptor(uri, "rw")?.use { descriptor ->
            val exif = ExifInterface(descriptor.fileDescriptor)
            if (exif.latLong != null) return@use false
            exif.setLatLong(place.latitude, place.longitude)
            if (place.hasAltitude) {
                exif.setAltitude(place.altitude)
            }
            val utc = TimeZone.getTimeZone("UTC")
            val date = Date(place.time)
            exif.setAttribute(
                ExifInterface.TAG_GPS_DATESTAMP,
                SimpleDateFormat("yyyy:MM:dd", Locale.US).apply { timeZone = utc }.format(date),
            )
            exif.setAttribute(
                ExifInterface.TAG_GPS_TIMESTAMP,
                SimpleDateFormat("HH'/1,'mm'/1,'ss'/1'", Locale.US).apply { timeZone = utc }.format(date),
            )
            exif.saveAttributes()
            true
        } ?: false

        if (!written) return Result.ALREADY_TAGGED
        GeoLog.add(
            context,
            "Geotagged $name from offline track: %.5f, %.5f".format(Locale.US, place.latitude, place.longitude),
        )
        Result.TAGGED
    }.onFailure {
        GeoLog.add(context, "Could not geotag $name: $it")
    }.getOrDefault(Result.ERROR)

    /**
     * Scans all locally downloaded JPEGs in the active camera gallery and backfills
     * missing GPS EXIF metadata from the persisted offline track.
     */
    fun backfillLocal(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): BackfillSummary {
        val app = context.applicationContext
        val track = LocationTrack.all(app)
        val jpegs = CameraPhotos.photos(app).filter { it.uri != null && !it.isRaw && !it.isVideo }
        if (track.isEmpty() || jpegs.isEmpty()) {
            return BackfillSummary(scanned = jpegs.size, tagged = 0, alreadyTagged = 0, noMatch = jpegs.size)
        }
        var tagged = 0
        var already = 0
        var noMatch = 0
        jpegs.forEachIndexed { index, photo ->
            val uri = photo.uri ?: return@forEachIndexed
            when (correct(app, uri, photo.filename, preloadedTrack = track)) {
                Result.TAGGED -> tagged++
                Result.ALREADY_TAGGED -> already++
                Result.NO_TIMESTAMP, Result.NO_TRACK_MATCH, Result.ERROR -> noMatch++
            }
            onProgress(index + 1, jpegs.size)
        }
        return BackfillSummary(
            scanned = jpegs.size,
            tagged = tagged,
            alreadyTagged = already,
            noMatch = noMatch,
        )
    }

    /** DateTimeOriginal with its OffsetTimeOriginal; device timezone when the camera omitted offset. */
    internal fun captureTime(exif: ExifInterface): Long? {
        val local = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            ?: return null
        val offset = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_OFFSET_TIME)
        return parse(local, offset)
    }

    internal fun parse(
        local: String,
        offset: String?,
        defaultZone: TimeZone = TimeZone.getDefault(),
    ): Long? = runCatching {
        val zone = offset?.trim()
            ?.takeIf { Regex("[+-]\\d{2}:\\d{2}").matches(it) }
            ?.let { TimeZone.getTimeZone("GMT$it") }
            ?: defaultZone
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
            isLenient = false
            timeZone = zone
        }.parse(local.trim())!!.time
    }.getOrNull()

    /** "2026:11:08" and "9/1,3/1,27/1", or "09:03:27" as some writers put it. */
    internal fun gpsTime(date: String, time: String): Long? = runCatching {
        val parts = time.split(',', ':').map { part ->
            val (top, bottom) = (part.split('/') + "1").let { it[0].trim().toDouble() to it[1].trim().toDouble() }
            top / bottom
        }
        val (hours, minutes, seconds) = parts
        val day = SimpleDateFormat("yyyy:MM:dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(date)!!.time
        day + ((hours * 3600 + minutes * 60 + seconds) * 1000).toLong()
    }.getOrNull()
}
