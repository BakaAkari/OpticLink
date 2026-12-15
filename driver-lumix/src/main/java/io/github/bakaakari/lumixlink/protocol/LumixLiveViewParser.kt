package io.github.bakaakari.lumixlink.protocol

/** Extracts the JPEG frame from one LUMIX live-view UDP datagram. */
object LumixLiveViewParser {
    const val BASE_HEADER = 32

    /** Header length per the camera: big-endian u16 at bytes 30..31 plus the fixed 32 bytes. */
    fun headerOffset(data: ByteArray, length: Int = data.size): Int {
        if (length < BASE_HEADER) return -1
        return (((data[30].toInt() and 0xFF) shl 8) or (data[31].toInt() and 0xFF)) + BASE_HEADER
    }

    fun extractJpeg(data: ByteArray, length: Int = data.size): ByteArray? {
        val len = length.coerceAtMost(data.size)
        if (len < 4) return null
        val offset = headerOffset(data, len)
        if (offset in 0..(len - 4) && isSoi(data, offset)) {
            return data.copyOfRange(offset, trimToEoi(data, offset, len))
        }
        // Fallback: scan for SOI … last EOI.
        var soi = -1
        for (i in 0 until len - 1) if (isSoi(data, i)) { soi = i; break }
        if (soi < 0) return null
        var eoi = -1
        var i = len - 2
        while (i > soi) {
            if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD9.toByte()) { eoi = i; break }
            i--
        }
        if (eoi < 0) return null
        return data.copyOfRange(soi, eoi + 2)
    }

    private fun isSoi(d: ByteArray, i: Int) = d[i] == 0xFF.toByte() && d[i + 1] == 0xD8.toByte()

    /** End index (exclusive) after the last EOI marker, or [len] when none. */
    private fun trimToEoi(d: ByteArray, start: Int, len: Int): Int {
        var i = len - 2
        while (i > start) {
            if (d[i] == 0xFF.toByte() && d[i + 1] == 0xD9.toByte()) return i + 2
            i--
        }
        return len
    }
}
