package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.CameraProfile
import io.github.bakaakari.lumixlink.protocol.LumixCameraModel
import io.github.bakaakari.lumixlink.protocol.LumixWifiClient
import io.github.bakaakari.lumixlink.protocol.MultiCameraPolicy
import io.github.bakaakari.lumixlink.service.CameraWifiConnector
import io.github.bakaakari.lumixlink.service.LumixBleManager
import io.github.bakaakari.lumixlink.service.PreferredWifiBand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LumixWifiDetectionTest {

    @Test
    fun parsesTx3ReqAccCameraNameAndMode() {
        assertEquals(
            "TX3-9894E1",
            LumixWifiClient.parseAccessCameraName("ok,TX3-9894E1,remote,encrypted\r\n"),
        )
        assertEquals(
            "remote",
            LumixWifiClient.parseAccessMode("ok,TX3-9894E1,remote,encrypted\r\n"),
        )
        assertEquals(
            "TX3-9894E1",
            LumixWifiClient.parseAccessCameraName("ok_under_research_no_msg,TX3-9894E1,remote,encrypted"),
        )
        assertEquals(
            "upload",
            LumixWifiClient.parseAccessMode("ok,TX3-9894E1,upload,encrypted"),
        )
        assertNull(LumixWifiClient.parseAccessCameraName("ok,encrypted"))
        assertNull(LumixWifiClient.parseAccessMode("ok,encrypted"))
        assertNull(LumixWifiClient.parseAccessCameraName("err_reject"))
    }

    @Test
    fun parsesTx3CapabilityModelAndContentCount() {
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><camrply><result>ok</result><productinfo><modelname>TZ300</modelname></productinfo></camrply>"
        assertEquals("TZ300", LumixWifiClient.parseCapabilityModel(xml))
        assertNull(LumixWifiClient.parseCapabilityModel("<camrply><result>err_busy</result></camrply>"))

        val contentXml = "<camrply><result>ok</result><total_content_number>0</total_content_number></camrply>"
        assertEquals(0, LumixWifiClient.parseContentCount(contentXml))
        assertEquals(42, LumixWifiClient.parseContentCount("<total_content_number>42</total_content_number>"))
        assertNull(LumixWifiClient.parseContentCount("<camrply><result>err_busy</result></camrply>"))
    }

    @Test
    fun matchesIpv4Subnet24ForCameraAp() {
        assertTrue(CameraWifiConnector.sameIpv4Subnet24("192.168.54.10", "192.168.54.1"))
        assertFalse(CameraWifiConnector.sameIpv4Subnet24("192.168.50.180", "192.168.54.1"))
        assertFalse(CameraWifiConnector.sameIpv4Subnet24("fe80::1", "192.168.54.1"))
    }

    @Test
    fun stripsAndroidSsidQuotes() {
        assertEquals("TX3-9894E1", CameraWifiConnector.stripSsidQuotes("\"TX3-9894E1\""))
        assertEquals("TX3-9894E1", CameraWifiConnector.stripSsidQuotes("TX3-9894E1"))
        assertNull(CameraWifiConnector.stripSsidQuotes("<unknown ssid>"))
        assertNull(CameraWifiConnector.stripSsidQuotes("\"\""))
    }

    @Test
    fun reusesActiveBleLinkOnlyWhenTargetMatches() {
        assertFalse(LumixBleManager.shouldReuseActiveLink(false, "802F9BF671", "TX3-9894E1", null, null))
        assertTrue(LumixBleManager.shouldReuseActiveLink(true, "802F9BF671", "TX3-9894E1", null, null))
        assertTrue(LumixBleManager.shouldReuseActiveLink(true, "802F9BF671", "TX3-9894E1", "802f9bf671", null))
        assertFalse(LumixBleManager.shouldReuseActiveLink(true, "802F9BF671", "TX3-9894E1", "AABBCCDDEE", null))
        assertTrue(LumixBleManager.shouldReuseActiveLink(true, null, "TX3-9894E1", null, "tx3-9894e1"))
        assertFalse(LumixBleManager.shouldReuseActiveLink(true, null, "TX3-9894E1", null, "S5M2X-123456"))
    }

    @Test
    fun normalizesAndPreservesWifiBssidAndBandHints() {
        assertEquals("0c:80:2f:98:94:e1", MultiCameraPolicy.normalizeBssid("0C:80:2F:98:94:E1"))
        assertNull(MultiCameraPolicy.normalizeBssid("00:00:00:00:00:00"))
        assertNull(MultiCameraPolicy.normalizeBssid("02:00:00:00:00:00"))
        assertNull(MultiCameraPolicy.normalizeBssid("ff:ff:ff:ff:ff:ff"))
        assertNull(MultiCameraPolicy.normalizeBssid("01:80:2f:98:94:e1")) // multicast bit set

        val first = CameraProfile(
            id = "ser:802F9BF671",
            name = "TX3-9894E1",
            serial = "802F9BF671",
            ssid = "TX3-9894E1",
            paired = true,
            bssid = "0C:80:2F:98:94:E1",
            frequencyMhz = 2462,
        )
        val (list1, saved1) = MultiCameraPolicy.upsert(emptyList(), first)
        assertEquals("0c:80:2f:98:94:e1", saved1.bssid)
        assertEquals(2462, saved1.frequencyMhz)

        // Later BLE-only handshake without Wi-Fi metadata must preserve saved BSSID & frequency.
        val bleOnlyUpdate = CameraProfile(
            id = "ser:802F9BF671",
            name = "TX3-9894E1",
            serial = "802F9BF671",
            ssid = "TX3-9894E1",
            paired = true,
        )
        val (_, merged) = MultiCameraPolicy.upsert(list1, bleOnlyUpdate)
        assertEquals("0c:80:2f:98:94:e1", merged.bssid)
        assertEquals(2462, merged.frequencyMhz)
    }

    @Test
    fun resolvesPreferredWifiBandFromFrequencyOrModel() {
        assertTrue(LumixCameraModel.isWifi24GhzOnly("TX3-9894E1"))
        assertFalse(LumixCameraModel.isWifi24GhzOnly("DC-S5M2-3A91C2"))

        assertEquals(PreferredWifiBand.BAND_24_GHZ, CameraWifiConnector.preferredBandFor(2462, false))
        assertEquals(PreferredWifiBand.BAND_5_GHZ, CameraWifiConnector.preferredBandFor(5220, true))
        assertEquals(PreferredWifiBand.BAND_24_GHZ, CameraWifiConnector.preferredBandFor(null, true))
        assertEquals(PreferredWifiBand.ANY, CameraWifiConnector.preferredBandFor(null, false))
    }

    @Test
    fun sameModelDoesNotProveIdentityWhenSerialIsMissing() {
        assertFalse(LumixBleManager.shouldReuseActiveLink(true, null, "TX3", "AABBCCDDEE", "TX3"))
    }
}
