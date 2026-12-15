package io.github.bakaakari.lumixlink.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import io.github.bakaakari.lumixlink.protocol.LumixCameraModel
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ShareMode { ORIGINAL, HD, FRAME_LIGHT, FRAME_DARK }

data class ExifOverlay(
    val model: String? = null,
    val focalMm: String? = null,
    val aperture: String? = null,
    val shutter: String? = null,
    val iso: String? = null,
    val photoStyle: String? = null,
    val date: String? = null,
)

data class FrameMetrics(
    val border: Int,
    val bottomBar: Int,
    val canvasW: Int,
    val canvasH: Int,
    val dotRadius: Float,
    val titleSize: Float,
    val metaSize: Float,
)

/**
 * Pure (JVM-testable) geometry & typography math for Lumix Red-Ring EXIF watermark frames.
 */
object LumixShareMath {
    const val HD_MAX_SIDE = 2560
    const val FRAME_MAX_SIDE = 2400

    fun fitDimensions(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || maxSide <= 0) return width to height
        val longest = max(width, height)
        if (longest <= maxSide) return width to height
        val scale = maxSide.toDouble() / longest.toDouble()
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }

    fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
        var s = 1
        while (width / (s * 2) >= maxSide || height / (s * 2) >= maxSide) {
            s *= 2
        }
        return s
    }

    fun frameMetrics(photoW: Int, photoH: Int): FrameMetrics {
        val base = min(photoW, photoH).coerceAtLeast(320)
        val border = (base * 0.042f).roundToInt().coerceIn(24, 110)
        val bottomBar = (base * 0.145f).roundToInt().coerceIn(108, 340)
        val dotRadius = (bottomBar * 0.135f).coerceIn(10f, 32f)
        val titleSize = (bottomBar * 0.255f).coerceIn(22f, 68f)
        val metaSize = (bottomBar * 0.185f).coerceIn(16f, 48f)
        return FrameMetrics(
            border = border,
            bottomBar = bottomBar,
            canvasW = photoW + border * 2,
            canvasH = photoH + border + bottomBar,
            dotRadius = dotRadius,
            titleSize = titleSize,
            metaSize = metaSize,
        )
    }

    fun formatExifSpecs(exif: ExifOverlay): String =
        listOfNotNull(
            exif.focalMm?.takeIf { it.isNotBlank() },
            exif.aperture?.takeIf { it.isNotBlank() },
            exif.shutter?.takeIf { it.isNotBlank() },
            exif.iso?.takeIf { it.isNotBlank() },
        ).joinToString("   ")

    fun formatBrandTitle(exif: ExifOverlay): String {
        val raw = exif.model?.trim().orEmpty()
        if (raw.isEmpty()) return "LUMIX"
        LumixCameraModel.identify(raw)?.let { return it.canonicalModel }
        return if (raw.startsWith("LUMIX", ignoreCase = true)) raw else "LUMIX $raw"
    }

    fun exportFileName(title: String, mode: ShareMode): String {
        val stem = title.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "LUMIX" }
        val suffix = when (mode) {
            ShareMode.ORIGINAL -> ""
            ShareMode.HD -> "_HD"
            ShareMode.FRAME_LIGHT -> "_FRAME"
            ShareMode.FRAME_DARK -> "_DARKROOM"
        }
        return "${stem}${suffix}.jpg"
    }
}

/**
 * Renders and exports Original, HD (2560px), Paper Red-Ring Frame, or Obsidian Darkroom Frame
 * JPEGs into `cacheDir/shared/` and hands out a `FileProvider` URI for Android share sheets.
 */
object LumixShareExport {
    private const val SHARED_DIR = "shared"
    private const val MAX_CACHED_EXPORTS = 12

    private val EXIF_COPY_TAGS = arrayOf(
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP,
    )

    fun parseExif(bytes: ByteArray, fallbackModel: String? = null): ExifOverlay = runCatching {
        val e = ExifInterface(ByteArrayInputStream(bytes))
        val focal35 = e.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        val focalRaw = e.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
        val focal = when {
            focal35 > 0 -> "${focal35}mm"
            focalRaw > 0.0 -> "${focalRaw.roundToInt()}mm"
            else -> null
        }
        val fNum = e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
            .takeIf { it > 0.0 }
            ?.let { if (it == it.roundToInt().toDouble()) "F${it.roundToInt()}" else String.format(Locale.US, "F%.1f", it) }
        val exp = e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
            .takeIf { it > 0.0 }
            ?.let { if (it < 0.99) "1/${(1.0 / it).roundToInt()}s" else String.format(Locale.US, "%.1fs", it).removeSuffix(".0s").let { s -> if (s.endsWith("s")) s else "${s}s" } }
        val iso = e.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
            ?.takeIf { it.isNotBlank() }
            ?.let { "ISO $it" }
        val date = e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?.takeIf { it.length >= 10 }
            ?.substring(0, 10)
            ?.replace(':', '.')
        ExifOverlay(
            model = e.getAttribute(ExifInterface.TAG_MODEL) ?: fallbackModel,
            focalMm = focal,
            aperture = fNum,
            shutter = exp,
            iso = iso,
            photoStyle = null,
            date = date,
        )
    }.getOrDefault(ExifOverlay(model = fallbackModel))

    fun export(
        context: Context,
        jpegBytes: ByteArray,
        title: String,
        mode: ShareMode,
        fallbackModel: String? = null,
    ): Uri {
        val dir = File(context.cacheDir, SHARED_DIR).apply { mkdirs() }
        pruneOld(dir)
        val outFile = File(dir, LumixShareMath.exportFileName(title, mode))

        if (mode == ShareMode.ORIGINAL) {
            outFile.writeBytes(jpegBytes)
            return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        }

        val exif = parseExif(jpegBytes, fallbackModel)
        val maxSide = if (mode == ShareMode.HD) LumixShareMath.HD_MAX_SIDE else LumixShareMath.FRAME_MAX_SIDE
        val oriented = decodeOriented(jpegBytes, maxSide)

        val finalBmp = when (mode) {
            ShareMode.HD -> oriented
            ShareMode.FRAME_LIGHT -> renderFrame(oriented, exif, dark = false).also { if (it !== oriented) oriented.recycle() }
            ShareMode.FRAME_DARK -> renderFrame(oriented, exif, dark = true).also { if (it !== oriented) oriented.recycle() }
            ShareMode.ORIGINAL -> oriented
        }

        FileOutputStream(outFile).use { fos ->
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 92, fos)
        }
        finalBmp.recycle()

        copyExif(jpegBytes, outFile)
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
    }

    fun shareIntent(uri: Uri, title: String): Intent = Intent(Intent.ACTION_SEND).apply {
        type = "image/jpeg"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, title)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun decodeOriented(bytes: ByteArray, maxSide: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = LumixShareMath.sampleSize(bounds.outWidth, bounds.outHeight, maxSide)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: throw IllegalStateException("JPEG decode failed")

        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        }
        val rotated = if (!matrix.isIdentity) {
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also { raw.recycle() }
        } else {
            raw
        }

        val (tw, th) = LumixShareMath.fitDimensions(rotated.width, rotated.height, maxSide)
        return if (tw != rotated.width || th != rotated.height) {
            Bitmap.createScaledBitmap(rotated, tw, th, true).also { rotated.recycle() }
        } else {
            rotated
        }
    }

    private fun renderFrame(photo: Bitmap, exif: ExifOverlay, dark: Boolean): Bitmap {
        val m = LumixShareMath.frameMetrics(photo.width, photo.height)
        val out = Bitmap.createBitmap(m.canvasW, m.canvasH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        // Gallery Paper vs Obsidian Darkroom background
        val bgColor = if (dark) Color.parseColor("#0B0C0E") else Color.parseColor("#F6F4EF")
        val primaryText = if (dark) Color.parseColor("#F5F7FA") else Color.parseColor("#141619")
        val secondaryText = if (dark) Color.parseColor("#98A2B3") else Color.parseColor("#636B78")
        val hairlineColor = if (dark) Color.parseColor("#2A2E38") else Color.parseColor("#E3DFD6")
        val crimson = Color.parseColor("#E11D48")

        canvas.drawColor(bgColor)

        // Photo with subtle precision hairline border
        val photoLeft = m.border.toFloat()
        val photoTop = m.border.toFloat()
        canvas.drawBitmap(photo, photoLeft, photoTop, Paint(Paint.FILTER_BITMAP_FLAG))

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = hairlineColor
            strokeWidth = max(1.5f, m.border * 0.025f)
        }
        canvas.drawRect(
            RectF(photoLeft, photoTop, photoLeft + photo.width, photoTop + photo.height),
            strokePaint,
        )

        // Footer baseline & anchor geometry
        val footerTop = photoTop + photo.height
        val footerCenterY = footerTop + m.bottomBar * 0.52f
        val leftX = photoLeft + m.border * 0.12f
        val rightX = photoLeft + photo.width - m.border * 0.12f

        // Left: Signature Panasonic Crimson Dot + LUMIX Model Name
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = crimson }
        val dotCx = leftX + m.dotRadius
        canvas.drawCircle(dotCx, footerCenterY, m.dotRadius, dotPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryText
            textSize = m.titleSize
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.06f
        }
        val brandTitle = LumixShareMath.formatBrandTitle(exif)
        val titleX = dotCx + m.dotRadius * 2.1f
        val titleY = footerCenterY - (titlePaint.ascent() + titlePaint.descent()) / 2f
        canvas.drawText(brandTitle, titleX, titleY, titlePaint)

        // Right: Precision Monospace EXIF Telemetry (+ optional capture date beneath)
        val specs = LumixShareMath.formatExifSpecs(exif)
        val dateText = exif.date
        val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryText
            textSize = m.metaSize
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textAlign = Paint.Align.RIGHT
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = secondaryText
            textSize = m.metaSize * 0.78f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textAlign = Paint.Align.RIGHT
        }

        if (specs.isNotBlank() && !dateText.isNullOrBlank()) {
            canvas.drawText(specs, rightX, footerCenterY - m.metaSize * 0.18f, specPaint)
            canvas.drawText(dateText, rightX, footerCenterY + m.metaSize * 0.92f, subPaint)
        } else if (specs.isNotBlank()) {
            val y = footerCenterY - (specPaint.ascent() + specPaint.descent()) / 2f
            canvas.drawText(specs, rightX, y, specPaint)
        } else if (!dateText.isNullOrBlank()) {
            val y = footerCenterY - (subPaint.ascent() + subPaint.descent()) / 2f
            canvas.drawText(dateText, rightX, y, subPaint)
        }

        return out
    }

    private fun copyExif(srcBytes: ByteArray, dstFile: File) = runCatching {
        val src = ExifInterface(ByteArrayInputStream(srcBytes))
        val dst = ExifInterface(dstFile.absolutePath)
        for (tag in EXIF_COPY_TAGS) {
            val v = src.getAttribute(tag)
            if (v != null) dst.setAttribute(tag, v)
        }
        dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        dst.saveAttributes()
    }

    private fun pruneOld(dir: File) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        if (files.size > MAX_CACHED_EXPORTS) {
            files.drop(MAX_CACHED_EXPORTS).forEach { runCatching { it.delete() } }
        }
    }
}
