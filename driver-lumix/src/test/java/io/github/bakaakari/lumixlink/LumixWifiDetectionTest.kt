package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.LumixWifiClient
import io.github.bakaakari.lumixlink.service.CameraWifiConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LumixWifiDetectionTest {

    @Test
    fun parsesTx3ReqAccCameraName() {
        assertEquals(
            "TX3-9894E1",
            LumixWifiClient.parseAccessCameraName("ok,TX3-9894E1,upload,encrypted\r\n"),
        )
        assertNull(LumixWifiClient.parseAccessCameraName("ok,encrypted"))
        assertNull(LumixWifiClient.parseAccessCameraName("err_reject"))
    }

    @Test
    fun parsesTx3CapabilityModel() {
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><camrply><result>ok</result><productinfo><modelname>TZ300</modelname></productinfo></camrply>"
        assertEquals("TZ300", LumixWifiClient.parseCapabilityModel(xml))
        assertNull(LumixWifiClient.parseCapabilityModel("<camrply><result>err_busy</result></camrply>"))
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
}
