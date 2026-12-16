package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.validatedRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaResumeTest {
    @Test fun acceptsOnlyExactRemainingBytes() {
        assertEquals(100L, validatedRange("bytes 30-99/100", 30))
        for (bad in listOf(null, "bytes 29-99/100", "bytes 30-80/100", "bytes 30-100/100", "bytes 30-99/*")) {
            assertNull(validatedRange(bad, 30))
        }
    }
}
