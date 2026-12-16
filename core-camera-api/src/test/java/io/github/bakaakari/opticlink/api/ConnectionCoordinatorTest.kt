package io.github.bakaakari.opticlink.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionCoordinatorTest {

    private class FakeDriver(
        override val brand: CameraBrand,
        var wifiActive: Boolean = false,
    ) : CameraDriver {
        var releasedWifiCount = 0
        var disconnectedAllCount = 0

        override fun snapshot() = CameraStatusSnapshot(
            brand = brand,
            phase = if (wifiActive) CameraLinkPhase.WIFI_CONNECTED else CameraLinkPhase.OFFLINE,
            wifiActive = wifiActive,
        )

        override fun releaseWifiLink() {
            releasedWifiCount++
            wifiActive = false
        }

        override fun disconnectAll() {
            disconnectedAllCount++
            wifiActive = false
        }
    }

    @Test
    fun brandCapabilitiesReflectHardwareDifferences() {
        assertTrue(CameraBrand.FUJIFILM.supports(CameraCapability.FILM_SIM))
        assertTrue(CameraBrand.FUJIFILM.supports(CameraCapability.DUAL_SLOT))
        assertFalse(CameraBrand.FUJIFILM.supports(CameraCapability.LIVE_VIEW_UDP))

        assertTrue(CameraBrand.LUMIX.supports(CameraCapability.LIVE_VIEW_UDP))
        assertTrue(CameraBrand.LUMIX.supports(CameraCapability.TOUCH_AF))
        assertFalse(CameraBrand.LUMIX.supports(CameraCapability.FILM_SIM))

        assertEquals(setOf(CameraBrand.FUJIFILM, CameraBrand.LUMIX), CameraBrand.entries.toSet())
    }

    @Test
    fun retiredSourceFallsBackToPairedCameraSelection() {
        assertNull(CameraBrand.fromId("usb_card"))
        assertNull(CameraBrand.fromId(null))
        CameraBrand.entries.forEach { assertEquals(it, CameraBrand.fromId(it.id)) }
    }

    @Test
    fun claimingWifiReleasesCompetingBrandDriver() {
        val coord = ConnectionCoordinator(CameraBrand.FUJIFILM)
        val fuji = FakeDriver(CameraBrand.FUJIFILM, wifiActive = true)
        val lumix = FakeDriver(CameraBrand.LUMIX, wifiActive = false)
        coord.register(fuji)
        coord.register(lumix)

        coord.claimWifi(CameraBrand.FUJIFILM)
        assertEquals(CameraBrand.FUJIFILM, coord.wifiOwner.value)

        coord.claimWifi(CameraBrand.LUMIX)
        assertEquals(CameraBrand.LUMIX, coord.wifiOwner.value)
        assertEquals(1, fuji.releasedWifiCount)
        assertFalse(fuji.wifiActive)
        assertEquals(0, lumix.releasedWifiCount)
    }

    @Test
    fun selectingDifferentBrandReleasesActiveWifiOwner() {
        val coord = ConnectionCoordinator(CameraBrand.FUJIFILM)
        val fuji = FakeDriver(CameraBrand.FUJIFILM, wifiActive = true)
        val lumix = FakeDriver(CameraBrand.LUMIX, wifiActive = false)
        coord.register(fuji)
        coord.register(lumix)

        coord.claimWifi(CameraBrand.FUJIFILM)
        assertTrue(coord.selectBrand(CameraBrand.LUMIX))
        assertEquals(CameraBrand.LUMIX, coord.activeBrand.value)
        assertNull(coord.wifiOwner.value)
        assertEquals(1, fuji.releasedWifiCount)
    }

    @Test
    fun disconnectAllCallsEveryRegisteredDriver() {
        val coord = ConnectionCoordinator(CameraBrand.FUJIFILM)
        val fuji = FakeDriver(CameraBrand.FUJIFILM, wifiActive = true)
        val lumix = FakeDriver(CameraBrand.LUMIX, wifiActive = true)
        coord.register(fuji)
        coord.register(lumix)

        coord.disconnectAllDrivers()
        assertEquals(1, fuji.disconnectedAllCount)
        assertEquals(1, lumix.disconnectedAllCount)
        assertNull(coord.wifiOwner.value)
    }
}
