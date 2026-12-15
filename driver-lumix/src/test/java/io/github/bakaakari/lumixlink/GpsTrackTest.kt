package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.GpsTrack
import io.github.bakaakari.lumixlink.protocol.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class GpsTrackTest {

    @Test
    fun interpolatesLinearlyBetweenBracketingPoints() {
        val points = listOf(
            TrackPoint(1_000_000L, 35.0, 139.0, 100.0),
            TrackPoint(1_600_000L, 35.1, 139.2, 200.0), // +10 min
        )
        val fix = GpsTrack.interpolate(points, 1_150_000L) // 25% of span
        assertNotNull(fix)
        assertTrue(fix!!.interpolated)
        assertEquals(35.025, fix.lat, 1e-6)
        assertEquals(139.05, fix.lon, 1e-6)
        assertEquals(125.0, fix.alt!!, 1e-6)
        assertEquals(150_000L, fix.deltaMs)
    }

    @Test
    fun handlesAntimeridianWrapAndSingleSideNearestFallback() {
        val points = listOf(
            TrackPoint(1_000_000L, 10.0, 179.9, null),
            TrackPoint(1_060_000L, 10.0, -179.9, null),
        )
        val mid = GpsTrack.interpolate(points, 1_030_000L)!!
        assertEquals(180.0, kotlin.math.abs(mid.lon), 1e-4)

        // Single-sided nearest within 5 min succeeds; beyond 5 min returns null
        val near = GpsTrack.interpolate(points, 1_060_000L + 4 * 60_000L)
        assertNotNull(near)
        assertFalse(near!!.interpolated)

        val tooFar = GpsTrack.interpolate(points, 1_060_000L + 6 * 60_000L)
        assertNull(tooFar)
    }

    @Test
    fun rejectsGapLargerThanBracketMaxUnlessNearOneEnd() {
        val points = listOf(
            TrackPoint(0L, 30.0, 120.0),
            TrackPoint(30 * 60_000L, 31.0, 121.0), // 30 min gap > 15 min bracket
        )
        assertNull(GpsTrack.interpolate(points, 15 * 60_000L))
        val nearStart = GpsTrack.interpolate(points, 3 * 60_000L)
        assertNotNull(nearStart)
        assertEquals(30.0, nearStart!!.lat, 1e-6)
    }

    @Test
    fun parsesExifDateTimeWithAndWithoutOffset() {
        val withOffset = GpsTrack.parseExifDateTimeMs("2026:06:15 20:00:00", "+08:00", TimeZone.getTimeZone("UTC"))
        val utc = GpsTrack.parseExifDateTimeMs("2026:06:15 12:00:00", "Z", TimeZone.getTimeZone("Asia/Shanghai"))
        assertNotNull(withOffset)
        assertEquals(utc, withOffset)
    }

    @Test
    fun jsonLineRoundTripAndGpxExport() {
        val p1 = TrackPoint(1_780_000_000_000L, 31.2304160, 121.4737010, 12.5)
        val p2 = TrackPoint(1_780_000_060_000L, 31.2310000, 121.4742000, null)
        val parsed1 = GpsTrack.fromJsonLine(GpsTrack.toJsonLine(p1))
        val parsed2 = GpsTrack.fromJsonLine(GpsTrack.toJsonLine(p2))
        assertEquals(p1.timestampMs, parsed1!!.timestampMs)
        assertEquals(p1.lat, parsed1.lat, 1e-6)
        assertEquals(p1.alt!!, parsed1.alt!!, 1e-1)
        assertNull(parsed2!!.alt)

        val gpx = GpsTrack.toGpx(listOf(p2, p1), "Tokyo Walk")
        assertTrue(gpx.contains("<gpx version=\"1.1\""))
        assertTrue(gpx.contains("<name>Tokyo Walk</name>"))
        assertTrue(gpx.contains("<ele>12.5</ele>"))
        assertTrue(gpx.indexOf("31.2304160") < gpx.indexOf("31.2310000"))
    }
}
