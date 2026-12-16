package io.github.bakaakari.opticlink

import io.github.bakaakari.opticlink.ui.PhotoPan
import org.junit.Assert.*
import org.junit.Test

class PhotoPanTest {
    @Test fun fittedOrLetterboxedImageLetsPagerSwipe() {
        assertFalse(PhotoPan.fit(400,800,900,600,1f).consumes(0f,0f,4f,1f))
        assertFalse(PhotoPan.fit(800,400,400,800,2f).consumes(0f,0f,4f,1f))
    }

    @Test fun onlyOutwardSwipesAtEdgesTurnPages() {
        val pan = PhotoPan.fit(400,800,800,400,2f)
        assertEquals(PhotoPan(200f,0f), pan)
        for (sign in listOf(1f,-1f)) {
            assertTrue(pan.consumes(0f,0f,sign,0f))
            assertTrue(pan.consumes(200f * sign,0f,-sign,0f))
            assertFalse(pan.consumes(200f * sign,0f,sign,0f))
        }
    }
}
