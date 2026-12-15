package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.LumixQrParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LumixQrParserTest {

    @Test
    fun parsesStandardWifiQr() {
        val creds = LumixQrParser.parse("WIFI:T:WPA;S:TX3-9894E1;P:a1b2c3d4;;")
        assertNotNull(creds)
        assertEquals("TX3-9894E1", creds!!.ssid)
        assertEquals("a1b2c3d4", creds.password)
        assertEquals("WPA", creds.security)
    }

    @Test
    fun parsesStandardWifiQrWithEscapesAndReorderedFields() {
        val creds = LumixQrParser.parse("""WIFI:P:pass\;with\:slash\\;S:TX3-9894E1;T:WPA2;H:false;;""")
        assertNotNull(creds)
        assertEquals("TX3-9894E1", creds!!.ssid)
        assertEquals("""pass;with:slash\""", creds.password)
    }

    @Test
    fun parsesOpenWifiQrWithoutPassword() {
        val creds = LumixQrParser.parse("WIFI:S:TX3-9894E1;T:nopass;;")
        assertNotNull(creds)
        assertEquals("TX3-9894E1", creds!!.ssid)
        assertEquals("", creds.password)
        assertEquals("nopass", creds.security)
    }

    @Test
    fun parsesVendorPrefixedSemicolonFormat() {
        val creds = LumixQrParser.parse("W01:S:TX3-9894E1;P:87654321;C:192.168.54.1;")
        assertNotNull(creds)
        assertEquals("TX3-9894E1", creds!!.ssid)
        assertEquals("87654321", creds.password)
    }

    @Test
    fun parsesMultilineKeyValueFormat() {
        val creds = LumixQrParser.parse("SSID:TX3-9894E1\nPASS:mysecret99\nIP:192.168.54.1")
        assertNotNull(creds)
        assertEquals("TX3-9894E1", creds!!.ssid)
        assertEquals("mysecret99", creds.password)
        assertEquals("192.168.54.1", creds.host)
    }

    @Test
    fun parsesUrlQueryParams() {
        val creds = LumixQrParser.parse("http://panasonic.jp/support/imageapp/?ssid=TX3-9894E1&pass=12345678")
        assertNotNull(creds)
        assertEquals("TX3-9894E1", creds!!.ssid)
        assertEquals("12345678", creds.password)
    }

    @Test
    fun rejectsManualSupportUrlWithoutSsid() {
        assertNull(LumixQrParser.parse("https://panasonic.jp/support/dsc/manual/dc-tx3/"))
    }

    @Test
    fun parsesJsonPayload() {
        val creds = LumixQrParser.parse("""{"ssid":"TX3-9894E1","password":"hello123","host":"192.168.54.1"}""")
        assertNotNull(creds)
        assertEquals("TX3-9894E1", creds!!.ssid)
        assertEquals("hello123", creds.password)
        assertEquals("192.168.54.1", creds.host)
    }

    @Test
    fun parsesPositionalTwoLineLumixFormat() {
        val creds = LumixQrParser.parse("TX3-9894E1\n99887766")
        assertNotNull(creds)
        assertEquals("TX3-9894E1", creds!!.ssid)
        assertEquals("99887766", creds.password)
    }

    @Test
    fun rejectsUnrelatedText() {
        assertNull(LumixQrParser.parse("Hello world"))
        assertNull(LumixQrParser.parse(""))
    }
}
