package io.github.bakaakari.opticlink.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface

/**
 * Platform half of the phone editor: decode upright, render an [EditRecipe], and store
 * the result as a new JPEG. The source Uri is only ever opened for reading.
 */
object LocalPhotoStudio {
    const val PREVIEW_SIDE = 1600
    /** Export cap: keeps 100MP sources inside a phone's heap while staying print-sharp. */
    const val EXPORT_SIDE = 6000
    private const val JPEG_QUALITY = 94
    private const val EDIT_DIR = "OpticLink/Edits"

    private val EXIF_KEEP = arrayOf(
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
    )

    fun decodeUpright(context: Context, uri: Uri, longest: Int): Bitmap? = runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val maxPixels = minOf(longest.toLong() * longest, Runtime.getRuntime().maxMemory() / 20)
        while (bounds.outWidth.toLong() * bounds.outHeight / sample / sample > maxPixels ||
            maxOf(bounds.outWidth, bounds.outHeight) / sample > longest * 1.3) sample *= 2
        val raw = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val orientation = resolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
        }
        val scale = longest.toFloat() / maxOf(raw.width, raw.height)
        if (scale < 1f) m.postScale(scale, scale)
        if (m.isIdentity) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also {
            if (it !== raw) raw.recycle()
        }
    }.getOrNull()

    /** Renders the recipe onto a new bitmap; the input is left untouched. */
    fun render(src: Bitmap, recipe: EditRecipe): Bitmap {
        val geo = if (recipe.frame == FrameStyle.NONE) null else FrameGeometry.of(src.width, src.height)
        val out = Bitmap.createBitmap(geo?.outWidth ?: src.width, geo?.outHeight ?: src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        when (recipe.frame) {
            FrameStyle.LIGHT -> canvas.drawColor(0xFFF4F1EA.toInt())
            FrameStyle.DARK -> canvas.drawColor(0xFF0B0C0E.toInt())
            FrameStyle.NONE -> Unit
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix(recipe.colorMatrix()))
        }
        canvas.drawBitmap(src, (geo?.side ?: 0).toFloat(), (geo?.top ?: 0).toFloat(), paint)
        return out
    }

    /** Saves a rendered copy beside the imports; never overwrites [source]. */
    fun saveCopy(context: Context, source: Uri, sourceName: String, recipe: EditRecipe): Uri? {
        if (!LocalMediaRules.isEditable(sourceName)) return null
        val full = decodeUpright(context, source, EXPORT_SIDE) ?: return null
        val rendered = try { render(full, recipe) } finally { full.recycle() }
        val resolver = context.contentResolver
        val name = LocalMediaRules.editedName(sourceName, recipe)
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$EDIT_DIR")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        var pending: Uri? = null
        return try {
            val target = resolver.insert(collection, values) ?: return null
            pending = target
            check(resolver.openOutputStream(target)?.use {
                rendered.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)
            } == true)
            copyExif(context, source, target)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                check(resolver.update(target, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null) > 0)
            }
            target
        } catch (_: Exception) {
            pending?.let { runCatching { resolver.delete(it, null, null) } }
            null
        } finally {
            rendered.recycle()
        }
    }

    private fun copyExif(context: Context, from: Uri, to: Uri) = runCatching {
        val resolver = context.contentResolver
        val tags = resolver.openInputStream(from)?.use { s ->
            val exif = ExifInterface(s)
            EXIF_KEEP.mapNotNull { tag -> exif.getAttribute(tag)?.let { tag to it } }
        }.orEmpty()
        if (tags.isEmpty()) return@runCatching
        resolver.openFileDescriptor(to, "rw")?.use { pfd ->
            val exif = ExifInterface(pfd.fileDescriptor)
            tags.forEach { (k, v) -> exif.setAttribute(k, v) }
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "OpticLink")
            exif.saveAttributes()
        }
    }
}
