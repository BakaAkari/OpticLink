package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.LatestFrameSlot
import io.github.bakaakari.lumixlink.protocol.LumixLiveViewParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LumixLiveViewParserTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())

    private fun packet(ext: Int, payload: ByteArray, trailing: ByteArray = ByteArray(0)): ByteArray {
        val h = ByteArray(32 + ext)
        h[30] = (ext shr 8).toByte(); h[31] = ext.toByte()
        return h + payload + trailing
    }

    @Test fun headerOffsetExtraction() {
        val p = packet(0x0102, jpeg)
        assertEquals(32 + 0x0102, LumixLiveViewParser.headerOffset(p))
        assertArrayEquals(jpeg, LumixLiveViewParser.extractJpeg(p))
    }

    @Test fun trimsTrailingGarbageAfterEoi() {
        val p = packet(8, jpeg, byteArrayOf(0, 0, 0))
        assertArrayEquals(jpeg, LumixLiveViewParser.extractJpeg(p))
    }

    @Test fun respectsDatagramLength() {
        val p = packet(4, jpeg) + ByteArray(100) { 0x55 }
        assertArrayEquals(jpeg, LumixLiveViewParser.extractJpeg(p, 32 + 4 + jpeg.size))
    }

    @Test fun fallsBackToSoiEoiScanWhenHeaderLies() {
        val p = ByteArray(40)
        p[30] = 0x7F; p[31] = 0x00 // offset far past the end
        val full = p + jpeg
        assertArrayEquals(jpeg, LumixLiveViewParser.extractJpeg(full))
    }

    @Test fun corruptPacketsAreSafe() {
        assertNull(LumixLiveViewParser.extractJpeg(ByteArray(0)))
        assertNull(LumixLiveViewParser.extractJpeg(ByteArray(3)))
        assertNull(LumixLiveViewParser.extractJpeg(ByteArray(64)))
        // SOI without EOI
        assertNull(LumixLiveViewParser.extractJpeg(ByteArray(40) + byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9, 9)))
        assertEquals(-1, LumixLiveViewParser.headerOffset(ByteArray(10)))
        // length larger than buffer is clamped
        assertArrayEquals(jpeg, LumixLiveViewParser.extractJpeg(packet(0, jpeg), 10_000))
    }

    @Test fun latestFrameWins() {
        val slot = LatestFrameSlot()
        slot.offer(byteArrayOf(1)); slot.offer(byteArrayOf(2)); slot.offer(byteArrayOf(3))
        assertArrayEquals(byteArrayOf(3), slot.take())
        assertNull(slot.take())
        assertEquals(2, slot.dropped)
        assertEquals(3, slot.received)
    }
}
