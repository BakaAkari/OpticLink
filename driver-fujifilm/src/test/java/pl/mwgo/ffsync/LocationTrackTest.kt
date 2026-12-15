package pl.mwgo.ffsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationTrackTest {

    private val t0 = 1_760_000_000_000L

    @Test
    fun `exact timestamp match returns fix directly`() {
        val exact = LocationTrack.Fix(t0, 35.6762, 139.6503, 42.5, 6f)
        val other = LocationTrack.Fix(t0 + 60_000L, 35.6800, 139.6600, 50.0, 8f)
        assertEquals(exact, LocationTrack.placeAt(listOf(other, exact), t0))
    }

    @Test
    fun `interpolates linearly across 15 minute window with optional altitude`() {
        val a = LocationTrack.Fix(t0 - 12 * 60_000L, 31.2000, 121.4000, Double.NaN, 5f)
        val b = LocationTrack.Fix(t0 + 4 * 60_000L, 31.2400, 121.4800, 18.0, 12f)
        val resolved = LocationTrack.placeAt(listOf(a, b), t0)!!
        // ratio = 12 / 16 = 0.75
        assertEquals(31.2300, resolved.latitude, 1e-9)
        assertEquals(121.4600, resolved.longitude, 1e-9)
        assertEquals(18.0, resolved.altitude, 1e-9)
        assertEquals(12f, resolved.accuracy, 1e-6f)
    }

    @Test
    fun `rejects bracketing fixes outside 15 minute window`() {
        val tooEarly = LocationTrack.Fix(t0 - 16 * 60_000L, 31.0, 121.0, 10.0, 5f)
        val tooLate = LocationTrack.Fix(t0 + 16 * 60_000L, 31.1, 121.1, 10.0, 5f)
        assertNull(LocationTrack.placeAt(listOf(tooEarly, tooLate), t0))
    }

    @Test
    fun `falls back to single nearest fix within 5 minutes when only one side exists`() {
        val near = LocationTrack.Fix(t0 - 5 * 60_000L, 35.0, 135.0, Double.NaN, 9f)
        val resolved = LocationTrack.placeAt(listOf(near), t0)!!
        assertEquals(near, resolved)
        assertFalse(resolved.hasAltitude)

        val pastNear = LocationTrack.Fix(t0 - (5 * 60_000L + 1L), 35.0, 135.0, 20.0, 9f)
        assertNull(LocationTrack.placeAt(listOf(pastNear), t0))
    }

    @Test
    fun `csv format and parse round-trip with and without altitude`() {
        val withAlt = LocationTrack.Fix(t0, 35.6894875, 139.6917064, 123.4, 7.5f)
        val parsedWithAlt = LocationTrack.parseCsvLine(LocationTrack.formatCsvLine(withAlt))!!
        assertEquals(withAlt.time, parsedWithAlt.time)
        assertEquals(withAlt.latitude, parsedWithAlt.latitude, 1e-7)
        assertEquals(withAlt.longitude, parsedWithAlt.longitude, 1e-7)
        assertEquals(123.4, parsedWithAlt.altitude, 0.1)
        assertTrue(parsedWithAlt.hasAltitude)

        val noAlt = LocationTrack.Fix(t0 + 10_000L, -33.8688197, 151.2092955, Double.NaN, 15.0f)
        val parsedNoAlt = LocationTrack.parseCsvLine(LocationTrack.formatCsvLine(noAlt))!!
        assertFalse(parsedNoAlt.hasAltitude)
        assertEquals(noAlt.latitude, parsedNoAlt.latitude, 1e-7)
    }

    @Test
    fun `pruneLines removes fixes older than 14 days`() {
        val expired = LocationTrack.formatCsvLine(LocationTrack.Fix(t0 - LocationTrack.KEEP_MS - 1_000L, 1.0, 2.0))
        val fresh = LocationTrack.formatCsvLine(LocationTrack.Fix(t0 - 1_000L, 3.0, 4.0))
        val kept = LocationTrack.pruneLines(listOf(expired, fresh, "malformed"), nowMs = t0)
        assertEquals(listOf(fresh), kept)
    }

    @Test
    fun `toGpx produces valid GPX 1_1 sorted ascending with escaped title`() {
        val late = LocationTrack.Fix(1_760_000_060_000L, 35.6812360, 139.7671250, Double.NaN, 8f)
        val early = LocationTrack.Fix(1_760_000_000_000L, 35.6800000, 139.7600000, 45.2, 6f)
        val xml = LocationTrack.toGpx(listOf(late, early), name = "GFX & X <Test>")
        assertTrue(xml.contains("<gpx version=\"1.1\""))
        assertTrue(xml.contains("<name>GFX &amp; X &lt;Test&gt;</name>"))
        val firstIdx = xml.indexOf("35.6800000")
        val secondIdx = xml.indexOf("35.6812360")
        assertTrue(firstIdx in 1 until secondIdx)
        assertTrue(xml.contains("<ele>45.2</ele>"))
        assertFalse(xml.substring(secondIdx).contains("<ele>"))
    }
}
