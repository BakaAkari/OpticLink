package io.github.bakaakari.lumixlink.service

import android.content.Context
import android.net.Uri
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.R
import io.github.bakaakari.lumixlink.protocol.MediaItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

data class DownloadState(
    val active: Boolean = false,
    val index: Int = 0,
    val count: Int = 0,
    val name: String? = null,
    val fraction: Float = 0f,
    val mbPerSec: Double = 0.0,
    val done: Int = 0,
    val failed: Int = 0,
    val finishedAt: Long? = null,
)

/** Sequential queue of camera files → cache `.part` (resumable) → EXIF GPS backfill → MediaStore. */
class BatchDownloader(context: Context, private val log: (String) -> Unit) {
    private val ctx = context.applicationContext
    private val _state = MutableStateFlow(DownloadState())
    val state: StateFlow<DownloadState> = _state
    private val _downloadedIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadedIds: StateFlow<Set<String>> = _downloadedIds
    @Volatile private var cancelled = false
    @Volatile private var job: Job? = null

    val isActive: Boolean get() = job?.isActive == true

    enum class Part { ORIGINAL, RAW }

    data class Task(val itemId: String, val url: String, val name: String, val bytes: Long = -1, val date: String? = null)

    /**
     * Where a batch lands when it belongs to one identified camera body: its own `.part` staging
     * folder (so a resume never mixes two bodies' same-named files) and its own MediaStore album.
     * The batch stops at the next file once [isInterrupted] is true or the session it started on is gone.
     */
    class Destination(
        val stagingKey: String,
        val relativeDir: String,
        val isInterrupted: () -> Boolean = { false },
        val onSaved: (Task, Uri?) -> Unit = { _, _ -> },
        val onFailed: (Task, sessionLost: Boolean) -> Unit = { _, _ -> },
        val onFinished: (done: Int, failed: Int, stopped: Boolean) -> Unit = { _, _, _ -> },
    )

    fun syncPersisted(ids: Set<String>) {
        _downloadedIds.value = ids
    }

    fun tasksFor(item: MediaItem, parts: Set<Part>): List<Task> = buildList {
        if (Part.ORIGINAL in parts) item.originalUrl?.let { add(Task(item.id, it, nameFor(item, it), item.originalSize, item.date)) }
        if (Part.RAW in parts) item.rawUrl?.let { add(Task(item.id, it, nameFor(item, it), item.rawSize, item.date)) }
    }

    private fun nameFor(item: MediaItem, url: String): String {
        val ext = url.substringAfterLast('.', "JPG").substringBefore('?').uppercase().take(4)
        val base = item.title.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
        return base + "." + ext.filter { it.isLetterOrDigit() }
    }

    fun enqueue(items: List<MediaItem>, parts: Set<Part> = setOf(Part.ORIGINAL, Part.RAW)): Boolean =
        enqueueTasks(items.flatMap { tasksFor(it, parts) }, destination = null)

    @Synchronized
    fun enqueueTasks(tasks: List<Task>, destination: Destination?): Boolean {
        val session = LumixHub.session.value ?: return false
        if (job?.isActive == true) return false
        if (tasks.isEmpty()) return false
        cancelled = false
        val title = ctx.getString(R.string.lumix_transfer_downloading)
        TransferForegroundService.startOrUpdate(
            ctx, title, "0/${tasks.size}", 0, 100, indeterminate = true, force = true,
        )
        job = LumixHub.scope.launch {
            var done = 0
            var failed = 0
            var stopped = false
            try {
                if (LumixHub.session.value !== session || destination?.isInterrupted?.invoke() == true) {
                    stopped = true
                    return@launch
                }
                session.ensureMode("play")
                val dir = (destination?.let { File(File(ctx.cacheDir, "downloads"), stagingFolder(it.stagingKey)) }
                    ?: File(ctx.cacheDir, "downloads")).apply { mkdirs() }
                for ((i, t) in tasks.withIndex()) {
                    if (cancelled || LumixHub.session.value !== session || destination?.isInterrupted?.invoke() == true) {
                        stopped = true
                        break
                    }
                    _state.value = DownloadState(true, i + 1, tasks.size, t.name, 0f, 0.0, done, failed)
                    TransferForegroundService.startOrUpdate(
                        ctx,
                        title,
                        "${i + 1}/${tasks.size} · ${t.name}",
                        ((i.toFloat() / tasks.size) * 100).toInt(),
                        100,
                        indeterminate = false,
                        force = true,
                    )
                    try {
                        val identity = listOf(destination?.stagingKey ?: LumixHub.activeCameraId.value,
                            t.itemId, t.date, t.url, t.bytes, t.name).joinToString("|")
                        val tmp = File(dir, java.util.UUID.nameUUIDFromBytes(identity.toByteArray()).toString() +
                            "." + t.name.substringAfterLast('.'))
                        session.downloader.download(t.url, tmp, { cancelled || LumixHub.session.value !== session || destination?.isInterrupted?.invoke() == true }) { p ->
                            _state.value = _state.value.copy(fraction = p.fraction, mbPerSec = p.mbPerSec)
                            val overall = (((i + p.fraction) / tasks.size) * 100).toInt().coerceIn(0, 100)
                            val detail = String.format(
                                Locale.US,
                                "%d/%d · %s · %.1f MB/s",
                                i + 1,
                                tasks.size,
                                t.name,
                                p.mbPerSec,
                            )
                            TransferForegroundService.startOrUpdate(ctx, title, detail, overall, 100)
                        }
                        if (cancelled || LumixHub.session.value !== session || destination?.isInterrupted?.invoke() == true) {
                            stopped = true
                            break
                        }
                        if (tmp.length() <= 0 || (t.bytes > 0 && tmp.length() != t.bytes)) {
                            tmp.delete()
                            throw java.io.IOException("Unexpected media length")
                        }
                        if (ExifGeoBackfill.backfillFile(tmp, LumixHub.gpsTrack)) {
                            log("EXIF GPS backfilled: ${t.name}")
                        }
                        val relativeDir = destination?.relativeDir ?: MediaPublisher.DEFAULT_DIR
                        val uri = MediaPublisher.publish(ctx, tmp, t.name, relativeDir)
                            ?: throw java.io.IOException("No media URI")
                        tmp.delete()
                        if (destination == null) {
                            LumixHub.prefs.markDownloaded(t.itemId)
                            _downloadedIds.value = LumixHub.prefs.downloadedIds
                        }
                        done++
                        log("Saved $relativeDir/${t.name}")
                        destination?.onSaved?.invoke(t, uri)
                    } catch (e: Exception) {
                        val interrupted = cancelled || e is java.util.concurrent.CancellationException ||
                            LumixHub.session.value !== session || destination?.isInterrupted?.invoke() == true ||
                            (e is java.io.IOException && runCatching { session.client.keepAlive() }.getOrNull() == null)
                        if (interrupted) {
                            stopped = true
                            destination?.onFailed?.invoke(t, true)
                            break
                        }
                        failed++
                        log("Download ${t.name} failed: ${e.message}")
                        destination?.onFailed?.invoke(t, false)
                    }
                }
            } catch (e: Exception) {
                stopped = true
                log("Transfer interrupted: ${e.javaClass.simpleName}")
            } finally {
                destination?.onFinished?.invoke(done, failed, stopped || cancelled)
                TransferForegroundService.finish(ctx)
                _state.value = DownloadState(false, tasks.size, tasks.size, null, 1f, 0.0, done, failed, System.currentTimeMillis())
            }
        }
        return true
    }

    fun cancel() {
        cancelled = true
    }

    private fun stagingFolder(key: String): String =
        "body-" + key.lowercase(Locale.ROOT).map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("").take(64)
}
