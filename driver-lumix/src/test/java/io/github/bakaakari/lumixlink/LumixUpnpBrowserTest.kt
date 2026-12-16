package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.LumixUpnpBrowser
import io.github.bakaakari.lumixlink.protocol.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LumixUpnpBrowserTest {
    private val didl = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
<item id="1010001" parentID="0" restricted="1"><dc:title>P1010001.JPG</dc:title><dc:date>2026-12-01T10:00:00</dc:date><upnp:class>object.item.imageItem.photo</upnp:class>
<res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=CAM_TN" size="9000">http://192.168.54.1:50001/DT1010001.JPG</res>
<res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=CAM_LRGTN" size="200000">http://192.168.54.1:50001/DL1010001.JPG</res>
<res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=CAM_ORG" size="6000000">http://192.168.54.1:50001/DO1010001.JPG</res>
<res protocolInfo="http-get:*:image/x-panasonic-rw2:DLNA.ORG_PN=CAM_RAW" size="21000000">http://192.168.54.1:50001/DO1010001.RW2</res></item>
<item id="1010002" parentID="0" restricted="1"><dc:title>P1010002.MP4</dc:title><upnp:class>object.item.videoItem</upnp:class>
<res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=CAM_TN">http://192.168.54.1:50001/DT1010002.JPG</res>
<res protocolInfo="http-get:*:video/mp4:DLNA.ORG_PN=CAM_AVC_MP4_ORG" size="88000000">http://192.168.54.1:50001/DO1010002.MP4</res></item>
<item id="1010003" parentID="0"><dc:title>P1010003.RW2</dc:title>
<res protocolInfo="http-get:*:image/x-panasonic-rw2:DLNA.ORG_PN=CAM_RAW" size="20000000">http://127.0.0.1:18080/DO1010003.RW2</res></item>
<item id="1010004" parentID="0"><dc:title>P1010004.JPG</dc:title>
<res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=CAM_ORG" size="5000000">http://127.0.0.1:18080/DO1010004.JPG</res></item>
</DIDL-Lite>"""

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    @Test fun tx3VendorProfilesOverrideGenericDlnaAndKeepJpegSeparateFromRaw() {
        val xml = """<DIDL-Lite><item id="1">
            <res protocolInfo="http-get:*:application/octet-stream;PANASONIC.COM_PN=CAM_RAW_JPG" size="1234">http://camera/DO1.JPG</res>
            <res protocolInfo="http-get:*:application/octet-stream;PANASONIC.COM_PN=CAM_RAW" size="5678">http://camera/DO1.RW2</res>
            <res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_TN;DLNA.ORG_OP=01;PANASONIC.COM_PN=CAM_TN">http://camera/DT1.JPG</res>
            <res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_MED;DLNA.ORG_CI=1;PANASONIC.COM_PN=CAM_LRGTN">http://camera/DL1.JPG</res>
            </item><item id="2">
            <res protocolInfo="http-get:*:application/octet-stream:DLNA.ORG_OP=01;PANASONIC.COM_PN=CAM_AVC_MP4_ORG">http://camera/DO2.MP4</res>
            <res protocolInfo="http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_SM;PANASONIC.COM_PN=CAM_LRGTN">http://camera/DL2.JPG</res>
            </item></DIDL-Lite>"""
        val (photo, video) = LumixUpnpBrowser.parseDidl(xml)
        assertEquals("http://camera/DT1.JPG", photo.thumbUrl)
        assertEquals("http://camera/DL1.JPG", photo.largeUrl)
        assertEquals("http://camera/DO1.JPG", photo.originalUrl)
        assertEquals("http://camera/DO1.RW2", photo.rawUrl)
        assertEquals(1234L, photo.originalSize)
        assertEquals(5678L, photo.rawSize)
        assertEquals(MediaKind.RAW_JPG, photo.kind)
        assertEquals(MediaKind.VIDEO, video.kind)
        assertEquals("http://camera/DL2.JPG", video.largeUrl)
    }

    @Test fun parsesDidlResources() {
        val items = LumixUpnpBrowser.parseDidl(didl)
        assertEquals(4, items.size)
        val jpg = items[0]
        assertEquals("1010001", jpg.id)
        assertEquals("P1010001.JPG", jpg.title)
        assertEquals("2026-12-01T10:00:00", jpg.date)
        assertEquals("http://192.168.54.1:50001/DT1010001.JPG", jpg.thumbUrl)
        assertEquals("http://192.168.54.1:50001/DL1010001.JPG", jpg.largeUrl)
        assertEquals("http://192.168.54.1:50001/DO1010001.JPG", jpg.originalUrl)
        assertEquals(6000000L, jpg.originalSize)
        assertEquals("http://192.168.54.1:50001/DO1010001.RW2", jpg.rawUrl)
        assertEquals(21000000L, jpg.rawSize)
        assertEquals(MediaKind.RAW_JPG, jpg.kind)

        val mp4 = items[1]
        assertEquals(MediaKind.VIDEO, mp4.kind)
        assertEquals("http://192.168.54.1:50001/DO1010002.MP4", mp4.originalUrl)
        assertNull(mp4.largeUrl)

        assertEquals(MediaKind.RAW, items[2].kind)
        assertTrue(items[2].rawUrl!!.contains(":18080/"))
        assertEquals(MediaKind.JPG, items[3].kind)
    }

    @Test fun parsesEscapedSoapEnvelope() {
        val soap = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
<u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1"><Result>${esc(didl)}</Result>
<NumberReturned>4</NumberReturned><TotalMatches>137</TotalMatches><UpdateID>9</UpdateID></u:BrowseResponse></s:Body></s:Envelope>"""
        val r = LumixUpnpBrowser.parseSoapResponse(soap)
        assertEquals(4, r.items.size)
        assertEquals(4, r.numberReturned)
        assertEquals(137, r.totalMatches)
    }

    @Test fun emptyResult() {
        val r = LumixUpnpBrowser.parseSoapResponse("<Envelope><Result></Result><NumberReturned>0</NumberReturned><TotalMatches>0</TotalMatches></Envelope>")
        assertEquals(0, r.items.size)
        assertEquals(0, r.totalMatches)
    }

    @Test fun parsesDeviceDescriptionXml() {
        val ddd = """<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:pana="urn:schemas-panasonic-com:pana">
  <device>
    <friendlyName>TX3-9894E1</friendlyName>
    <modelNumber>DC-TX3</modelNumber>
    <pana:X_FirmVersion>1.00</pana:X_FirmVersion>
  </device>
</root>"""
        val desc = LumixUpnpBrowser.parseDeviceDescription(ddd)
        assertNotNull(desc)
        assertEquals("DC-TX3", desc!!.modelNumber)
        assertEquals("TX3-9894E1", desc.friendlyName)
        assertEquals("1.00", desc.firmVersion)
        assertNull(LumixUpnpBrowser.parseDeviceDescription("<root/>"))
    }

    @Test fun parsesUpnpSoapFault701() {
        val fault = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
<s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring>
<detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
<errorCode>701</errorCode><errorDescription>No such object</errorDescription>
</UPnPError></detail></s:Fault></s:Body></s:Envelope>"""
        assertEquals(701, LumixUpnpBrowser.parseUpnpErrorCode(fault))
        assertNull(LumixUpnpBrowser.parseUpnpErrorCode("<ok/>"))
    }

    @Test fun tailFirstPagination() {
        assertEquals(87 until 137, LumixUpnpBrowser.pageRange(137, 0, 50))
        assertEquals(37 until 87, LumixUpnpBrowser.pageRange(137, 1, 50))
        assertEquals(0 until 37, LumixUpnpBrowser.pageRange(137, 2, 50))
        assertNull(LumixUpnpBrowser.pageRange(137, 3, 50))
        assertEquals(0 until 50, LumixUpnpBrowser.pageRange(50, 0, 50))
        assertNull(LumixUpnpBrowser.pageRange(50, 1, 50))
        assertEquals(0 until 3, LumixUpnpBrowser.pageRange(3, 0, 50))
        assertNull(LumixUpnpBrowser.pageRange(0, 0, 50))
        assertEquals(3, LumixUpnpBrowser.pageCount(137))
        assertEquals(1, LumixUpnpBrowser.pageCount(50))
        assertEquals(0, LumixUpnpBrowser.pageCount(0))
        val covered = (0 until LumixUpnpBrowser.pageCount(137)).flatMap { LumixUpnpBrowser.pageRange(137, it)!!.toList() }
        assertEquals((0 until 137).toSet(), covered.toSet())
        assertEquals(137, covered.size)
    }

    @Test fun soapBodyCarriesPanaHeader() {
        val body = LumixUpnpBrowser.soapBody("0", 10, 50)
        assertTrue(body.contains("<pana:X_FromCP>LumixLink2.0</pana:X_FromCP>"))
        assertTrue(body.contains("<StartingIndex>10</StartingIndex>"))
        assertTrue(body.contains("<RequestedCount>50</RequestedCount>"))
    }
}
