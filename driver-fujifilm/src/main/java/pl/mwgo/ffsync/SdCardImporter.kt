package pl.mwgo.ffsync

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * High-speed USB-C SD card reader incremental importer for Fujifilm GFX / X media
 * (102MP RAF, JPEG, HIF, MOV, MP4).
 *
 * Uses Android SAF (`DocumentsContract`) for zero-overhead recursive DCIM scanning,
 * incrementally skips already imported or MediaStore-existing `(name, size)` files,
 * streams with a 256 KB buffer into MediaStore (`Pictures/<camera>` with `Download/<camera>`
 * fallback for RAF), indexes film simulations, auto-geotags JPEGs missing GPS from
 * [LocationTrack], and reports live progress/cancel through [CameraTransferService].
 */
object SdCardImporter {

    sealed class State {
        data object Idle : State()
        data object Scanning : State()
        data class Importing(
            val index: Int,
            val total: Int,
            val filename: String,
            val bytesDone: Long,
            val totalBytes: Long,
            val bytesPerSecond: Double,
        ) : State()
    }

    data class Result(
        val imported: Int,
        val skipped: Int,
        val geotagged: Int,
        val failed: Int,
        val cancelled: Boolean,
    )

    private const val BUFFER_SIZE = 256 * 1024
    private const val PROGRESS_INTERVAL_MS = 250L
    private const val RECORD_FILE = "sd-imported.json"
    private const val MAX_STORED_KEYS = 20_000

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "sd-card-importer") }
    private val cancelled = AtomicBoolean(false)

    @Volatile
    var state: State = State.Idle
        private set

    @Volatile
    var progress: TransferProgress? = null
        private set

    val isRunning: Boolean
        get() = state !is State.Idle

    /** Called on the main thread when import state starts, advances per file, or ends. */
    var onChange: (() -> Unit)? = null

    /** Called on the main thread during streaming byte progress. */
    var onProgress: (() -> Unit)? = null

    fun cancel() {
        if (isRunning && cancelled.compareAndSet(false, true)) {
            Diagnostics.note("SD card import cancellation requested")
        }
    }

    /** Produces a [TransferNotificationModel.Snapshot] when SD card import is running. */
    fun transferSnapshot(): TransferNotificationModel.Snapshot? = when (val s = state) {
        State.Idle -> null
        State.Scanning -> TransferNotificationModel.Snapshot(
            mode = TransferNotificationModel.Mode.PREPARING_IMPORT,
            percent = null,
            canStop = true,
        )
        is State.Importing -> {
            val p = progress
            val percent = p?.let(CameraTransfer::overallPercent)
                ?: ((s.index * 100) / s.total.coerceAtLeast(1)).coerceIn(0, 100)
            val detail = p?.let {
                val stats = CameraTransfer.describeWithEta(it)
                if (it.filename.isNotEmpty()) "${it.filename} · $stats" else stats
            } ?: s.filename
            TransferNotificationModel.Snapshot(
                mode = TransferNotificationModel.Mode.BULK_IMPORT,
                percent = percent,
                currentIndex = s.index,
                totalCount = s.total,
                filename = s.filename,
                detail = detail,
                canStop = true,
            )
        }
    }

    /**
     * Starts an incremental import from the SAF tree [treeUri] selected via `OpenDocumentTree`.
     * Runs on a dedicated background worker and delivers [onDone] on the main thread.
     */
    fun importTree(
        context: Context,
        treeUri: Uri,
        onDone: (Result) -> Unit = {},
    ): Boolean {
        if (isRunning) return false
        val app = context.applicationContext
        cancelled.set(false)
        state = State.Scanning
        progress = null
        CameraTransferService.sync(app, fromProgress = false)
        notifyChange()

        worker.execute {
            val result = runImport(app, treeUri)
            main.post {
                state = State.Idle
                progress = null
                CameraTransferService.sync(app, fromProgress = false)
                if (result.imported > 0) {
                    CameraTransferService.notifyCompleted(app, result.imported, result.cancelled)
                }
                notifyChange()
                onDone(result)
            }
        }
        return true
    }

    private fun runImport(app: Context, treeUri: Uri): Result {
        val startedMs = SystemClock.elapsedRealtime()
        val importedStore = loadImportedKeys(app).toMutableSet()
        val existingMedia = CameraPhotos.existingMediaSignatures(app)
        val scanned = scanTree(app, treeUri)
        if (cancelled.get()) {
            return Result(imported = 0, skipped = 0, geotagged = 0, failed = 0, cancelled = true)
        }

        val plan = SdImportPolicy.planImport(scanned, importedStore, existingMedia)
        Diagnostics.note(
            "SD scan complete: ${scanned.size} media files found, ${plan.toImport.size} new " +
                "(${CameraTransfer.formatBytes(plan.totalBytes)}), ${plan.skippedCount} skipped",
        )
        if (plan.toImport.isEmpty()) {
            return Result(imported = 0, skipped = plan.skippedCount, geotagged = 0, failed = 0, cancelled = false)
        }

        val track = LocationTrack.all(app)
        val cameraAddress = Prefs(app).cameraAddress
        val buffer = ByteArray(BUFFER_SIZE)
        var importedCount = 0
        var geotaggedCount = 0
        var failedCount = 0
        var batchBytesDone = 0L
        var lastNotifyMs = 0L
        val transferStartMs = SystemClock.elapsedRealtime()

        for ((index, candidate) in plan.toImport.withIndex()) {
            if (cancelled.get()) break
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, candidate.id)
            var fileBytesDone = 0L
            var targetUri: Uri? = null

            try {
                val takenMs = candidate.lastModifiedMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                val dstUri = CameraPhotos.insertExternal(app, candidate.filename, takenMs)
                targetUri = dstUri

                val input = app.contentResolver.openInputStream(docUri)
                    ?: throw IllegalStateException("Cannot open ${candidate.filename}")
                val output = app.contentResolver.openOutputStream(dstUri, "w")
                    ?: throw IllegalStateException("Cannot write ${candidate.filename}")

                input.use { src ->
                    output.use { dst ->
                        while (true) {
                            if (cancelled.get()) throw InterruptedException("cancelled")
                            val n = src.read(buffer)
                            if (n <= 0) break
                            dst.write(buffer, 0, n)
                            fileBytesDone += n
                            batchBytesDone += n

                            val now = SystemClock.elapsedRealtime()
                            if (now - lastNotifyMs >= PROGRESS_INTERVAL_MS || fileBytesDone >= candidate.size) {
                                lastNotifyMs = now
                                val elapsedSec = ((now - transferStartMs).coerceAtLeast(1L)) / 1000.0
                                val speed = batchBytesDone / elapsedSec
                                val tp = TransferProgress(
                                    key = candidate.id,
                                    filename = candidate.filename,
                                    bytesDone = fileBytesDone,
                                    totalBytes = candidate.size,
                                    bytesPerSecond = speed,
                                    fileIndex = index,
                                    fileCount = plan.toImport.size,
                                )
                                progress = tp
                                state = State.Importing(
                                    index = index,
                                    total = plan.toImport.size,
                                    filename = candidate.filename,
                                    bytesDone = fileBytesDone,
                                    totalBytes = candidate.size,
                                    bytesPerSecond = speed,
                                )
                                CameraTransferService.sync(app, fromProgress = true)
                                notifyProgress()
                            }
                        }
                    }
                }

                // Read actual EXIF capture timestamp for JPEGs if available, index film simulation, and backfill GPS.
                var finalTakenMs = takenMs
                if (SdImportPolicy.isJpeg(candidate.filename)) {
                    runCatching {
                        app.contentResolver.openInputStream(dstUri)?.use { exifStream ->
                            PhotoPlace.captureTime(ExifInterface(exifStream))?.let { finalTakenMs = it }
                        }
                    }
                }

                val photoKey = SdImportPolicy.photoKey(cameraAddress, candidate.filename, finalTakenMs)
                if (SdImportPolicy.isJpeg(candidate.filename)) {
                    runCatching { FilmSimulationIndex.recordFromUri(app, photoKey, dstUri) }
                    if (track.isNotEmpty()) {
                        val geoRes = PhotoPlace.correct(app, dstUri, candidate.filename, preloadedTrack = track)
                        if (geoRes == PhotoPlace.Result.TAGGED) geotaggedCount++
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    app.contentResolver.update(
                        dstUri,
                        ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                        null,
                        null,
                    )
                }

                CameraPhotos.registerExternalImport(app, photoKey, dstUri, candidate.filename, finalTakenMs)
                importedStore.add(SdImportPolicy.dedupKey(candidate.filename, candidate.size))
                importedCount++
                notifyChange()
            } catch (e: InterruptedException) {
                targetUri?.let { runCatching { app.contentResolver.delete(it, null, null) } }
                break
            } catch (e: Exception) {
                Log.w(Prefs.TAG, "SD import failed for ${candidate.filename}", e)
                targetUri?.let { runCatching { app.contentResolver.delete(it, null, null) } }
                failedCount++
            }
        }

        if (importedCount > 0) {
            saveImportedKeys(app, importedStore)
        }
        val elapsedSec = ((SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)) / 1000.0
        Diagnostics.note(
            "SD import finished in %.1fs: imported=%d, skipped=%d, geotagged=%d, failed=%d, cancelled=%b".format(
                elapsedSec, importedCount, plan.skippedCount, geotaggedCount, failedCount, cancelled.get(),
            ),
        )
        return Result(
            imported = importedCount,
            skipped = plan.skippedCount,
            geotagged = geotaggedCount,
            failed = failedCount,
            cancelled = cancelled.get(),
        )
    }

    private fun scanTree(app: Context, treeUri: Uri): List<SdImportPolicy.Candidate> {
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return emptyList()
        val queue = ArrayDeque<String>()
        queue.add(rootId)
        val found = mutableListOf<SdImportPolicy.Candidate>()
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        while (queue.isNotEmpty() && !cancelled.get()) {
            val dirId = queue.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            runCatching {
                app.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                    while (cursor.moveToNext() && !cancelled.get()) {
                        val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else continue
                        if (name.isEmpty() || name.startsWith(".")) continue
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!name.equals("Android", ignoreCase = true) && !name.equals("System Volume Information", ignoreCase = true)) {
                                queue.addLast(docId)
                            }
                        } else if (SdImportPolicy.isSupportedFile(name)) {
                            val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                            val mod = if (modIdx >= 0) cursor.getLong(modIdx) else 0L
                            if (size > 0L) {
                                found += SdImportPolicy.Candidate(docId, name, size, mod)
                            }
                        }
                    }
                }
            }.onFailure { Log.w(Prefs.TAG, "Could not scan SD folder $dirId", it) }
        }
        return found
    }

    private fun loadImportedKeys(app: Context): Set<String> = synchronized(this) {
        runCatching {
            val file = File(app.filesDir, RECORD_FILE)
            if (!file.exists()) return@runCatching emptySet()
            val arr = JSONArray(file.readText())
            val set = LinkedHashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optString(i)
                if (item.isNotEmpty()) set += item
            }
            set
        }.getOrDefault(emptySet())
    }

    private fun saveImportedKeys(app: Context, keys: Set<String>) = synchronized(this) {
        runCatching {
            val trimmed = if (keys.size > MAX_STORED_KEYS) {
                keys.toList().takeLast(MAX_STORED_KEYS)
            } else {
                keys.toList()
            }
            val arr = JSONArray()
            trimmed.forEach { arr.put(it) }
            File(app.filesDir, RECORD_FILE).writeText(arr.toString())
        }
    }

    private fun notifyChange() {
        main.post { onChange?.invoke() }
    }

    private fun notifyProgress() {
        main.post { onProgress?.invoke() }
    }
}
