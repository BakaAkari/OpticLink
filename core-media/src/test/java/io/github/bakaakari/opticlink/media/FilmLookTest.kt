package io.github.bakaakari.opticlink.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmLookTest {
    @Test fun zeroStrengthIsIdentity() {
        FilmPreset.entries.forEach { p ->
            assertEquals(Triple(120, 60, 200), FilmLook.apply(FilmLook.compose(p, 0f, 0f), 120, 60, 200))
        }
    }

    @Test fun monoFullStrengthIsGray() {
        val (r, g, b) = FilmLook.apply(FilmLook.compose(FilmPreset.ACROS, 1f, 0f), 200, 40, 90)
        assertEquals(r, g); assertEquals(g, b)
    }

    @Test fun halfStrengthIsBetween() {
        val full = FilmLook.apply(FilmLook.compose(FilmPreset.ACROS, 1f, 0f), 200, 40, 90).first
        val half = FilmLook.apply(FilmLook.compose(FilmPreset.ACROS, 0.5f, 0f), 200, 40, 90).first
        assertTrue(half in minOf(full, 200)..maxOf(full, 200))
    }

    @Test fun exposureOneStopDoubles() {
        assertEquals(Triple(100, 50, 20), FilmLook.apply(FilmLook.compose(FilmPreset.NONE, 1f, 1f), 50, 25, 10))
        assertEquals(255, FilmLook.apply(FilmLook.compose(FilmPreset.NONE, 1f, 3f), 200, 0, 0).first)
    }

    @Test fun recipeIdentity() {
        assertTrue(EditRecipe().isIdentity)
        assertFalse(EditRecipe(frame = FrameStyle.DARK).isIdentity)
        assertTrue(EditRecipe(preset = FilmPreset.VELVIA, strength = 0f).isIdentity)
    }

    @Test fun frameGeometryAddsMargins() {
        val g = FrameGeometry.of(6000, 4000)
        assertEquals(6000 + 2 * g.side, g.outWidth)
        assertEquals(4000 + g.top + g.bottom, g.outHeight)
        assertTrue(g.bottom > g.side)
    }

    @Test fun rawNeverEditableOrJpeg() {
        listOf("DSCF0001.RAF", "P1000001.RW2", "x.dng").forEach {
            assertFalse(LocalMediaRules.isEditable(it))
            assertFalse(LocalMediaRules.mimeOf(it) == "image/jpeg")
        }
        assertTrue(LocalMediaRules.isEditable("DSCF0001.JPG"))
        assertFalse(LocalMediaRules.isEditable("clip.MOV"))
    }

    @Test fun batchMimes() {
        assertEquals("image/jpeg", LocalMediaRules.batchMime(listOf("a.jpg", "b.JPG")))
        assertEquals("image/*", LocalMediaRules.batchMime(listOf("a.jpg", "b.hif")))
        assertEquals("*/*", LocalMediaRules.batchMime(listOf("a.jpg", "b.rw2")))
        assertEquals("video/*", LocalMediaRules.batchMime(listOf("a.mp4", "b.mov")))
    }

    @Test fun editedNameKeepsOriginal() {
        assertEquals("DSCF0001_OL_CC_FL.jpg", LocalMediaRules.editedName("DSCF0001.JPG", EditRecipe(FilmPreset.CLASSIC_CHROME, 0.7f, 0f, FrameStyle.LIGHT)))
        assertEquals("P100_OL.jpg", LocalMediaRules.editedName("P100.JPG", EditRecipe(exposureEv = 0.3f)))
    }

    @Test fun paging() {
        assertTrue(PageMath.hasMore(300, 120))
        assertFalse(PageMath.hasMore(120, 120))
        assertEquals(1, PageMath.nextPageIndex(120, 120))
        assertEquals(2, PageMath.nextPageIndex(240, 120))
    }
}
