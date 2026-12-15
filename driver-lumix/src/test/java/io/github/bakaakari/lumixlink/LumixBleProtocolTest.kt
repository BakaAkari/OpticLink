package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol
import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol.AdvertState
import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol.RemoteCommand
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.SimpleTimeZone
import java.util.TimeZone

class LumixBleProtocolTest {
    private val seed = byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x9A.toByte(), 0xBC.toByte())

    @Test fun clientIdIsMei0PlusSeed() {
        val id = LumixBleProtocol.clientId(seed)
        assertEquals(16, id.size)
        assertArrayEquals(
            byteArrayOf(0x4D, 0x45, 0x49, 0x30, 0x01, 0x00, 0x10, 0x00, 0x80.toByte(), 0x01, 0x12, 0x34, 0x56, 0x78, 0x9A.toByte(), 0xBC.toByte()),
            id,
        )
        assertEquals("4D454930-0100-1000-8001-123456789ABC", LumixBleProtocol.clientUdn(seed))
    }

    @Test fun challengeZeroUsesDefaultKey() {
        assertEquals(-1875740628, LumixBleProtocol.challengeKey(byteArrayOf(0, 0, 0, 0)))
        assertEquals(0x01020304, LumixBleProtocol.challengeKey(byteArrayOf(1, 2, 3, 4)))
    }

    @Test fun passwordRoundTripWithChallenge() {
        val key = LumixBleProtocol.challengeKey(byteArrayOf(0x11, 0x22, 0x33, 0x44))
        val enc = LumixBleProtocol.encodePassword("a1b2c3d4e5", key)
        assertEquals(0, enc.size % 4)
        assertEquals("a1b2c3d4e5", LumixBleProtocol.decodePassword(enc, key))
    }

    @Test fun passwordDecodeWithZeroChallengeKnownVector() {
        val key = LumixBleProtocol.challengeKey(ByteArray(4))
        // Hand-built: plain LE words [len,'a','b','c'] ['d',FF,FF,FF], each XOR key, stored big-endian.
        val plain = byteArrayOf(4, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(), 'd'.code.toByte(), -1, -1, -1)
        val le = ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN)
        val raw = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
        raw.putInt(le.int xor key); raw.putInt(le.int xor key)
        assertEquals("abcd", LumixBleProtocol.decodePassword(raw.array(), key))
        assertEquals("", LumixBleProtocol.decodePassword(ByteArray(3), key))
    }

    @Test fun passwordDecodeStopsAtNulPaddingFromTx3Capture() {
        // Real DC-TX3 68-byte layout: [len, ASCII..., 0x00..., 0xFF, 0xFF, 0xFF] XOR challenge key
        val key = LumixBleProtocol.challengeKey(byteArrayOf(0x77, 0x9E.toByte(), 0x36, 0x68))
        val plain = ByteArray(16) { 0x00 }
        plain[0] = 5
        "tx3pw".toByteArray(Charsets.US_ASCII).copyInto(plain, 1)
        plain[12] = 'X'.code.toByte() // trailing junk after NUL must be ignored
        plain[13] = 0xFF.toByte(); plain[14] = 0xFF.toByte(); plain[15] = 0xFF.toByte()
        val le = ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN)
        val raw = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
        repeat(4) { raw.putInt(le.int xor key) }
        assertEquals("tx3pw", LumixBleProtocol.decodePassword(raw.array(), key))
    }

    @Test fun ssidTrimsNulAndWhitespace() {
        assertEquals("TX3-ABC123", LumixBleProtocol.decodeSsid("TX3-ABC123\u0000\u0000  ".toByteArray()))
    }

    @Test fun gpsPacketLayout() {
        val unixMs = (315964800L + 1_000_000L) * 1000L
        val p = LumixBleProtocol.gpsPacket(unixMs, 31.2304, -121.4737, 12.6)
        assertEquals(16, p.size)
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1_000_000, b.int)
        assertEquals(312304000, b.int)
        assertEquals(-1214737000, b.int)
        assertEquals(13.toShort(), b.short)
        assertEquals(0x41.toByte(), b.get())
        assertEquals(0.toByte(), b.get())
    }

    @Test fun gpsPacketNegativeLatAndNoAltitude() {
        val p = LumixBleProtocol.gpsPacket(1_700_000_000_000L, -33.8688, 151.2093, null)
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals((1_700_000_000L - 315964800L).toInt(), b.int)
        assertEquals(-338688000, b.int)
        assertEquals(1512093000, b.int)
        assertEquals(0x7FFF.toShort(), b.short)
    }

    @Test fun clockPacketUtcWithZoneAndDst() {
        // 2026-07-01T12:34:56Z
        val ms = 1782909296000L
        val zone = SimpleTimeZone(-5 * 3600_000, "TEST", 2, 1, 0, 0, 10, 1, 0, 0) // DST Mar..Nov
        val p = LumixBleProtocol.clockPacket(ms, zone)
        assertEquals(10, p.size)
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2026, b.short.toInt())
        assertEquals(7, b.get().toInt()); assertEquals(1, b.get().toInt())
        assertEquals(12, b.get().toInt()); assertEquals(34, b.get().toInt()); assertEquals(56, b.get().toInt())
        assertEquals(-300, b.short.toInt())
        assertEquals(1, b.get().toInt())
        val shanghai = LumixBleProtocol.clockPacket(ms, TimeZone.getTimeZone("Asia/Shanghai"))
        assertEquals(480, ByteBuffer.wrap(shanghai, 7, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
        assertEquals(0, shanghai[9].toInt())
    }

    @Test fun manufacturerAdvertParsing() {
        val record = byteArrayOf(
            0x02, 0x01, 0x06,
            0x09, 0xFF.toByte(), 0x3A, 0x00, 0x07, 0x0A, 0x1B, 0x2C, 0x3D, 0x4E,
            0x00,
        )
        val ad = LumixBleProtocol.parseScanRecord(record)!!
        assertEquals(AdvertState.SLEEP_POW_ON_FAST, ad.state)
        assertEquals("0A1B2C3D4E", ad.serial)
        assertEquals(AdvertState.PAIRING, LumixBleProtocol.parseManufacturerPayload(byteArrayOf(3, 1, 2, 3, 4, 5))!!.state)
        assertEquals(AdvertState.SLEEP_POW_ON_FAST_AUTOTRANS, AdvertState.of(10))
        assertEquals(AdvertState.UNKNOWN, AdvertState.of(42))
        assertNull(LumixBleProtocol.parseScanRecord(byteArrayOf(0x02, 0x01, 0x06)))
        assertNull(LumixBleProtocol.parseScanRecord(byteArrayOf(0x09, 0xFF.toByte(), 0x3A))) // truncated
    }

    @Test fun remoteShutterCommands() {
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5, 6, 7), RemoteCommand.entries.map { it.code })
        assertArrayEquals(byteArrayOf(0x04), RemoteCommand.SHUTTER_PRESS.bytes())
        assertArrayEquals(byteArrayOf(0x07), RemoteCommand.REC_RELEASE.bytes())
    }
}
