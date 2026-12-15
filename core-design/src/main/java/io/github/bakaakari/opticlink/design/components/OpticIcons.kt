package io.github.bakaakari.opticlink.design.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Unified zero-bloat optical vector iconography for Optic Link (24dp viewport, 1.85dp stroke).
 * Covers Fujifilm, Panasonic Lumix, USB-C SD Card, GPS, Culling, QR, and Studio controls.
 */
object OpticIcons {
    private val stroke = SolidColor(Color.White)
    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(block).build()

    val Link: ImageVector by lazy {
        icon("Link") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(10f, 13f)
                arcToRelative(5f, 5f, 0f, false, false, 7.54f, 0.54f)
                lineToRelative(3f, -3f)
                arcToRelative(5f, 5f, 0f, false, false, -7.07f, -7.07f)
                lineToRelative(-1.72f, 1.71f)
            }
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(14f, 11f)
                arcToRelative(5f, 5f, 0f, false, false, -7.54f, -0.54f)
                lineToRelative(-3f, 3f)
                arcToRelative(5f, 5f, 0f, false, false, 7.07f, 7.07f)
                lineToRelative(1.71f, -1.71f)
            }
        }
    }

    val Camera: ImageVector by lazy {
        icon("Camera") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 7.5f); horizontalLineTo(7.5f); lineTo(9.2f, 5f); horizontalLineTo(14.8f); lineTo(16.5f, 7.5f)
                horizontalLineTo(20f); arcToRelative(2f, 2f, 0f, false, true, 2f, 2f); verticalLineTo(17.5f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f); horizontalLineTo(4f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f); verticalLineTo(9.5f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f); close()
            }
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 10f); arcToRelative(3.5f, 3.5f, 0f, true, false, 0.01f, 0f); close()
            }
        }
    }

    val Gallery: ImageVector by lazy {
        icon("Gallery") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 4f); horizontalLineTo(19f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f); verticalLineTo(18f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f); horizontalLineTo(5f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f); verticalLineTo(6f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f); close()
            }
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3.5f, 16.5f); lineTo(9f, 11f); lineTo(14f, 16f); lineTo(16.8f, 13.2f); lineTo(20.5f, 17f)
            }
            path(fill = stroke) {
                moveTo(15.5f, 8.8f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, 0f, 0.01f); close()
            }
        }
    }

    val Viewfinder: ImageVector by lazy {
        icon("Viewfinder") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 9f); verticalLineTo(6f); arcToRelative(2f, 2f, 0f, false, true, 2f, -2f); horizontalLineTo(9f)
                moveTo(15f, 4f); horizontalLineTo(18f); arcToRelative(2f, 2f, 0f, false, true, 2f, 2f); verticalLineTo(9f)
                moveTo(20f, 15f); verticalLineTo(18f); arcToRelative(2f, 2f, 0f, false, true, -2f, 2f); horizontalLineTo(15f)
                moveTo(9f, 20f); horizontalLineTo(6f); arcToRelative(2f, 2f, 0f, false, true, -2f, -2f); verticalLineTo(15f)
            }
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 9f); arcToRelative(3f, 3f, 0f, true, false, 0.01f, 0f); close()
            }
        }
    }

    val QrCode: ImageVector by lazy {
        icon("QrCode") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                // Top-left finder
                moveTo(4f, 4f); horizontalLineTo(10f); verticalLineTo(10f); horizontalLineTo(4f); close()
                // Top-right finder
                moveTo(14f, 4f); horizontalLineTo(20f); verticalLineTo(10f); horizontalLineTo(14f); close()
                // Bottom-left finder
                moveTo(4f, 14f); horizontalLineTo(10f); verticalLineTo(20f); horizontalLineTo(4f); close()
                // Bottom-right data modules
                moveTo(14f, 14f); horizontalLineTo(16.5f)
                moveTo(14f, 17.5f); verticalLineTo(20f)
                moveTo(17.5f, 17f); horizontalLineTo(20f); verticalLineTo(20f)
                moveTo(20f, 14f); verticalLineTo(14.5f)
            }
            path(fill = stroke) {
                moveTo(6.2f, 6.2f); horizontalLineTo(7.8f); verticalLineTo(7.8f); horizontalLineTo(6.2f); close()
                moveTo(16.2f, 6.2f); horizontalLineTo(17.8f); verticalLineTo(7.8f); horizontalLineTo(16.2f); close()
                moveTo(6.2f, 16.2f); horizontalLineTo(7.8f); verticalLineTo(17.8f); horizontalLineTo(6.2f); close()
            }
        }
    }

    val Flash: ImageVector by lazy {
        icon("Flash") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(13f, 2.5f); lineTo(5.5f, 13f); horizontalLineTo(12f); lineTo(11f, 21.5f)
                lineTo(18.5f, 11f); horizontalLineTo(12f); close()
            }
        }
    }

    val Shutter: ImageVector by lazy {
        icon("Shutter") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 3f); arcToRelative(9f, 9f, 0f, true, false, 0.01f, 0f); close()
            }
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 7.5f); arcToRelative(4.5f, 4.5f, 0f, true, false, 0.01f, 0f); close()
            }
        }
    }

    val Sliders: ImageVector by lazy {
        icon("Sliders") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round) {
                moveTo(4f, 6f); horizontalLineTo(10f)
                moveTo(14f, 6f); horizontalLineTo(20f)
                moveTo(4f, 12f); horizontalLineTo(14f)
                moveTo(18f, 12f); horizontalLineTo(20f)
                moveTo(4f, 18f); horizontalLineTo(8f)
                moveTo(12f, 18f); horizontalLineTo(20f)
            }
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 4f); arcToRelative(2f, 2f, 0f, true, false, 0.01f, 0f); close()
                moveTo(16f, 10f); arcToRelative(2f, 2f, 0f, true, false, 0.01f, 0f); close()
                moveTo(10f, 16f); arcToRelative(2f, 2f, 0f, true, false, 0.01f, 0f); close()
            }
        }
    }

    val Bluetooth: ImageVector by lazy {
        icon("Bluetooth") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(7f, 7f); lineTo(17f, 17f); lineTo(12f, 21f); verticalLineTo(3f); lineTo(17f, 7f); lineTo(7f, 17f)
            }
        }
    }

    val Wifi: ImageVector by lazy {
        icon("Wifi") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(3.5f, 9.5f); arcToRelative(12.5f, 12.5f, 0f, false, true, 17f, 0f)
                moveTo(6.8f, 13f); arcToRelative(7.8f, 7.8f, 0f, false, true, 10.4f, 0f)
                moveTo(10f, 16.3f); arcToRelative(3.2f, 3.2f, 0f, false, true, 4f, 0f)
            }
            path(fill = stroke) {
                moveTo(12f, 18.8f); arcToRelative(1.2f, 1.2f, 0f, true, true, 0f, 0.01f); close()
            }
        }
    }

    val SdCard: ImageVector by lazy {
        icon("SdCard") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 3f); horizontalLineTo(18f); arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
                verticalLineTo(19f); arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                horizontalLineTo(6f); arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                verticalLineTo(8.5f); lineTo(9f, 3f); close()
            }
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round) {
                moveTo(11f, 7f); verticalLineTo(10f)
                moveTo(14f, 7f); verticalLineTo(10f)
                moveTo(17f, 7f); verticalLineTo(10f)
            }
        }
    }

    val Gps: ImageVector by lazy {
        icon("Gps") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 5f); arcToRelative(7f, 7f, 0f, true, false, 0.01f, 0f); close()
                moveTo(12f, 2f); verticalLineTo(5f)
                moveTo(12f, 19f); verticalLineTo(22f)
                moveTo(2f, 12f); horizontalLineTo(5f)
                moveTo(19f, 12f); horizontalLineTo(22f)
            }
            path(fill = stroke) {
                moveTo(12f, 10.2f); arcToRelative(1.8f, 1.8f, 0f, true, true, 0f, 0.01f); close()
            }
        }
    }

    val Trash: ImageVector by lazy {
        icon("Trash") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 7f); horizontalLineTo(20f)
                moveTo(9f, 7f); verticalLineTo(4.5f); horizontalLineTo(15f); verticalLineTo(7f)
                moveTo(6f, 7f); lineTo(7f, 19.5f); arcToRelative(1.5f, 1.5f, 0f, false, false, 1.5f, 1.5f)
                horizontalLineTo(15.5f); arcToRelative(1.5f, 1.5f, 0f, false, false, 1.5f, -1.5f); lineTo(18f, 7f)
                moveTo(10f, 11f); verticalLineTo(17f)
                moveTo(14f, 11f); verticalLineTo(17f)
            }
        }
    }

    val Power: ImageVector by lazy {
        icon("Power") {
            path(stroke = stroke, strokeLineWidth = 1.95f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 3f); verticalLineTo(11.5f)
                moveTo(17.6f, 6.6f); arcToRelative(8f, 8f, 0f, true, true, -11.2f, 0f)
            }
        }
    }

    val Refresh: ImageVector by lazy {
        icon("Refresh") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(20f, 11f); arcToRelative(8f, 8f, 0f, true, false, -2.3f, 5.7f)
                moveTo(20f, 5f); verticalLineTo(11f); horizontalLineTo(14f)
            }
        }
    }

    val Check: ImageVector by lazy {
        icon("Check") {
            path(stroke = stroke, strokeLineWidth = 2.3f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7.5f)
            }
        }
    }

    val Back: ImageVector by lazy {
        icon("Back") {
            path(stroke = stroke, strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(19f, 12f); horizontalLineTo(5f)
                moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        icon("ChevronDown") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        icon("ChevronRight") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f)
            }
        }
    }

    val Star: ImageVector by lazy {
        icon("Star") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3.2f); lineTo(14.7f, 8.7f); lineTo(20.8f, 9.6f)
                lineTo(16.4f, 13.8f); lineTo(17.4f, 19.9f); lineTo(12f, 17f)
                lineTo(6.6f, 19.9f); lineTo(7.6f, 13.8f); lineTo(3.2f, 9.6f)
                lineTo(9.3f, 8.7f); close()
            }
        }
    }

    val StarFilled: ImageVector by lazy {
        icon("StarFilled") {
            path(fill = stroke) {
                moveTo(12f, 2.8f); lineTo(14.8f, 8.5f); lineTo(21.1f, 9.4f)
                lineTo(16.5f, 13.8f); lineTo(17.6f, 20.1f); lineTo(12f, 17.1f)
                lineTo(6.4f, 20.1f); lineTo(7.5f, 13.8f); lineTo(2.9f, 9.4f)
                lineTo(9.2f, 8.5f); close()
            }
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            path(stroke = stroke, strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round) {
                moveTo(6.5f, 6.5f); lineTo(17.5f, 17.5f)
                moveTo(17.5f, 6.5f); lineTo(6.5f, 17.5f)
            }
        }
    }

    val Share: ImageVector by lazy {
        icon("Share") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3.5f); verticalLineTo(15f)
                moveTo(7.5f, 8f); lineTo(12f, 3.5f); lineTo(16.5f, 8f)
                moveTo(5f, 14f); verticalLineTo(18.5f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, 2f); horizontalLineTo(17f)
                arcToRelative(2f, 2f, 0f, false, false, 2f, -2f); verticalLineTo(14f)
            }
        }
    }

    val Download: ImageVector by lazy {
        icon("Download") {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3.5f); verticalLineTo(15f)
                moveTo(7.5f, 10.5f); lineTo(12f, 15f); lineTo(16.5f, 10.5f)
                moveTo(5f, 18.5f); horizontalLineTo(19f)
            }
        }
    }

    val Copy: ImageVector by lazy {
        icon("Copy") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 9f); horizontalLineTo(19f); arcToRelative(1.5f, 1.5f, 0f, false, true, 1.5f, 1.5f)
                verticalLineTo(19f); arcToRelative(1.5f, 1.5f, 0f, false, true, -1.5f, 1.5f)
                horizontalLineTo(9f); arcToRelative(1.5f, 1.5f, 0f, false, true, -1.5f, -1.5f)
                verticalLineTo(10.5f); arcToRelative(1.5f, 1.5f, 0f, false, true, 1.5f, -1.5f); close()
                moveTo(5f, 15f); horizontalLineTo(4.5f); arcToRelative(1.5f, 1.5f, 0f, false, true, -1.5f, -1.5f)
                verticalLineTo(5f); arcToRelative(1.5f, 1.5f, 0f, false, true, 1.5f, -1.5f)
                horizontalLineTo(13.5f); arcToRelative(1.5f, 1.5f, 0f, false, true, 1.5f, 1.5f); verticalLineTo(5.5f)
            }
        }
    }

    val Timer: ImageVector by lazy {
        icon("Timer") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 3f); horizontalLineTo(15f)
                moveTo(12f, 6f); arcToRelative(8f, 8f, 0f, true, false, 0.01f, 0f); close()
                moveTo(12f, 14f); lineTo(15.5f, 10.5f)
            }
        }
    }

    val FilterNd: ImageVector by lazy {
        icon("FilterNd") {
            path(stroke = stroke, strokeLineWidth = 1.85f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 4f); arcToRelative(8f, 8f, 0f, true, false, 0.01f, 0f); close()
                moveTo(12f, 4f); verticalLineTo(20f)
                moveTo(12f, 8f); lineTo(17.5f, 13.5f)
                moveTo(12f, 13f); lineTo(16.5f, 17.5f)
            }
        }
    }
}
