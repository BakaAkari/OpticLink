package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.CullFlag
import io.github.bakaakari.lumixlink.protocol.GalleryFilterKind
import io.github.bakaakari.lumixlink.protocol.MediaItem
import io.github.bakaakari.lumixlink.protocol.PhotoCulling
import io.github.bakaakari.lumixlink.ui.ExifOverlay
import io.github.bakaakari.lumixlink.ui.LumixShareMath
import io.github.bakaakari.lumixlink.ui.ShareMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoCullingAndShareTest {

    private fun item(id: String, raw: Boolean = false, video: Boolean = false) = MediaItem(
        id = id,
        title = "P1000$id",
        date = "2026-06-15",
        thumbUrl = "http://cam/tn/$id",
        largeUrl = "http://cam/lrg/$id",
        originalUrl = "http://cam/org/$id.JPG",
        originalSize = 5_000_000L,
        rawUrl = if (raw) "http://cam/raw/$id.RW2" else null,
        rawSize = if (raw) 24_000_000L else -1L,
        isVideo = video,
    )

    @Test
    fun cullingFlagsToggleFilterAndSelectPendingPicks() {
        val items = listOf(item("1"), item("2", raw = true), item("3", video = true))
        var flags = emptyMap<String, CullFlag>()
        flags = PhotoCulling.togglePick(flags, "1")
        flags = PhotoCulling.togglePick(flags, "2")
        flags = PhotoCulling.toggleReject(flags, "3")

        assertEquals(2, PhotoCulling.pickedCount(items, flags))
        assertEquals(listOf("1", "2"), PhotoCulling.filter(items, GalleryFilterKind.PICK, flags).map { it.id })
        assertEquals(listOf("2"), PhotoCulling.pendingPicks(items, flags, downloadedIds = setOf("1")).map { it.id })

        // Toggling PICK again clears it
        flags = PhotoCulling.togglePick(flags, "1")
        assertEquals(CullFlag.NONE, PhotoCulling.flagOf(flags, "1"))

        // Persistence round-trip
        val restored = PhotoCulling.decode(PhotoCulling.encode(flags))
        assertEquals(flags, restored)
    }

    @Test
    fun shareExportMathComputesDimensionsSampleSizeFrameAndNames() {
        assertEquals(2560 to 1707, LumixShareMath.fitDimensions(6000, 4000, 2560))
        assertEquals(1200 to 800, LumixShareMath.fitDimensions(1200, 800, 2560))
        assertEquals(2, LumixShareMath.sampleSize(6000, 4000, 2560))
        assertEquals(1, LumixShareMath.sampleSize(2400, 1600, 2560))

        val m = LumixShareMath.frameMetrics(2400, 1600)
        assertTrue(m.canvasW > 2400)
        assertTrue(m.canvasH > 1600)
        assertTrue(m.bottomBar > m.border)

        val exif = ExifOverlay(model = "DC-S5M2", focalMm = "50mm", aperture = "F1.8", shutter = "1/500s", iso = "ISO 100")
        assertEquals("LUMIX DC-S5II", LumixShareMath.formatBrandTitle(exif))
        assertEquals("50mm   F1.8   1/500s   ISO 100", LumixShareMath.formatExifSpecs(exif))
        assertEquals("P1000123_FRAME.jpg", LumixShareMath.exportFileName("P1000123.JPG", ShareMode.FRAME_LIGHT))
        assertEquals("P1000123_DARKROOM.jpg", LumixShareMath.exportFileName("P1000123.JPG", ShareMode.FRAME_DARK))
    }
}
