package io.github.bakaakari.lumixlink.service

import android.content.Context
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
    private var job: Job? = null

    val isActive: Boolean get() = job?.isActive == true

    enum class Part { ORIGINAL, RAW }

    data class Task(val itemId: String, val url: String, val name: String)

    fun syncPersisted(ids: Set<String>) {
        _downloadedIds.value = ids
    }

    fun tasksFor(item: MediaItem, parts: Set<Part>): List<Task> = buildList {
        if (Part.ORIGINAL in parts) item.originalUrl?.let { add(Task(item.id, it, nameFor(item, it))) }
        if (Part.RAW in parts) item.rawUrl?.let { add(Task(item.id, it, nameFor(item, it))) }
    }

    private fun nameFor(item: MediaItem, url: String): String {
        val ext = url.substringAfterLast('.', "JPG").substringBefore('?').uppercase().take(4)
        return item.title.substringBeforeLast('.') + "." + ext
    }

    fun enqueue(items: List<MediaItem>, parts: Set<Part> = setOf(Part.ORIGINAL, Part.RAW)): Boolean {
        val session = LumixHub.session.value ?: return false
        if (job?.isActive == true) return false
        val tasks = items.flatMap { tasksFor(it, parts) }
        if (tasks.isEmpty()) return false
        cancelled = false
        val title = ctx.getString(R.string.lumix_transfer_downloading)
        TransferForegroundService.startOrUpdate(
            ctx, title, "0/${tasks.size}", 0, 100, indeterminate = true, force = true,
        )
        job = LumixHub.scope.launch {
            var done = 0
            var failed = 0
            try {
                session.ensureMode("play")
                val dir = File(ctx.cacheDir, "downloads").apply { mkdirs() }
                tasks.forEachIndexed { i, t ->
                    if (cancelled) return@forEachIndexed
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
                        val tmp = File(dir, t.name)
                        session.downloader.download(t.url, tmp, { cancelled }) { p ->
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
                        if (ExifGeoBackfill.backfillFile(tmp, LumixHub.gpsTrack)) {
                            log("EXIF GPS backfilled: ${t.name}")
                        }
                        MediaPublisher.publish(ctx, tmp, t.name)
                        tmp.delete()
                        LumixHub.prefs.markDownloaded(t.itemId)
                        _downloadedIds.value = LumixHub.prefs.downloadedIds
                        done++
                        log("Saved DCIM/${MediaPublisher.ALBUM}/${t.name}")
                    } catch (e: Exception) {
                        if (!cancelled) {
                            failed++
                            log("Download ${t.name} failed: ${e.message}")
                        }
                    }
                }
            } finally {
                TransferForegroundService.finish(ctx)
                _state.value = DownloadState(false, tasks.size, tasks.size, null, 1f, 0.0, done, failed, System.currentTimeMillis())
            }
        }
        return true
    }

    fun cancel() {
        cancelled = true
    }
}
