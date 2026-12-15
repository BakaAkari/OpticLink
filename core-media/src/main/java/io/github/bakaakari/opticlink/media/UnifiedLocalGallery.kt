package io.github.bakaakari.opticlink.media

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import io.github.bakaakari.opticlink.api.CameraBrand

data class UnifiedLocalItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val bucket: String,
    val brand: CameraBrand,
    val sizeBytes: Long,
    val dateTakenMs: Long,
    val isVideo: Boolean,
    val isRaw: Boolean,
    val durationMs: Long = 0L,
) {
    val stableKey: String get() = "${bucket.lowercase()}:${name.lowercase()}:$sizeBytes"
}

/**
 * Queries Android MediaStore for locally imported camera assets across all supported
 * Optic Link / Fujifilm / Lumix / SD Card folders in DCIM and Pictures.
 */
object UnifiedLocalGallery {

    fun queryImportedMedia(context: Context, limit: Int = 300): List<UnifiedLocalItem> {
        val items = ArrayList<UnifiedLocalItem>()
        queryImages(context, items, limit)
        queryVideos(context, items, limit / 2)
        items.sortByDescending { it.dateTakenMs }
        return if (items.size > limit) items.subList(0, limit) else items
    }

    private fun isCameraAlbum(relativePath: String?, bucketName: String?): Boolean {
        val rel = (relativePath ?: "").lowercase()
        val bucket = (bucketName ?: "").lowercase()
        return rel.contains("opticlink") ||
            rel.contains("lumix") ||
            rel.contains("fuji") ||
            rel.contains("gfx") ||
            rel.contains("x100") ||
            rel.contains("x-t") ||
            rel.contains("x-h") ||
            rel.contains("x-pro") ||
            rel.contains("x-e") ||
            rel.contains("x-s") ||
            rel.contains("ffsync") ||
            bucket.contains("opticlink") ||
            bucket.contains("lumix") ||
            bucket.contains("fuji") ||
            bucket.contains("gfx") ||
            bucket.contains("ffsync")
    }

    private fun queryImages(context: Context, out: MutableList<UnifiedLocalItem>, limit: Int) {
        val cols = buildList {
            add(MediaStore.Images.Media._ID)
            add(MediaStore.Images.Media.DISPLAY_NAME)
            add(MediaStore.Images.Media.SIZE)
            add(MediaStore.Images.Media.DATE_TAKEN)
            add(MediaStore.Images.Media.DATE_MODIFIED)
            add(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Images.Media.RELATIVE_PATH)
            }
        }.toTypedArray()

        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                cols,
                null,
                null,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC",
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val iSize = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val iTaken = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                val iMod = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                val iBucket = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val iRel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                } else -1

                while (c.moveToNext() && out.size < limit) {
                    val name = c.getString(iName) ?: continue
                    val bucket = c.getString(iBucket) ?: ""
                    val rel = if (iRel >= 0) c.getString(iRel) else null
                    if (!isCameraAlbum(rel, bucket)) continue
                    val id = c.getLong(iId)
                    val size = c.getLong(iSize)
                    val taken = c.getLong(iTaken).takeIf { it > 0L } ?: (c.getLong(iMod) * 1000L)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    out += UnifiedLocalItem(
                        id = id,
                        uri = uri,
                        name = name,
                        bucket = bucket,
                        brand = UniversalSdPolicy.inferBrand(name, "$bucket ${rel.orEmpty()}"),
                        sizeBytes = size,
                        dateTakenMs = taken,
                        isVideo = false,
                        isRaw = UniversalSdPolicy.isRaw(name),
                    )
                }
            }
        }
    }

    private fun queryVideos(context: Context, out: MutableList<UnifiedLocalItem>, limit: Int) {
        val cols = buildList {
            add(MediaStore.Video.Media._ID)
            add(MediaStore.Video.Media.DISPLAY_NAME)
            add(MediaStore.Video.Media.SIZE)
            add(MediaStore.Video.Media.DATE_TAKEN)
            add(MediaStore.Video.Media.DATE_MODIFIED)
            add(MediaStore.Video.Media.DURATION)
            add(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.RELATIVE_PATH)
            }
        }.toTypedArray()

        var added = 0
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                cols,
                null,
                null,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC",
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val iSize = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val iTaken = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_TAKEN)
                val iMod = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                val iDur = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val iBucket = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val iRel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                } else -1

                while (c.moveToNext() && added < limit) {
                    val name = c.getString(iName) ?: continue
                    val bucket = c.getString(iBucket) ?: ""
                    val rel = if (iRel >= 0) c.getString(iRel) else null
                    if (!isCameraAlbum(rel, bucket)) continue
                    val id = c.getLong(iId)
                    val size = c.getLong(iSize)
                    val taken = c.getLong(iTaken).takeIf { it > 0L } ?: (c.getLong(iMod) * 1000L)
                    val dur = c.getLong(iDur)
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    out += UnifiedLocalItem(
                        id = id,
                        uri = uri,
                        name = name,
                        bucket = bucket,
                        brand = UniversalSdPolicy.inferBrand(name, "$bucket ${rel.orEmpty()}"),
                        sizeBytes = size,
                        dateTakenMs = taken,
                        isVideo = true,
                        isRaw = false,
                        durationMs = dur,
                    )
                    added++
                }
            }
        }
    }
}
