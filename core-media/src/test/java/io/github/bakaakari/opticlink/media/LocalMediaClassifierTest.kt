package io.github.bakaakari.opticlink.media

import io.github.bakaakari.opticlink.api.CameraBrand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMediaClassifierTest {

    @Test
    fun supportsMultiBrandCameraFormatsAndRejectsMacDotfiles() {
        assertTrue(LocalMediaClassifier.isSupportedCameraFile("DSCF1024.RAF"))
        assertTrue(LocalMediaClassifier.isSupportedCameraFile("P1000421.RW2"))
        assertTrue(LocalMediaClassifier.isSupportedCameraFile("DSC00012.ARW"))
        assertTrue(LocalMediaClassifier.isSupportedCameraFile("P1000422.MP4"))
        assertTrue(LocalMediaClassifier.isSupportedCameraFile("DSCF1025.MOV"))
        assertFalse(LocalMediaClassifier.isSupportedCameraFile("._DSCF1024.RAF"))
        assertFalse(LocalMediaClassifier.isSupportedCameraFile("README.TXT"))
    }

    @Test
    fun infersBrandFromRawExtensionsAndPrefixes() {
        assertEquals(CameraBrand.FUJIFILM, LocalMediaClassifier.inferBrand("DSCF8812.RAF"))
        assertEquals(CameraBrand.FUJIFILM, LocalMediaClassifier.inferBrand("IMG_001.JPG", "GFX100S II"))
        assertEquals(CameraBrand.LUMIX, LocalMediaClassifier.inferBrand("P1020033.RW2"))
        assertEquals(CameraBrand.LUMIX, LocalMediaClassifier.inferBrand("CLIP001.MP4", "LumixLink"))
        assertEquals(null, LocalMediaClassifier.inferBrand("R0001234.DNG", "Pictures"))
    }
}
