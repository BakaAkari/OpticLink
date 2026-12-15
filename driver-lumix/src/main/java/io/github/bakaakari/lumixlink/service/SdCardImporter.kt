package io.github.bakaakari.lumixlink.service

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.Prefs
import io.github.bakaakari.lumixlink.R
import java.io.File

/**
 * USB-C card reader incremental importer: walks a SAF tree and copies JPG / RW2 / MP4
 * into `DCIM/LumixLink` under [TransferForegroundService], with automatic EXIF GPS backfill.
 */
class SdCardImporter(context: Context, private val prefs: Prefs, private val log: (String) -> Unit) {
    private val ctx = context.applicationContext
    @Volatile private var cancelled = false

    data class Entry(val uri: Uri, val name: String, val size: Long, val modified: Long)

    private val exts = setOf("jpg", "jpeg", "rw2", "mp4", "mov")

    fun cancel() {
        cancelled = true
    }

    fun scan(tree: Uri): List<Entry> {
        val out = ArrayList<Entry>()
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        walk(tree, rootId, out, 0)
        return out.sortedBy { it.modified }
    }

    private fun walk(tree: Uri, docId: String, out: MutableList<Entry>, depth: Int) {
        if (depth > 6 || cancelled) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        ctx.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext() && !cancelled) {
                val id = c.getString(0)
                val name = c.getString(1) ?: continue
                val mime = c.getString(2)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walk(tree, id, out, depth + 1)
                } else if (name.substringAfterLast('.', "").lowercase() in exts) {
                    out += Entry(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, c.getLong(3), c.getLong(4))
                }
            }
        }
    }

    /** Returns (imported, skipped). Already-imported files (name + size) are skipped. */
    fun import(entries: List<Entry>, onProgress: (Int, Int, String) -> Unit): Pair<Int, Int> {
        cancelled = false
        val seen = prefs.importedKeys.toMutableSet()
        var imported = 0
        var skipped = 0
        val title = ctx.getString(R.string.lumix_transfer_importing)
        val hasTrack = LumixHub.gpsTrack.hasPoints()
        val tmpDir = File(ctx.cacheDir, "sd_import").apply { mkdirs() }
        LumixHub.registerActiveImporter(this)
        TransferForegroundService.startOrUpdate(
            ctx, title, "0/${entries.size}", 0, entries.size.coerceAtLeast(1), indeterminate = false, force = true,
        )
        try {
            entries.forEachIndexed { i, e ->
                if (cancelled) return@forEachIndexed
                onProgress(i + 1, entries.size, e.name)
                TransferForegroundService.startOrUpdate(
                    ctx,
                    title,
                    "${i + 1}/${entries.size} · ${e.name}",
                    i + 1,
                    entries.size.coerceAtLeast(1),
                )
                val key = "${e.name}:${e.size}"
                if (key in seen) {
                    skipped++
                    return@forEachIndexed
                }
                try {
                    if (hasTrack && ExifGeoBackfill.isJpegName(e.name)) {
                        val tmp = File(tmpDir, e.name)
                        ctx.contentResolver.openInputStream(e.uri)?.use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
                        }
                        if (tmp.exists()) {
                            ExifGeoBackfill.backfillFile(tmp, LumixHub.gpsTrack)
                            MediaPublisher.publish(ctx, tmp, e.name)
                            tmp.delete()
                        }
                    } else {
                        ctx.contentResolver.openInputStream(e.uri)?.use {
                            MediaPublisher.publish(ctx, it, e.name, e.modified)
                        }
                    }
                    seen += key
                    imported++
                } catch (ex: Exception) {
                    log("Import ${e.name} failed: ${ex.message}")
                }
            }
        } finally {
            LumixHub.unregisterActiveImporter(this)
            TransferForegroundService.finish(ctx)
            prefs.importedKeys = seen
        }
        log("Card import: $imported new, $skipped already imported")
        return imported to skipped
    }
}
