package pl.mwgo.ffsync

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure-Kotlin filtering, deduplication, and stable key generation policy for
 * high-speed USB-C SD card reader incremental imports (JPG / RAF / MOV / MP4 / HIF).
 */
object SdImportPolicy {

    val SUPPORTED_EXTENSIONS: Set<String> = setOf("jpg", "jpeg", "raf", "mov", "mp4", "hif")
    val JPEG_EXTENSIONS: Set<String> = setOf("jpg", "jpeg")
    val RAW_EXTENSIONS: Set<String> = setOf("raf")
    val VIDEO_EXTENSIONS: Set<String> = setOf("mov", "mp4")

    data class Candidate(
        val id: String,
        val filename: String,
        val size: Long,
        val lastModifiedMs: Long,
    )

    data class Plan(
        val toImport: List<Candidate>,
        val skippedCount: Int,
        val totalBytes: Long,
    )

    fun extensionOf(filename: String): String =
        filename.substringAfterLast('.', "").lowercase(Locale.US)

    /** True for supported camera media files, excluding macOS/Android hidden dotfiles (`._*`, `.DS_Store`). */
    fun isSupportedFile(filename: String): Boolean {
        val trimmed = filename.trim()
        if (trimmed.isEmpty() || trimmed.startsWith(".")) return false
        return extensionOf(trimmed) in SUPPORTED_EXTENSIONS
    }

    fun isJpeg(filename: String): Boolean = extensionOf(filename) in JPEG_EXTENSIONS
    fun isRaw(filename: String): Boolean = extensionOf(filename) in RAW_EXTENSIONS
    fun isVideo(filename: String): Boolean = extensionOf(filename) in VIDEO_EXTENSIONS

    fun mimeType(filename: String): String = when (extensionOf(filename)) {
        "jpg", "jpeg" -> "image/jpeg"
        "raf" -> "image/x-fuji-raf"
        "hif" -> "image/heif"
        "mov" -> "video/quicktime"
        "mp4" -> "video/mp4"
        else -> "application/octet-stream"
    }

    /** Stable incremental deduplication key combining normalized filename and exact byte size. */
    fun dedupKey(filename: String, size: Long): String =
        "${filename.trim().lowercase(Locale.US)}:$size"

    /**
     * Returns true when a scanned SD card file should be skipped:
     * invalid/empty size, unsupported extension, already imported via SD reader,
     * or already present in MediaStore with the same filename and size.
     */
    fun shouldSkip(
        filename: String,
        size: Long,
        importedKeys: Set<String>,
        existingMediaKeys: Set<String>,
    ): Boolean {
        if (size <= 0L || !isSupportedFile(filename)) return true
        val key = dedupKey(filename, size)
        return key in importedKeys || key in existingMediaKeys
    }

    /**
     * Plans an incremental import batch from scanned SD card [candidates]:
     * skips previously imported files, MediaStore duplicates, and intra-batch duplicates
     * (e.g., identical backup files across folders), ordering newest-first.
     */
    fun planImport(
        candidates: List<Candidate>,
        importedKeys: Set<String>,
        existingMediaKeys: Set<String>,
    ): Plan {
        val seen = HashSet<String>(candidates.size)
        val toImport = mutableListOf<Candidate>()
        var skipped = 0
        var totalBytes = 0L

        val sorted = candidates.sortedWith(
            compareByDescending<Candidate> { it.lastModifiedMs }.thenByDescending { it.filename },
        )
        for (item in sorted) {
            if (!isSupportedFile(item.filename) || item.size <= 0L) continue
            val key = dedupKey(item.filename, item.size)
            if (key in importedKeys || key in existingMediaKeys || !seen.add(key)) {
                skipped++
                continue
            }
            toImport += item
            totalBytes += item.size
        }
        return Plan(
            toImport = toImport,
            skippedCount = skipped,
            totalBytes = totalBytes,
        )
    }

    /**
     * Produces a [CameraPhotos]-compatible key scoped to [cameraAddress] so SD-imported
     * files appear inside the active camera's gallery offline and online.
     */
    fun photoKey(cameraAddress: String, filename: String, takenMs: Long): String {
        val scope = cameraAddress.ifBlank { "sd" }
        val stamp = if (takenMs > 0L) {
            SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date(takenMs))
        } else {
            "00000000T000000"
        }
        return "$scope|$stamp|$filename"
    }
}
