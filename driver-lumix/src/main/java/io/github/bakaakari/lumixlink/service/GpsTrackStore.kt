package io.github.bakaakari.lumixlink.service

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import io.github.bakaakari.lumixlink.protocol.GpsTrack
import io.github.bakaakari.lumixlink.protocol.InterpolatedFix
import io.github.bakaakari.lumixlink.protocol.TrackPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Thread-safe persistent JSONL offline GPS track log (`filesDir/gps_track.jsonl`).
 * Auto-prunes entries older than 14 days and exports standard GPX 1.1 files via FileProvider.
 */
class GpsTrackStore(context: Context) {
    private val ctx = context.applicationContext
    private val file = File(ctx.filesDir, "gps_track.jsonl")
    private val lock = Any()
    private val points = ArrayList<TrackPoint>()

    private val _pointCount = MutableStateFlow(0)
    val pointCount: StateFlow<Int> = _pointCount

    init {
        loadAndPrune()
    }

    private fun loadAndPrune() {
        synchronized(lock) {
            points.clear()
            if (file.exists()) {
                runCatching {
                    file.forEachLine { line ->
                        GpsTrack.fromJsonLine(line)?.let { points.add(it) }
                    }
                }
            }
            val now = System.currentTimeMillis()
            val pruned = GpsTrack.prune(points, now)
            if (pruned.size != points.size) {
                points.clear()
                points.addAll(pruned)
                rewriteLocked()
            }
            _pointCount.value = points.size
        }
    }

    fun record(lat: Double, lon: Double, alt: Double?, timestampMs: Long = System.currentTimeMillis()): Boolean {
        val candidate = TrackPoint(timestampMs, lat, lon, alt)
        synchronized(lock) {
            val last = points.lastOrNull()
            if (!GpsTrack.shouldRecord(last, candidate)) return false
            points.add(candidate)
            runCatching { file.appendText(GpsTrack.toJsonLine(candidate) + "\n") }
            _pointCount.value = points.size
            return true
        }
    }

    fun hasPoints(): Boolean = _pointCount.value > 0

    fun snapshot(): List<TrackPoint> = synchronized(lock) { points.toList() }

    fun interpolate(targetMs: Long): InterpolatedFix? {
        val copy = snapshot()
        return GpsTrack.interpolate(copy, targetMs)
    }

    fun exportGpx(context: Context): Uri? {
        val copy = snapshot()
        if (copy.isEmpty()) return null
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val out = File(dir, "LumixLink_Track_$stamp.gpx")
        out.writeText(GpsTrack.toGpx(copy, "Lumix Link $stamp"))
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", out)
    }

    fun clear() {
        synchronized(lock) {
            points.clear()
            runCatching { file.delete() }
            _pointCount.value = 0
        }
    }

    private fun rewriteLocked() {
        runCatching {
            file.writeText(points.joinToString("\n") { GpsTrack.toJsonLine(it) } + if (points.isNotEmpty()) "\n" else "")
        }
    }
}
