package io.github.bakaakari.opticlink.media

import io.github.bakaakari.opticlink.api.CameraBrand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalSdPolicyTest {

    @Test
    fun supportsMultiBrandCameraFormatsAndRejectsMacDotfiles() {
        assertTrue(UniversalSdPolicy.isSupportedCameraFile("DSCF1024.RAF"))
        assertTrue(UniversalSdPolicy.isSupportedCameraFile("P1000421.RW2"))
        assertTrue(UniversalSdPolicy.isSupportedCameraFile("DSC00012.ARW"))
        assertTrue(UniversalSdPolicy.isSupportedCameraFile("P1000422.MP4"))
        assertTrue(UniversalSdPolicy.isSupportedCameraFile("DSCF1025.MOV"))
        assertFalse(UniversalSdPolicy.isSupportedCameraFile("._DSCF1024.RAF"))
        assertFalse(UniversalSdPolicy.isSupportedCameraFile("README.TXT"))
    }

    @Test
    fun infersBrandFromRawExtensionsAndPrefixes() {
        assertEquals(CameraBrand.FUJIFILM, UniversalSdPolicy.inferBrand("DSCF8812.RAF"))
        assertEquals(CameraBrand.FUJIFILM, UniversalSdPolicy.inferBrand("IMG_001.JPG", "GFX100S II"))
        assertEquals(CameraBrand.LUMIX, UniversalSdPolicy.inferBrand("P1020033.RW2"))
        assertEquals(CameraBrand.LUMIX, UniversalSdPolicy.inferBrand("CLIP001.MP4", "LumixLink"))
        assertEquals(CameraBrand.USB_CARD, UniversalSdPolicy.inferBrand("R0001234.DNG", "SDImport"))
    }

    @Test
    fun incrementalDedupSkipsExistingAndDuplicateCandidates() {
        val existing = setOf(UniversalSdPolicy.dedupKey("DSCF0001.JPG", 12_000_000L))
        val candidates = listOf(
            UniversalSdPolicy.MediaSignature("dscf0001.jpg", 12_000_000L),
            UniversalSdPolicy.MediaSignature("DSCF0001.RAF", 210_000_000L),
            UniversalSdPolicy.MediaSignature("DSCF0001.RAF", 210_000_000L),
            UniversalSdPolicy.MediaSignature("P1000011.RW2", 28_000_000L),
            UniversalSdPolicy.MediaSignature("._P1000011.RW2", 4096L),
        )
        val fresh = UniversalSdPolicy.filterNew(candidates, existing)
        assertEquals(2, fresh.size)
        assertEquals("DSCF0001.RAF", fresh[0].name)
        assertEquals("P1000011.RW2", fresh[1].name)
    }
}
