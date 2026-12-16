package io.github.bakaakari.opticlink.media

import io.github.bakaakari.opticlink.api.CameraBrand
import java.util.Locale

/**
 * Pure-Kotlin universal camera media classification.
 * Supports Fujifilm, Panasonic Lumix, Sony, Ricoh, Nikon, Canon, and Leica DCIM formats.
 */
object LocalMediaClassifier {
    val PHOTO_EXTENSIONS = setOf("jpg", "jpeg", "hif", "heif", "heic")
    val RAW_EXTENSIONS = setOf("raf", "rw2", "dng", "arw", "cr2", "cr3", "nef", "orf", "pef")
    val VIDEO_EXTENSIONS = setOf("mov", "mp4")
    val ALL_EXTENSIONS = PHOTO_EXTENSIONS + RAW_EXTENSIONS + VIDEO_EXTENSIONS

    fun extensionOf(filename: String): String =
        filename.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun isSupportedCameraFile(filename: String): Boolean {
        if (filename.startsWith(".") || filename.startsWith("._")) return false
        return extensionOf(filename) in ALL_EXTENSIONS
    }

    fun isRaw(filename: String): Boolean = extensionOf(filename) in RAW_EXTENSIONS
    fun isVideo(filename: String): Boolean = extensionOf(filename) in VIDEO_EXTENSIONS

    /** Infers likely camera ecosystem from RAW extension, DCIM prefix, or album folder name. */
    fun inferBrand(filename: String, albumOrFolder: String? = null): CameraBrand? {
        val ext = extensionOf(filename)
        val upper = filename.uppercase(Locale.ROOT)
        val folder = albumOrFolder?.uppercase(Locale.ROOT).orEmpty()
        return when {
            ext == "raf" || upper.startsWith("DSCF") || upper.startsWith("_DSF") -> CameraBrand.FUJIFILM
            ext == "rw2" || upper.startsWith("P1") || upper.startsWith("P2") || upper.startsWith("L10") -> CameraBrand.LUMIX
            folder.contains("GFX") || folder.contains("FUJI") || folder.contains("X100") || folder.contains("X-T") || folder.contains("X-H") -> CameraBrand.FUJIFILM
            folder.contains("LUMIX") || folder.contains("PANASONIC") || folder.contains("TX3") || folder.contains("ZS99") || folder.contains("S5") -> CameraBrand.LUMIX
            else -> null
        }
    }
}
