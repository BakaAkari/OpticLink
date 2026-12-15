package pl.mwgo.ffsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class PhotoPlaceTest {

    // DSCF0366: taken 2026-11-08 10:10:02 +01:00, its place fixed at 09:03:27 UTC.
    private val taken = 1_794_129_002_000L

    @Test
    fun `capture time is read with its offset`() {
        assertEquals(taken, PhotoPlace.parse("2026:11:08 10:10:02", "+01:00"))
    }

    @Test
    fun `capture time without offset uses provided default timezone`() {
        val tz = TimeZone.getTimeZone("GMT+08:00")
        // 2026-11-08 17:10:02 +08:00 == 2026-11-08 09:10:02 UTC == taken
        assertEquals(taken, PhotoPlace.parse("2026:11:08 17:10:02", null, defaultZone = tz))
    }

    @Test
    fun `gps time is read as utc rationals`() {
        assertEquals(taken - 395_000L, PhotoPlace.gpsTime("2026:11:08", "9/1,3/1,27/1"))
        assertEquals(taken - 395_000L, PhotoPlace.gpsTime("2026:11:08", "09:03:27"))
    }

    @Test
    fun `place between two fixes within 15 minutes is linearly interpolated`() {
        val before = LocationTrack.Fix(taken - 5 * 60_000L, 50.0, 19.0, 400.0, 5f)
        val after = LocationTrack.Fix(taken + 10 * 60_000L, 50.003, 19.006, 430.0, 10f)
        val place = LocationTrack.placeAt(listOf(before, after), taken)!!
        assertEquals(50.001, place.latitude, 1e-9)
        assertEquals(19.002, place.longitude, 1e-9)
        assertEquals(410.0, place.altitude, 1e-9)
        assertEquals(taken, place.time)
    }

    @Test
    fun `a single fix counts within 5 minutes and is rejected beyond 5 minutes`() {
        val near = LocationTrack.Fix(taken + 4 * 60_000L, 50.0, 19.0, 400.0, 5f)
        assertEquals(near, LocationTrack.placeAt(listOf(near), taken))
        val far = LocationTrack.Fix(taken + 6 * 60_000L, 50.0, 19.0, 400.0, 5f)
        assertNull(LocationTrack.placeAt(listOf(far), taken))
    }
}
