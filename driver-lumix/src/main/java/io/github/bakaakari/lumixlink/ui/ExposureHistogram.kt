package io.github.bakaakari.lumixlink.ui

import android.graphics.Bitmap

/** Fast subsampled RGB + Rec.709 luminance histogram for live view and photo review. */
data class ExposureHistogram(
    val red: IntArray,
    val green: IntArray,
    val blue: IntArray,
    val luma: IntArray,
) {
    companion object {
        fun compute(bitmap: Bitmap, maxSamples: Int = 16_000): ExposureHistogram {
            val w = bitmap.width
            val h = bitmap.height
            val r = IntArray(256)
            val g = IntArray(256)
            val b = IntArray(256)
            val y = IntArray(256)
            if (w <= 0 || h <= 0) return ExposureHistogram(r, g, b, y)

            val total = w * h
            val step = kotlin.math.sqrt(total.toDouble() / maxSamples.coerceAtLeast(256)).toInt().coerceAtLeast(1)
            val row = IntArray(w)
            var py = 0
            while (py < h) {
                bitmap.getPixels(row, 0, w, 0, py, w, 1)
                var px = 0
                while (px < w) {
                    val c = row[px]
                    val rv = (c ushr 16) and 0xFF
                    val gv = (c ushr 8) and 0xFF
                    val bv = c and 0xFF
                    val yv = ((54 * rv + 183 * gv + 19 * bv) ushr 8).coerceIn(0, 255)
                    r[rv]++
                    g[gv]++
                    b[bv]++
                    y[yv]++
                    px += step
                }
                py += step
            }
            return ExposureHistogram(r, g, b, y)
        }
    }
}
