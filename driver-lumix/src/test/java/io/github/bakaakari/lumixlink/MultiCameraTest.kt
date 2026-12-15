package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.CameraProfile
import io.github.bakaakari.lumixlink.protocol.LumixCameraModel
import io.github.bakaakari.lumixlink.protocol.MultiCameraPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiCameraTest {

    @Test
    fun identifiesLumixModelsAcrossLineup() {
        val tx3 = LumixCameraModel.identify("DC-TX3-8821A4")
        assertNotNull(tx3)
        assertEquals("TX3", tx3!!.shortCode)
        assertEquals("1\" MOS", tx3.sensorLabel)

        val s9 = LumixCameraModel.identify("LUMIX DC-S9")
        assertNotNull(s9)
        assertEquals("S9", s9!!.shortCode)
        assertEquals("Full Frame", s9.sensorLabel)

        val s5ii = LumixCameraModel.identify("DC-S5M2-3A91C2")
        assertNotNull(s5ii)
        assertEquals("S5II", s5ii!!.shortCode)

        val g9ii = LumixCameraModel.identify("DC-G9M2")
        assertNotNull(g9ii)
        assertEquals("G9II", g9ii!!.shortCode)
        assertEquals("M4/3", g9ii.sensorLabel)

        assertTrue(LumixCameraModel.isLumixName("DC-GH7-1122"))
        assertTrue(LumixCameraModel.isLumixName("LUMIX S5IIX"))
        assertFalse(LumixCameraModel.isLumixName("FUJIFILM GFX100S II"))
    }

    @Test
    fun cameraKeyPrefersSerialOverSsidAndNeverUsesMac() {
        assertEquals("ser:A1B2C3D4E5", MultiCameraPolicy.cameraKey("a1b2c3d4e5", "DC-TX3-1234", "TX3"))
        assertEquals("ssid:DC-S9-9988", MultiCameraPolicy.cameraKey(null, "DC-S9-9988", "S9"))
        assertEquals("name:LUMIX", MultiCameraPolicy.cameraKey("", "", "Lumix"))
    }

    @Test
    fun upsertUpgradesSsidProfileWhenBleSerialArrives() {
        val initial = listOf(
            CameraProfile(id = "ssid:DC-TX3-1122", name = "DC-TX3", ssid = "DC-TX3-1122", paired = true, lastSeenMs = 1000L),
        )
        val (updated, merged) = MultiCameraPolicy.upsert(
            initial,
            CameraProfile(
                id = "ser:0102030405",
                name = "LUMIX DC-TX3",
                serial = "0102030405",
                ssid = "DC-TX3-1122",
                paired = true,
                lastSeenMs = 2000L,
            ),
        )
        assertEquals(1, updated.size)
        assertEquals("ser:0102030405", merged.id)
        assertEquals("0102030405", merged.serial)
        assertEquals("DC-TX3-1122", merged.ssid)
        assertEquals(2000L, merged.lastSeenMs)
    }

    @Test
    fun autoSwitchRespectsSafetyGuardsAndCooldown() {
        val paired = setOf("ser:AAA111", "ser:BBB222")
        assertTrue(
            MultiCameraPolicy.shouldAutoSwitch(
                autoSwitchEnabled = true,
                activeCameraId = "ser:AAA111",
                detectedCameraId = "ser:BBB222",
                pairedCameraIds = paired,
                bleActiveOrBusy = false,
                wifiActiveOrBusy = false,
                transferActive = false,
                shutterActive = false,
                lastSwitchMs = 10_000L,
                nowMs = 16_000L,
            ),
        )
        // Blocked during transfer
        assertFalse(
            MultiCameraPolicy.shouldAutoSwitch(
                autoSwitchEnabled = true,
                activeCameraId = "ser:AAA111",
                detectedCameraId = "ser:BBB222",
                pairedCameraIds = paired,
                bleActiveOrBusy = false,
                wifiActiveOrBusy = false,
                transferActive = true,
                shutterActive = false,
                lastSwitchMs = 0L,
                nowMs = 20_000L,
            ),
        )
        // Blocked during 5s cooldown
        assertFalse(
            MultiCameraPolicy.shouldAutoSwitch(
                autoSwitchEnabled = true,
                activeCameraId = "ser:AAA111",
                detectedCameraId = "ser:BBB222",
                pairedCameraIds = paired,
                bleActiveOrBusy = false,
                wifiActiveOrBusy = false,
                transferActive = false,
                shutterActive = false,
                lastSwitchMs = 15_000L,
                nowMs = 18_000L,
            ),
        )
        // Blocked for unpaired camera
        assertFalse(
            MultiCameraPolicy.shouldAutoSwitch(
                autoSwitchEnabled = true,
                activeCameraId = "ser:AAA111",
                detectedCameraId = "ser:CCC333",
                pairedCameraIds = paired,
                bleActiveOrBusy = false,
                wifiActiveOrBusy = false,
                transferActive = false,
                shutterActive = false,
                lastSwitchMs = 0L,
                nowMs = 20_000L,
            ),
        )
    }

    @Test
    fun removeAndSortMaintainDeterministicSwitcherOrder() {
        val c1 = CameraProfile("ser:111111", "DC-TX3", lastSeenMs = 100L)
        val c2 = CameraProfile("ser:222222", "DC-S9", lastSeenMs = 300L)
        val c3 = CameraProfile("ser:333333", "DC-G9M2", lastSeenMs = 200L)

        val sorted = MultiCameraPolicy.sortForSwitcher(listOf(c1, c2, c3), activeId = c1.id)
        assertEquals(listOf(c1.id, c2.id, c3.id), sorted.map { it.id })

        val (afterRemove, nextActive) = MultiCameraPolicy.remove(listOf(c1, c2, c3), c1.id, c1.id)
        assertEquals(2, afterRemove.size)
        assertEquals(c2.id, nextActive)

        val (empty, none) = MultiCameraPolicy.remove(listOf(c1), c1.id, c1.id)
        assertTrue(empty.isEmpty())
        assertNull(none)
    }
}
