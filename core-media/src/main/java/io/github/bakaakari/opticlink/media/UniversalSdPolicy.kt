package io.github.bakaakari.opticlink.media

import io.github.bakaakari.opticlink.api.CameraBrand
import java.util.Locale

/**
 * Pure-Kotlin universal camera media classification and incremental deduplication policy.
 * Supports Fujifilm, Panasonic Lumix, Sony, Ricoh, Nikon, Canon, and Leica DCIM formats.
 */
object UniversalSdPolicy {
    val PHOTO_EXTENSIONS = setOf("jpg", "jpeg", "hif", "heif", "heic")
    val RAW_EXTENSIONS = setOf("raf", "rw2", "dng", "arw", "cr2", "cr3", "nef", "orf", "pef")
    val VIDEO_EXTENSIONS = setOf("mov", "mp4")
    val ALL_EXTENSIONS = PHOTO_EXTENSIONS + RAW_EXTENSIONS + VIDEO_EXTENSIONS

    data class MediaSignature(val name: String, val sizeBytes: Long)

    fun extensionOf(filename: String): String =
        filename.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun isSupportedCameraFile(filename: String): Boolean {
        if (filename.startsWith(".") || filename.startsWith("._")) return false
        return extensionOf(filename) in ALL_EXTENSIONS
    }

    fun isRaw(filename: String): Boolean = extensionOf(filename) in RAW_EXTENSIONS
    fun isVideo(filename: String): Boolean = extensionOf(filename) in VIDEO_EXTENSIONS

    /** Infers likely camera ecosystem from RAW extension, DCIM prefix, or album folder name. */
    fun inferBrand(filename: String, albumOrFolder: String? = null): CameraBrand {
        val ext = extensionOf(filename)
        val upper = filename.uppercase(Locale.ROOT)
        val folder = albumOrFolder?.uppercase(Locale.ROOT).orEmpty()
        return when {
            ext == "raf" || upper.startsWith("DSCF") || upper.startsWith("_DSF") -> CameraBrand.FUJIFILM
            ext == "rw2" || upper.startsWith("P1") || upper.startsWith("P2") || upper.startsWith("L10") -> CameraBrand.LUMIX
            folder.contains("GFX") || folder.contains("FUJI") || folder.contains("X100") || folder.contains("X-T") || folder.contains("X-H") -> CameraBrand.FUJIFILM
            folder.contains("LUMIX") || folder.contains("PANASONIC") || folder.contains("TX3") || folder.contains("ZS99") || folder.contains("S5") -> CameraBrand.LUMIX
            else -> CameraBrand.USB_CARD
        }
    }

    /** Stable cross-device dedup key combining normalized lowercase filename and exact byte size. */
    fun dedupKey(filename: String, sizeBytes: Long): String =
        "${filename.lowercase(Locale.ROOT)}:$sizeBytes"

    /** Filters candidate DCIM entries down to only unseen files not yet present locally. */
    fun filterNew(
        candidates: List<MediaSignature>,
        existingKeys: Set<String>,
    ): List<MediaSignature> {
        val seen = HashSet(existingKeys)
        val out = ArrayList<MediaSignature>()
        for (c in candidates) {
            if (!isSupportedCameraFile(c.name)) continue
            val key = dedupKey(c.name, c.sizeBytes)
            if (seen.add(key)) out += c
        }
        return out
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }
}
