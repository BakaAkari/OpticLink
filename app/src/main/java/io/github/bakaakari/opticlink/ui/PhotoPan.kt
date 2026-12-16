package io.github.bakaakari.opticlink.ui

import kotlin.math.abs

internal data class PhotoPan(val x: Float, val y: Float) {
    fun consumes(px: Float, py: Float, dx: Float, dy: Float): Boolean {
        if (abs(dx) > abs(dy)) return x > 0 && if (dx > 0) px < x else px > -x
        return y > 0 && dy != 0f
    }

    companion object {
        fun fit(w: Int, h: Int, iw: Int, ih: Int, zoom: Float): PhotoPan {
            if (zoom <= 1.01f || minOf(w, h, iw, ih) <= 0) return PhotoPan(0f, 0f)
            val factor = minOf(w.toFloat() / iw, h.toFloat() / ih) * zoom
            return PhotoPan(maxOf(0f, (iw * factor - w) / 2), maxOf(0f, (ih * factor - h) / 2))
        }
    }
}
