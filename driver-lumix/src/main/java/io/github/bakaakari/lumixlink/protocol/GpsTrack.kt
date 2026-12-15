package io.github.bakaakari.lumixlink.protocol

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure (JVM-testable) offline GPS track model, timestamp interpolation engine,
 * EXIF DateTimeOriginal parser, and GPX 1.1 serializer.
 *
 * Designed as the unified dual-app spec shared with Fuji Link:
 * - Linearly interpolates between bracketing track points within [MAX_BRACKET_GAP_MS] (15 min)
 * - Falls back to single-sided nearest fix within [MAX_NEAREST_GAP_MS] (5 min)
 * - Never fabricates coordinates outside those bounds
 */
data class TrackPoint(
    val timestampMs: Long,
    val lat: Double,
    val lon: Double,
    val alt: Double? = null,
)

data class InterpolatedFix(
    val lat: Double,
    val lon: Double,
    val alt: Double?,
    val deltaMs: Long,
    val interpolated: Boolean,
)

object GpsTrack {
    const val MAX_BRACKET_GAP_MS = 15 * 60_000L
    const val MAX_NEAREST_GAP_MS = 5 * 60_000L
    const val DEFAULT_MIN_INTERVAL_MS = 20_000L
    const val DEFAULT_MIN_DISTANCE_M = 20.0
    const val HEARTBEAT_INTERVAL_MS = 5 * 60_000L
    const val RETENTION_MS = 14L * 24L * 60L * 60L * 1000L

    /**
     * Finds the best GPS fix for [targetMs] from [points].
     * Points need not be pre-sorted, though sorted lists are processed directly.
     */
    fun interpolate(
        points: List<TrackPoint>,
        targetMs: Long,
        maxBracketGapMs: Long = MAX_BRACKET_GAP_MS,
        maxNearestGapMs: Long = MAX_NEAREST_GAP_MS,
    ): InterpolatedFix? {
        if (points.isEmpty()) return null
        val sorted = if (isSorted(points)) points else points.sortedBy { it.timestampMs }

        // Binary search for first point with timestampMs >= targetMs
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid].timestampMs < targetMs) lo = mid + 1 else hi = mid
        }

        // Exact match
        if (lo < sorted.size && sorted[lo].timestampMs == targetMs) {
            val p = sorted[lo]
            return InterpolatedFix(p.lat, p.lon, p.alt, 0L, interpolated = false)
        }

        val before = if (lo > 0) sorted[lo - 1] else null
        val after = if (lo < sorted.size) sorted[lo] else null

        if (before != null && after != null) {
            val span = after.timestampMs - before.timestampMs
            if (span in 1..maxBracketGapMs) {
                val t = (targetMs - before.timestampMs).toDouble() / span.toDouble()
                val lat = before.lat + (after.lat - before.lat) * t
                val lon = interpolateLongitude(before.lon, after.lon, t)
                val alt = when {
                    before.alt != null && after.alt != null -> before.alt + (after.alt - before.alt) * t
                    before.alt != null -> before.alt
                    else -> after.alt
                }
                val nearestDelta = minOf(targetMs - before.timestampMs, after.timestampMs - targetMs)
                return InterpolatedFix(lat, lon, alt, nearestDelta, interpolated = true)
            }
        }

        // Single-sided nearest fallback within maxNearestGapMs
        val candidate = listOfNotNull(before, after)
            .minByOrNull { kotlin.math.abs(it.timestampMs - targetMs) }
            ?: return null
        val delta = kotlin.math.abs(candidate.timestampMs - targetMs)
        return if (delta <= maxNearestGapMs) {
            InterpolatedFix(candidate.lat, candidate.lon, candidate.alt, delta, interpolated = false)
        } else {
            null
        }
    }

    /** Handles antimeridian (±180°) longitude wrap cleanly. */
    private fun interpolateLongitude(lon1: Double, lon2: Double, t: Double): Double {
        var delta = lon2 - lon1
        if (delta > 180.0) delta -= 360.0
        if (delta < -180.0) delta += 360.0
        var res = lon1 + delta * t
        if (res > 180.0) res -= 360.0
        if (res < -180.0) res += 360.0
        return res
    }

    private fun isSorted(points: List<TrackPoint>): Boolean {
        for (i in 1 until points.size) {
            if (points[i].timestampMs < points[i - 1].timestampMs) return false
        }
        return true
    }

    /** Decides whether [candidate] should be appended to the offline track log. */
    fun shouldRecord(
        last: TrackPoint?,
        candidate: TrackPoint,
        minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
        minDistanceMeters: Double = DEFAULT_MIN_DISTANCE_M,
    ): Boolean {
        if (!candidate.lat.isFinite() || !candidate.lon.isFinite()) return false
        if (candidate.lat !in -90.0..90.0 || candidate.lon !in -180.0..180.0) return false
        if (last == null) return true
        val dt = candidate.timestampMs - last.timestampMs
        if (dt <= 0L) return false
        if (dt >= HEARTBEAT_INTERVAL_MS) return true
        if (dt < minIntervalMs) return false
        return distanceMeters(last.lat, last.lon, candidate.lat, candidate.lon) >= minDistanceMeters
    }

    /** Haversine distance in meters. */
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return 2.0 * r * atan2(sqrt(a), sqrt(1.0 - a))
    }

    /**
     * Parses EXIF `DateTimeOriginal` (`"2026:06:15 21:34:10"`) plus optional
     * `OffsetTimeOriginal` (`"+08:00"`, `"-04:00"`, `"Z"`).
     */
    fun parseExifDateTimeMs(
        dateTimeOriginal: String?,
        offsetTimeOriginal: String? = null,
        defaultZone: TimeZone = TimeZone.getDefault(),
    ): Long? {
        val raw = dateTimeOriginal?.trim()?.takeIf { it.length >= 19 } ?: return null
        val zone = parseExifOffset(offsetTimeOriginal) ?: defaultZone
        val fmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
            isLenient = false
            timeZone = zone
        }
        return runCatching { fmt.parse(raw.substring(0, 19))?.time }.getOrNull()
    }

    private fun parseExifOffset(offset: String?): TimeZone? {
        val s = offset?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (s.equals("Z", ignoreCase = true)) return TimeZone.getTimeZone("UTC")
        if (Regex("^[+-]\\d{2}:\\d{2}$").matches(s)) return TimeZone.getTimeZone("GMT$s")
        return null
    }

    /** Removes track points older than [retentionMs] relative to [nowMs]. */
    fun prune(points: List<TrackPoint>, nowMs: Long, retentionMs: Long = RETENTION_MS): List<TrackPoint> {
        val cutoff = nowMs - retentionMs
        return points.filter { it.timestampMs >= cutoff }
    }

    /** Serializes a single point as compact JSONL (no reflection). */
    fun toJsonLine(p: TrackPoint): String = buildString {
        append("{\"t\":").append(p.timestampMs)
        append(",\"lat\":").append(String.format(Locale.US, "%.7f", p.lat))
        append(",\"lon\":").append(String.format(Locale.US, "%.7f", p.lon))
        if (p.alt != null && p.alt.isFinite()) {
            append(",\"alt\":").append(String.format(Locale.US, "%.1f", p.alt))
        }
        append('}')
    }

    private val LINE_RE = Regex(
        """\{"t":(-?\d+),"lat":(-?\d+(?:\.\d+)?),"lon":(-?\d+(?:\.\d+)?)(?:,"alt":(-?\d+(?:\.\d+)?))?\}"""
    )

    fun fromJsonLine(line: String): TrackPoint? {
        val m = LINE_RE.matchEntire(line.trim()) ?: return null
        val t = m.groupValues[1].toLongOrNull() ?: return null
        val lat = m.groupValues[2].toDoubleOrNull() ?: return null
        val lon = m.groupValues[3].toDoubleOrNull() ?: return null
        val alt = m.groupValues[4].takeIf { it.isNotEmpty() }?.toDoubleOrNull()
        return TrackPoint(t, lat, lon, alt)
    }

    /** Exports points as standard GPX 1.1 XML. */
    fun toGpx(points: List<TrackPoint>, trackName: String = "Lumix Link"): String {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val safeName = trackName.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<gpx version=\"1.1\" creator=\"Lumix Link\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            append("  <trk><name>").append(safeName).append("</name><trkseg>\n")
            for (p in points.sortedBy { it.timestampMs }) {
                append("    <trkpt lat=\"")
                    .append(String.format(Locale.US, "%.7f", p.lat))
                    .append("\" lon=\"")
                    .append(String.format(Locale.US, "%.7f", p.lon))
                    .append("\">")
                if (p.alt != null && p.alt.isFinite()) {
                    append("<ele>").append(String.format(Locale.US, "%.1f", p.alt)).append("</ele>")
                }
                append("<time>").append(iso.format(Date(p.timestampMs))).append("</time></trkpt>\n")
            }
            append("  </trkseg></trk>\n</gpx>\n")
        }
    }
}
