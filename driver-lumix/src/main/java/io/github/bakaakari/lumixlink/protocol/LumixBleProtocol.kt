package io.github.bakaakari.lumixlink.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Pure (JVM-testable) encoders and decoders for the LUMIX BLE GATT protocol used by
 * DC-TX3 / ZS300 / TZ300 and siblings of the Panasonic Image App family.
 * Clean-room implementation from protocol facts only.
 */
object LumixBleProtocol {

    const val MANUFACTURER_ID = 0x003A
    const val DEFAULT_CHALLENGE_KEY = -1875740628

    private fun uuid(s: String): UUID = UUID.fromString(s)

    // Session service
    val SERVICE_SESSION: UUID = uuid("054ac620-3214-11e6-ac0d-0002a5d5c51b")
    val CHAR_CLIENT_ID: UUID = uuid("8d08a420-3213-11e6-8aca-0002a5d5c51b")
    val CHAR_DEVICE_NAME: UUID = uuid("cd7a71a0-3213-11e6-8f56-0002a5d5c51b")
    val CHAR_CHALLENGE: UUID = uuid("03e23a31-a54c-40fa-a668-de9acdc910bb")
    val CHAR_AP_SSID: UUID = uuid("e206a5c0-3214-11e6-afe4-0002a5d5c51b")
    val CHAR_AP_PASSWORD: UUID = uuid("c97cf1a5-3c03-4290-8c1b-9e74b9500f54")
    val CHAR_CONNECT_MODE: UUID = uuid("e182ec40-3213-11e6-ab07-0002a5d5c51b")
    val CHAR_CONNECT_STATUS: UUID = uuid("e182ec41-3213-11e6-ab07-0002a5d5c51b")
    val CHAR_CAMERA_REQUEST: UUID = uuid("e182ec43-3213-11e6-ab07-0002a5d5c51b")

    // Wi-Fi service
    val SERVICE_WIFI: UUID = uuid("5ae57260-3214-11e6-979e-0002a5d5c51b")
    val CHAR_WIFI_MODE: UUID = uuid("0d6f1880-3217-11e6-a4cb-0002a5d5c51b")
    val CHAR_ROUTER_SSID: UUID = uuid("18345be0-3217-11e6-b56c-0002a5d5c51b")
    val CHAR_STA_CHECK: UUID = uuid("18345be1-3217-11e6-b56c-0002a5d5c51b")

    // Sending service
    val SERVICE_SENDING: UUID = uuid("6b005f20-3214-11e6-a5ac-0002a5d5c51b")
    val CHAR_CAMERA_IP: UUID = uuid("e1392720-3215-11e6-a035-0002a5d5c51b")
    val CHAR_TRANSFER_EVENT: UUID = uuid("48669da0-3217-11e6-b08d-0002a5d5c51b")

    // GPS service
    val SERVICE_GPS: UUID = uuid("1d74afe0-3214-11e6-8ab4-0002a5d5c51b")
    val CHAR_GPS_DATA: UUID = uuid("daff1bc0-3216-11e6-91c8-0002a5d5c51b")
    val CHAR_GPS_REQUEST: UUID = uuid("37701b80-32a7-11e6-bb83-0002a5d5c51b")

    // Clock service
    val SERVICE_CLOCK: UUID = uuid("34738720-3214-11e6-b66b-0002a5d5c51b")
    val CHAR_CLOCK_DATA: UUID = uuid("ead55e60-3216-11e6-a42e-0002a5d5c51b")
    val CHAR_CLOCK_REQUEST: UUID = uuid("4cf487c0-32a7-11e6-a50d-0002a5d5c51b")

    // BLE remote shutter service
    val SERVICE_REMOTE: UUID = uuid("7be5faae-475b-11e7-a919-92ebcb67fe33")
    val CHAR_REMOTE_CMD: UUID = uuid("7be5fd56-475b-11e7-a919-92ebcb67fe33")
    val CHAR_REMOTE_ACK: UUID = uuid("7be5fe6e-475b-11e7-a919-92ebcb67fe33")

    val CCCD: UUID = uuid("00002902-0000-1000-8000-00805f9b34fb")

    /** Every characteristic whose notifications we subscribe to when present. */
    val NOTIFY_CHARS: List<UUID> = listOf(
        CHAR_CONNECT_STATUS, CHAR_CAMERA_REQUEST, CHAR_STA_CHECK, CHAR_TRANSFER_EVENT,
        CHAR_GPS_REQUEST, CHAR_CLOCK_REQUEST, CHAR_REMOTE_ACK,
    )

    const val WIFI_MODE_SOFTAP: Byte = 0x01
    const val WIFI_MODE_STA: Byte = 0x02
    const val WIFI_MODE_QUERY: Byte = 0x03
    const val CONNECT_MODE_RECONNECT: Byte = 0x03
    const val CONNECT_MODE_PAIRING: Byte = 0x05

    const val GPS_REQ_START = 1
    const val GPS_REQ_STOP = 2
    const val GPS_REQ_LAST_FIX = 3

    /** GPS epoch (1980-01-06T00:00:00Z) expressed in Unix seconds. */
    const val GPS_EPOCH_UNIX_SEC = 315964800L
    const val ALTITUDE_UNAVAILABLE: Short = 0x7FFF

    enum class RemoteCommand(val code: Byte) {
        ARM(0x01), START_REMOTE(0x02), FINISH_REMOTE(0x03),
        SHUTTER_PRESS(0x04), SHUTTER_RELEASE(0x05),
        REC_PRESS(0x06), REC_RELEASE(0x07);

        fun bytes(): ByteArray = byteArrayOf(code)
    }

    enum class AdvertState(val code: Int) {
        NORMAL(0), SLEEP(1), WAKEUP(2), PAIRING(3),
        SLEEP_POW_OFF(4), SLEEP_POW_ON(5), SLEEP_POW_OFF_FAST(6), SLEEP_POW_ON_FAST(7),
        SLEEP_POW_ON_AUTOTRANS(8), SLEEP_POW_OFF_FAST_AUTOTRANS(9), SLEEP_POW_ON_FAST_AUTOTRANS(10),
        UNKNOWN(-1);

        val reportsPowerOff: Boolean
            get() = this == SLEEP_POW_OFF || this == SLEEP_POW_OFF_FAST || this == SLEEP_POW_OFF_FAST_AUTOTRANS

        companion object {
            fun of(code: Int): AdvertState = entries.firstOrNull { it.code == code } ?: UNKNOWN
        }
    }

    data class Advert(val state: AdvertState, val rawState: Int, val serial: String) {
        fun allowsAutoLink(target: String, started: Long, seen: Long, now: Long): Boolean =
            state == AdvertState.NORMAL && rawState == 0 && seen >= started &&
                now - seen in 0L..1_000_000_000L && MultiCameraPolicy.normalizeSerial(serial) == target
    }

    // ---- Client identity -------------------------------------------------------------

    private val CLIENT_PREFIX = byteArrayOf(0x4D, 0x45, 0x49, 0x30, 0x01, 0x00, 0x10, 0x00, 0x80.toByte(), 0x01)

    /** 16-byte client id `MEI0 0100 1000 8001 <seed>` written to [CHAR_CLIENT_ID]. */
    fun clientId(seed: ByteArray): ByteArray {
        require(seed.size == 6) { "seed must be 6 bytes" }
        return CLIENT_PREFIX + seed
    }

    /** The same identity as the Wi-Fi UDN used by `req_acc`: `4D454930-0100-1000-8001-<12 hex>`. */
    fun clientUdn(seed: ByteArray): String {
        require(seed.size == 6) { "seed must be 6 bytes" }
        return "4D454930-0100-1000-8001-" + seed.toHex()
    }

    fun deviceName(name: String): ByteArray = name.toByteArray(Charsets.US_ASCII)

    // ---- Credentials -------------------------------------------------------------------

    fun challengeKey(raw: ByteArray): Int {
        require(raw.size >= 4) { "challenge must be 4 bytes" }
        val challenge = ByteBuffer.wrap(raw, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        return if (challenge == 0) DEFAULT_CHALLENGE_KEY else challenge
    }

    fun decodeSsid(raw: ByteArray): String =
        String(raw, Charsets.UTF_8).trimEnd { it == '\u0000' || it.isWhitespace() }.trim { it.code < 0x20 }

    /**
     * Decodes the SoftAP password: each 4 B big-endian word is XOR-ed with [key] and
     * written back little-endian; byte 0 is the password length header, and text ends at
     * the first 0x00 or 0xFF terminator (verified on DC-TX3 68-byte payload).
     */
    fun decodePassword(raw: ByteArray, key: Int): String {
        val words = raw.size / 4
        if (words == 0) return ""
        val out = ByteBuffer.allocate(words * 4).order(ByteOrder.LITTLE_ENDIAN)
        val inBuf = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        repeat(words) { out.putInt(inBuf.int xor key) }
        val bytes = out.array()
        val sb = StringBuilder()
        for (i in 1 until bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0x00 || b == 0xFF) break
            sb.append(b.toChar())
        }
        return sb.toString().trim { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }
    }

    /** Inverse of [decodePassword]; used by tests and the simulator. */
    fun encodePassword(password: String, key: Int): ByteArray {
        val plain = byteArrayOf(password.length.toByte()) + password.toByteArray(Charsets.US_ASCII)
        val padded = ByteArray(((plain.size + 1 + 3) / 4) * 4) { 0xFF.toByte() }
        plain.copyInto(padded)
        val inBuf = ByteBuffer.wrap(padded).order(ByteOrder.LITTLE_ENDIAN)
        val out = ByteBuffer.allocate(padded.size).order(ByteOrder.BIG_ENDIAN)
        repeat(padded.size / 4) { out.putInt(inBuf.int xor key) }
        return out.array()
    }

    fun decodeIp(raw: ByteArray): String = decodeSsid(raw)

    // ---- GPS / clock -------------------------------------------------------------------

    /** 16 B little-endian location packet for [CHAR_GPS_DATA]. */
    fun gpsPacket(unixMillis: Long, latitude: Double, longitude: Double, altitudeMeters: Double?): ByteArray {
        val buf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        val gpsSec = (unixMillis / 1000L - GPS_EPOCH_UNIX_SEC).coerceIn(0L, 0xFFFFFFFFL)
        buf.putInt(gpsSec.toInt())
        buf.putInt((latitude * 1e7).roundToInt())
        buf.putInt((longitude * 1e7).roundToInt())
        val alt: Short = if (altitudeMeters == null || altitudeMeters.isNaN()) ALTITUDE_UNAVAILABLE
        else altitudeMeters.roundToInt().coerceIn(-32768, 32766).toShort()
        buf.putShort(alt)
        buf.put(0x41)
        buf.put(0x00)
        return buf.array()
    }

    /** 10 B little-endian clock packet for [CHAR_CLOCK_DATA]: UTC time + raw zone offset + DST flag. */
    fun clockPacket(unixMillis: Long, zone: TimeZone): ByteArray {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = unixMillis
        val buf = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(cal.get(Calendar.YEAR).toShort())
        buf.put((cal.get(Calendar.MONTH) + 1).toByte())
        buf.put(cal.get(Calendar.DAY_OF_MONTH).toByte())
        buf.put(cal.get(Calendar.HOUR_OF_DAY).toByte())
        buf.put(cal.get(Calendar.MINUTE).toByte())
        buf.put(cal.get(Calendar.SECOND).toByte())
        buf.putShort((zone.rawOffset / 60000).toShort())
        buf.put(if (zone.inDaylightTime(java.util.Date(unixMillis))) 1 else 0)
        return buf.array()
    }

    // ---- Advertising ---------------------------------------------------------------------

    /** Parses manufacturer data as Android returns it for id 0x003A (company id already stripped). */
    fun parseManufacturerPayload(payload: ByteArray?): Advert? {
        if (payload == null || payload.isEmpty()) return null
        val raw = payload[0].toInt() and 0xFF
        val serial = if (payload.size >= 6) payload.copyOfRange(1, 6).toHex() else payload.copyOfRange(1, payload.size).toHex()
        return Advert(AdvertState.of(raw), raw, serial)
    }

    /** Parses a raw advertising record (length/type/data structures) and finds the 0x003A block. */
    fun parseScanRecord(record: ByteArray?): Advert? {
        if (record == null) return null
        var i = 0
        while (i < record.size) {
            val len = record[i].toInt() and 0xFF
            if (len == 0 || i + 1 + len > record.size) break
            val type = record[i + 1].toInt() and 0xFF
            if (type == 0xFF && len >= 3) {
                val company = (record[i + 2].toInt() and 0xFF) or ((record[i + 3].toInt() and 0xFF) shl 8)
                if (company == MANUFACTURER_ID) {
                    return parseManufacturerPayload(record.copyOfRange(i + 4, i + 1 + len))
                }
            }
            i += 1 + len
        }
        return null
    }

    fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it.toInt() and 0xFF) }
}
