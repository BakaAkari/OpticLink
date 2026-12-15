package pl.mwgo.ffsync

import android.content.Context
import android.location.Location
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Persistent offline GPS track recorder and pure-Kotlin timestamp interpolation engine.
 *
 * Records low-power `(timestampMs, lat, lon, alt?, accuracy)` fixes to `filesDir/track.csv`,
 * automatically prunes points older than [KEEP_MS] (14 days), interpolates photo positions
 * within [BRACKET_MS] (15 min) or falls back to a single nearest fix within [NEAR_MS] (5 min),
 * and exports standard GPX 1.1 files.
 */
object LocationTrack {

    data class Fix(
        val time: Long,
        val latitude: Double,
        val longitude: Double,
        val altitude: Double = Double.NaN,
        val accuracy: Float = 0f,
    ) {
        val hasAltitude: Boolean get() = !altitude.isNaN() && altitude.isFinite()
    }

    private const val FILE = "track.csv"
    /** Retain 14 days of track points before automatic expiry pruning. */
    const val KEEP_MS = 14L * 24 * 3600_000L
    private const val PRUNE_EVERY_MS = 3600_000L
    /** Fixes closer together than this are coalesced. */
    private const val MIN_SPACING_MS = 5_000L
    /** Single-side nearest fallback window (5 minutes). */
    const val NEAR_MS = 5 * 60_000L
    /** Linear interpolation window between bracketing fixes (15 minutes). */
    const val BRACKET_MS = 15 * 60_000L

    private var lastTime = 0L
    private var lastPrune = 0L

    /** Optional main-thread or UI observer invoked when a new point is persisted. */
    @Volatile
    var onTrackChanged: (() -> Unit)? = null

    fun add(context: Context, fix: Location): Boolean {
        if (!fix.hasAccuracy() || fix.accuracy > FujifilmGeo.MAX_ACCURACY_M) return false
        val point = Fix(
            time = fix.time,
            latitude = fix.latitude,
            longitude = fix.longitude,
            altitude = if (fix.hasAltitude()) fix.altitude else Double.NaN,
            accuracy = fix.accuracy,
        )
        return addFix(context, point)
    }

    fun addFix(context: Context, fix: Fix): Boolean {
        if (fix.time <= 0L || !fix.latitude.isFinite() || !fix.longitude.isFinite()) return false
        val added = synchronized(this) {
            if (abs(fix.time - lastTime) < MIN_SPACING_MS) return@synchronized false
            lastTime = fix.time
            val line = formatCsvLine(fix) + "\n"
            runCatching {
                val file = File(context.filesDir, FILE)
                file.appendText(line)
                val now = System.currentTimeMillis()
                if (now - lastPrune > PRUNE_EVERY_MS) {
                    lastPrune = now
                    val kept = pruneLines(file.readLines(), now)
                    file.writeText(kept.joinToString("") { "$it\n" })
                }
                true
            }.getOrDefault(false)
        }
        if (added) onTrackChanged?.invoke()
        return added
    }

    /** All unexpired fixes sorted by timestamp ascending. */
    fun all(context: Context, nowMs: Long = System.currentTimeMillis()): List<Fix> = synchronized(this) {
        runCatching {
            val file = File(context.filesDir, FILE)
            if (!file.exists()) return@runCatching emptyList()
            val raw = file.readLines()
            val kept = pruneLines(raw, nowMs)
            if (kept.size < raw.size) {
                file.writeText(kept.joinToString("") { "$it\n" })
            }
            kept.mapNotNull(::parseCsvLine).sortedBy { it.time }
        }.getOrDefault(emptyList())
    }

    /** Number of unexpired recorded track points. */
    fun count(context: Context, nowMs: Long = System.currentTimeMillis()): Int = synchronized(this) {
        runCatching {
            val file = File(context.filesDir, FILE)
            if (!file.exists()) return@runCatching 0
            val cutoff = nowMs - KEEP_MS
            file.useLines { seq ->
                seq.count { line ->
                    val ts = line.substringBefore(',').toLongOrNull() ?: 0L
                    ts >= cutoff
                }
            }
        }.getOrDefault(0)
    }

    /** The fixes within [BRACKET_MS] of [time]. */
    fun around(context: Context, time: Long): List<Fix> = synchronized(this) {
        runCatching {
            File(context.filesDir, FILE).takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { line ->
                val fix = parseCsvLine(line) ?: return@mapNotNull null
                if (abs(fix.time - time) > BRACKET_MS) return@mapNotNull null
                fix
            }
        }.getOrDefault(emptyList())
    }

    /** Clears the persisted track log. */
    fun clear(context: Context) {
        synchronized(this) {
            lastTime = 0L
            runCatching { File(context.filesDir, FILE).delete() }
        }
        onTrackChanged?.invoke()
    }

    /**
     * Exports all recorded track points as a standard GPX 1.1 XML file inside
     * `cacheDir/shared/` ready for sharing via [FileProvider] (`ShareExport.uriFor`).
     * Returns null if there are no recorded points.
     */
    fun exportGpxFile(context: Context): File? {
        val fixes = all(context)
        if (fixes.isEmpty()) return null
        val gpx = toGpx(fixes)
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val out = File(dir, "fuji-link-track-$stamp.gpx")
        out.writeText(gpx, Charsets.UTF_8)
        return out
    }

    // region Pure Kotlin engine (unit-tested)

    fun formatCsvLine(fix: Fix): String {
        val altStr = if (fix.hasAltitude) String.format(Locale.US, "%.1f", fix.altitude) else ""
        return String.format(
            Locale.US,
            "%d,%.7f,%.7f,%s,%.1f",
            fix.time,
            fix.latitude,
            fix.longitude,
            altStr,
            fix.accuracy,
        )
    }

    fun parseCsvLine(line: String): Fix? {
        val parts = line.trim().split(',')
        if (parts.size < 3) return null
        val time = parts[0].toLongOrNull() ?: return null
        val lat = parts[1].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        val lon = parts[2].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        val alt = parts.getOrNull(3)?.takeIf { it.isNotBlank() }?.toDoubleOrNull() ?: Double.NaN
        val acc = parts.getOrNull(4)?.takeIf { it.isNotBlank() }?.toFloatOrNull() ?: 0f
        return Fix(time, lat, lon, alt, acc)
    }

    fun pruneLines(lines: List<String>, nowMs: Long, keepMs: Long = KEEP_MS): List<String> {
        val cutoff = nowMs - keepMs
        return lines.filter { line ->
            val ts = line.substringBefore(',').toLongOrNull() ?: 0L
            ts >= cutoff
        }
    }

    /**
     * Resolves a photo's coordinates at [time] from [fixes]:
     * 1. Exact timestamp match returns that fix directly.
     * 2. Bracketing fixes both within [BRACKET_MS] (15 min) are linearly interpolated
     *    (latitude, longitude, and optional altitude).
     * 3. Otherwise, a single nearest fix within [NEAR_MS] (5 min) is returned as fallback.
     * 4. Returns null if no fix falls within these bounds.
     */
    fun placeAt(fixes: List<Fix>, time: Long): Fix? {
        if (fixes.isEmpty()) return null
        var before: Fix? = null
        var after: Fix? = null
        for (fix in fixes) {
            if (fix.time == time) return fix
            if (fix.time < time) {
                val delta = time - fix.time
                if (delta <= BRACKET_MS && (before == null || fix.time > before.time)) {
                    before = fix
                }
            } else {
                val delta = fix.time - time
                if (delta <= BRACKET_MS && (after == null || fix.time < after.time)) {
                    after = fix
                }
            }
        }
        if (before != null && after != null && after.time > before.time) {
            val ratio = (time - before.time).toDouble() / (after.time - before.time)
            val alt = when {
                before.hasAltitude && after.hasAltitude ->
                    before.altitude + (after.altitude - before.altitude) * ratio
                before.hasAltitude -> before.altitude
                after.hasAltitude -> after.altitude
                else -> Double.NaN
            }
            return Fix(
                time = time,
                latitude = before.latitude + (after.latitude - before.latitude) * ratio,
                longitude = before.longitude + (after.longitude - before.longitude) * ratio,
                altitude = alt,
                accuracy = maxOf(before.accuracy, after.accuracy),
            )
        }
        return listOfNotNull(before, after)
            .filter { abs(it.time - time) <= NEAR_MS }
            .minByOrNull { abs(it.time - time) }
    }

    /** Serializes [fixes] to a standards-compliant GPX 1.1 document (UTC ISO-8601 timestamps). */
    fun toGpx(fixes: List<Fix>, name: String = "Fuji Link Track"): String {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val escapedName = name
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        return buildString(fixes.size * 110 + 256) {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<gpx version=\"1.1\" creator=\"Fuji Link\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            append("  <trk>\n")
            append("    <name>").append(escapedName).append("</name>\n")
            append("    <trkseg>\n")
            for (fix in fixes.sortedBy { it.time }) {
                append(String.format(Locale.US, "      <trkpt lat=\"%.7f\" lon=\"%.7f\">", fix.latitude, fix.longitude))
                if (fix.hasAltitude) {
                    append(String.format(Locale.US, "<ele>%.1f</ele>", fix.altitude))
                }
                append("<time>").append(iso.format(Date(fix.time))).append("</time>")
                append("</trkpt>\n")
            }
            append("    </trkseg>\n")
            append("  </trk>\n")
            append("</gpx>\n")
        }
    }

    // endregion
}
