package io.github.bakaakari.opticlink.offline

import android.content.Context
import android.content.SharedPreferences
import io.github.bakaakari.lumixlink.CameraSession
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.protocol.MediaItem
import io.github.bakaakari.lumixlink.protocol.UrlOpener
import io.github.bakaakari.lumixlink.service.BatchDownloader
import io.github.bakaakari.lumixlink.service.MediaPublisher
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.media.offline.BodyAlbum
import io.github.bakaakari.opticlink.media.offline.BodyIdentity
import io.github.bakaakari.opticlink.media.offline.BodyImportState
import io.github.bakaakari.opticlink.media.offline.BodyResolution
import io.github.bakaakari.opticlink.media.offline.BodySnapshot
import io.github.bakaakari.opticlink.media.offline.ImportPlanner
import io.github.bakaakari.opticlink.media.offline.ListingEnd
import io.github.bakaakari.opticlink.media.offline.OfflineStore
import io.github.bakaakari.opticlink.media.offline.RemoteEntry
import io.github.bakaakari.opticlink.media.offline.UnsafeReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import io.github.bakaakari.lumixlink.ui.ThumbLoader
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pl.mwgo.ffsync.CameraPhotos
import pl.mwgo.ffsync.FujifilmCamera
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import pl.mwgo.ffsync.Prefs as FujiPrefs

enum class OfflinePhase { OFFLINE, LISTING, IMPORTING, CONNECTED_IDLE }

/** Everything the gallery needs about one body, online or not. */
data class OfflineBodyUi(
    val bodyKey: String,
    val brand: CameraBrand,
    val label: String,
    /** Last listed card directory, newest first; empty until the first sync. */
    val entries: List<RemoteEntry>,
    val queued: List<String>,
    val autoQueued: Set<String>,
    val imported: Set<String>,
    val parked: Set<String>,
    val waiting: Set<String>,
    val saveFailed: Boolean,
    val restored: Boolean,
    val phase: OfflinePhase,
    /** Files saved / attempted in the running engine batch (0/0 when none). */
    val done: Int,
    val total: Int,
    val baselineReady: Boolean,
    val listedAtMs: Long,
    val complete: Boolean,
    /** The user stopped this session's import; nothing restarts until [OfflineImportEngine.importNow] or a new link. */
    val paused: Boolean,
)

/**
 * Process-wide offline culling + incremental import for both brands.
 *
 * Per identified body it keeps the last card directory and a persistent queue ([OfflineStore]).
 * When that same body's album link comes up it relists, queues shots newer than the baseline
 * (if auto import is on), compares with the body's own MediaStore folder and pulls the rest down
 * through the existing brand transfer paths. A link that cannot be pinned to one body never
 * downloads on its own.
 */
object OfflineImportEngine {
    private const val PREFS = "optic_offline_import"
    private const val KEY_AUTO = "auto_import"
    private const val LUMIX_PAGE = 50

    private lateinit var app: Context
    private lateinit var store: OfflineStore
    private lateinit var prefs: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    private val failedWrites = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val restoredBodies = mutableSetOf<String>()
    private val waiting = mutableMapOf<String, Set<String>>()
    private val records = java.util.concurrent.ConcurrentHashMap<String, OfflineStore.Record>()
    private data class Runtime(
        val phase: OfflinePhase = OfflinePhase.OFFLINE,
        val done: Int = 0,
        val total: Int = 0,
        val paused: Boolean = false,
    )
    private val runtime = java.util.concurrent.ConcurrentHashMap<String, Runtime>()

    private val _bodies = MutableStateFlow<Map<String, OfflineBodyUi>>(emptyMap())
    val bodies: StateFlow<Map<String, OfflineBodyUi>> = _bodies

    private val _autoImport = MutableStateFlow(false)
    val autoImport: StateFlow<Boolean> = _autoImport

    /** Body pinned by the live Lumix session, null while offline or unidentified. */
    private val _lumixLiveBody = MutableStateFlow<String?>(null)
    val lumixLiveBody: StateFlow<String?> = _lumixLiveBody

    /** Why the live link of a brand is not pinned to a body, null when it is (or when offline). */
    private val _liveUnsafe = MutableStateFlow<Map<CameraBrand, UnsafeReason>>(emptyMap())
    val liveUnsafe: StateFlow<Map<CameraBrand, UnsafeReason>> = _liveUnsafe

    val isInitialized: Boolean get() = ::app.isInitialized

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        store = OfflineStore(File(app.filesDir, "offline-bodies"))
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _autoImport.value = prefs.getBoolean(KEY_AUTO, false)
        CameraPhotos.listeners += { fujiSignal.trySend(Unit) }
        scope.launch { for (ignored in fujiSignal) runCatching { processFuji() } }
        scope.launch {
            LumixHub.session.collect { s ->
                if (s == null) onLumixOffline()
                else if (syncTarget?.startsWith(BodyIdentity.LUMIX_PREFIX) == true) syncPage(s)
            }
        }
        scope.launch {
            // A user-started Lumix batch kept the engine out; pick its queue up once that is over.
            LumixHub.downloads.state.collect { st ->
                if (!st.active) lumixDrainWanted?.let { (key, session) -> drainLumixLater(key, session) }
            }
        }
        fujiSignal.trySend(Unit)
    }

    // region Public API for the gallery ---------------------------------------------------------

    /** Body the gallery should show for [brand]: the live one when pinned, else the saved profile's. */
    fun activeBodyKey(brand: CameraBrand): String? = when (brand) {
        // Only a unit-named SSID/name pins a saved profile to a body; a profile-to-body mapping learned
        // online could be wrong when the phone was already joined to another camera's Wi-Fi.
        CameraBrand.LUMIX -> _lumixLiveBody.value ?: LumixHub.activeCamera?.let { cam ->
            BodyIdentity.lumixKeyForProfile(cam.ssid, cam.name)
        }
        CameraBrand.FUJIFILM -> {
            val p = FujiPrefs(app)
            (BodyIdentity.fuji(p.cameraAddress, p.cameraName) as? BodyResolution.Safe)?.bodyKey
        }
    }

    /** Loads a body's stored state into [bodies] (cheap after the first call). */
    fun ensureLoaded(bodyKey: String) {
        if (_bodies.value.containsKey(bodyKey)) return
        scope.launch { lock.withLock { record(bodyKey); publish(bodyKey) } }
    }

    fun setAutoImport(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO, enabled).apply()
        _autoImport.value = enabled
    }

    /** Queue for import (offline or online). Online it starts at once unless the user paused this link. */
    fun enqueue(bodyKey: String, keys: List<String>, confirmed: (() -> Unit)? = null) = mutate(bodyKey, kick = true, confirmed) { ImportPlanner.enqueue(it, keys) }

    fun dequeue(bodyKey: String, keys: Collection<String>, confirmed: (() -> Unit)? = null) = mutate(bodyKey, kick = false, confirmed) { ImportPlanner.dequeue(it, keys) }

    fun clearQueue(bodyKey: String) = mutate(bodyKey, kick = false) { ImportPlanner.clearQueue(it) }

    /** Stops the running transfer of [bodyKey] after the current file and holds the queue for this link. */
    fun cancelActive(bodyKey: String) {
        scope.launch {
            lock.withLock {
                runtime[bodyKey] = rt(bodyKey).copy(paused = true)
                publish(bodyKey)
            }
            if (bodyKey.startsWith(BodyIdentity.LUMIX_PREFIX)) {
                if (_lumixLiveBody.value == bodyKey) LumixHub.cancelActiveTransfer()
            } else {
                withContext(Dispatchers.Main) { if (CameraPhotos.downloading) CameraPhotos.stopImport() }
            }
        }
    }

    /** Lifts a pause and drains the queue now if the body is linked. */
    fun importNow(bodyKey: String) {
        scope.launch {
            lock.withLock { runtime[bodyKey] = rt(bodyKey).copy(paused = false) }
            kick(bodyKey)
        }
    }

    /** Stable per-body key of a Lumix listing entry, the same online and offline. */
    fun lumixKey(item: MediaItem): String = "${item.id}|${item.title}|${item.date.orEmpty()}"

    fun cullKey(camera: String?, entry: String): String =
        (camera.orEmpty() + "|" + entry).replace("%", "%25").replace(";", "%3B")

    /** Rebuilds Lumix items from a snapshot (for the offline grid / thumbnails from disk cache). */
    fun lumixItem(entry: RemoteEntry): MediaItem? {
        val x = entry.extra
        val id = x["id"] ?: return null
        return MediaItem(
            id = id,
            title = x["title"] ?: entry.name,
            date = x["date"]?.takeIf { it.isNotEmpty() },
            thumbUrl = x["tn"],
            largeUrl = x["lg"],
            originalUrl = x["org"],
            originalSize = x["orgSize"]?.toLongOrNull() ?: -1L,
            rawUrl = x["raw"],
            rawSize = x["rawSize"]?.toLongOrNull() ?: -1L,
            isVideo = entry.isVideo,
        )
    }

    /** Opener for offline thumbnail reads: only the disk cache can answer. */
    val offlineOpener: UrlOpener = UrlOpener { throw IOException("offline") }

    // endregion

    // region Lumix -------------------------------------------------------------------------------

    @Volatile private var syncTarget: String? = null
    @Volatile var syncFailed = false
        private set
    private var firstPageJob: Pair<CameraSession, Deferred<Pair<Int, List<MediaItem>>>>? = null

    @Synchronized fun requestSync(key: String?) {
        syncTarget = key
        syncFailed = false
        firstPageJob?.second?.cancel()
        firstPageJob = null
    }

    // The transfer owns this read even if the gallery leaves composition.
    @Synchronized fun syncPage(session: CameraSession): Deferred<Pair<Int, List<MediaItem>>>? {
        val key = syncTarget?.takeIf { it.startsWith(BodyIdentity.LUMIX_PREFIX) } ?: return null
        if (session !== LumixHub.session.value) return null
        firstPageJob?.takeIf { it.first === session }?.let { return it.second }
        val job = scope.async {
            try {
                val page = session.firstMediaPage(LUMIX_PAGE)
                if (syncTarget == key && LumixHub.session.value === session) {
                    onLumixAlbumListed(session, page.first, page.second, force = true)
                }
                page
            } catch (e: Exception) {
                if (syncTarget == key && session === LumixHub.session.value) syncFailed = true
                throw e
            }
        }
        firstPageJob = session to job
        return job
    }

    @Volatile private var verified: Pair<CameraSession, List<RemoteEntry>>? = null
    @Volatile private var lumixJob: Job? = null
    @Volatile private var _lumixLiveBodySession: CameraSession? = null
    @Volatile private var lumixJobSession: CameraSession? = null
    @Volatile private var lumixDrainWanted: Pair<String, CameraSession>? = null

    /**
     * Gallery hook: the album of [session] has listed its newest page. Identifies the body, relists
     * what changed, then drains the queue. Repeated calls for the same session only re-drain unless
     * [force] (pull-to-refresh) asks for a new listing.
     */
    @Synchronized fun onLumixAlbumListed(session: CameraSession, total: Int, firstPage: List<MediaItem>, force: Boolean = false) {
        if (!::app.isInitialized || session !== LumixHub.session.value) return
        if (lumixJob?.isActive == true && lumixJobSession === session) return
        val last = verified?.takeIf { it.first === session }?.second
        val relist = force || lumixJobSession !== session || last == null || last.size != total ||
            firstPage.map(::lumixEntry) != last.take(firstPage.size)
        lumixJobSession = session
        lumixJob = scope.launch {
            if (!relist) {
                _lumixLiveBody.value?.let { drainLumix(it, session) }
                return@launch
            }
            verified = null
            val ddd = runCatching { session.upnp.fetchDeviceDescription() }.getOrNull()
            if (LumixHub.session.value !== session) return@launch
            val resolution = BodyIdentity.lumix(ddd?.friendlyName, session.client.lastGrantedCameraName, LumixHub.wifi.value.ssid)
            if (resolution !is BodyResolution.Safe) {
                val reason = (resolution as BodyResolution.Unsafe).reason
                LumixHub.log.add("Offline import: body not identified ($reason), auto import off for this link")
                _lumixLiveBody.value = null
                _liveUnsafe.value = _liveUnsafe.value + (CameraBrand.LUMIX to reason)
                return@launch
            }
            val key = resolution.bodyKey
            val profile = LumixHub.activeCamera
            val expected = profile?.let { BodyIdentity.lumixKeyForProfile(it.ssid, it.name) }
            val requested = syncTarget
            if ((requested != null && requested != key) || (expected != null && expected != key)) {
                _lumixLiveBody.value = null
                _liveUnsafe.value = _liveUnsafe.value + (CameraBrand.LUMIX to UnsafeReason.CONFLICT)
                return@launch
            }
            _liveUnsafe.value = _liveUnsafe.value - CameraBrand.LUMIX
            _lumixLiveBody.value = key
            lock.withLock {
                record(key)
                // A refresh on the same link keeps the user's pause; a new link starts clean.
                runtime[key] = if (_lumixLiveBodySession === session) rt(key).copy(phase = OfflinePhase.LISTING)
                else Runtime(phase = OfflinePhase.LISTING)
                _lumixLiveBodySession = session
                publish(key)
            }
            val end = listLumix(session, key, resolution.label, total, firstPage)
            LumixHub.log.add("Offline import: ${resolution.label} listed ($end)")
            if (end == ListingEnd.END) drainLumix(key, session)
            else if (session === LumixHub.session.value) {
                if (syncTarget == key) syncFailed = true
                lock.withLock {
                    runtime[key] = rt(key).copy(phase = OfflinePhase.CONNECTED_IDLE)
                    publish(key)
                }
            }
        }
    }

    private suspend fun listLumix(session: CameraSession, key: String, label: String, total: Int, firstPage: List<MediaItem>): ListingEnd {
        val cameraId = LumixHub.activeCamera?.id
        if (total < 0 || firstPage.size != minOf(total, LUMIX_PAGE)) return ListingEnd.INTERRUPTED
        val fresh = firstPage.mapTo(ArrayList(), ::lumixEntry)
        while (fresh.size < total) {
            if (!lumixLinkUsable(session)) return ListingEnd.INTERRUPTED
            val remaining = total - fresh.size
            val count = minOf(remaining, LUMIX_PAGE)
            val page = runCatching { session.upnp.browse(remaining - count, count) }.getOrNull()
                ?: return ListingEnd.INTERRUPTED
            if (page.totalMatches != total || page.items.size != count || page.numberReturned != count)
                return ListingEnd.INTERRUPTED
            page.items.asReversed().mapTo(fresh, ::lumixEntry)
        }
        if (fresh.distinctBy { it.key }.size != total) return ListingEnd.INTERRUPTED
        if (total > firstPage.size && runCatching { session.upnp.totalCount() }.getOrNull() != total)
            return ListingEnd.INTERRUPTED
        val previous = lock.withLock {
            if (!lumixLinkUsable(session) || cameraId != LumixHub.activeCamera?.id || _lumixLiveBody.value != key)
                return ListingEnd.INTERRUPTED
            val rec = record(key)
            val now = maxOf(System.currentTimeMillis(), (rec.snapshot?.listedAtMs ?: 0L) + 1)
            val snap = ImportPlanner.mergeListing(rec.snapshot, key, CameraBrand.LUMIX, label, fresh, ListingEnd.END, now)
            val st = ImportPlanner.absorbListing(rec.state, fresh, ListingEnd.END, _autoImport.value, now)
            if (!save(OfflineStore.Record(snap, st))) return ListingEnd.INTERRUPTED
            waiting.remove(key)
            verified = session to fresh
            publish(key)
            rec.snapshot?.entries.orEmpty()
        }
        val live = fresh.mapTo(HashSet()) { it.key }
        val removed = previous.filter { it.key !in live }
        if (removed.isNotEmpty()) {
            withContext(Dispatchers.Main) {
                LumixHub.forgetCullFlags(removed.mapTo(HashSet()) { cullKey(cameraId, it.key) })
            }
        }
        if (previous != fresh) {
            ThumbLoader(app, cameraId ?: key).pruneRemoved(previous.mapNotNull(::lumixItem), fresh.mapNotNull(::lumixItem))
        }
        return ListingEnd.END
    }

    private fun lumixLinkUsable(session: CameraSession) =
        LumixHub.session.value === session && !LumixHub.shutterRunning && session.mode != "rec"

    private suspend fun drainLumix(key: String, session: CameraSession) {
        if (!lumixLinkUsable(session) || _lumixLiveBody.value != key || verified?.first !== session) return
        if (LumixHub.downloads.isActive) {
            lumixDrainWanted = key to session
            lock.withLock { runtime[key] = rt(key).copy(phase = OfflinePhase.CONNECTED_IDLE); publish(key) }
            return
        }
        lumixDrainWanted = null
        val label: String
        val tasks = ArrayList<BatchDownloader.Task>()
        val keyByItem = HashMap<BatchDownloader.Task, String>()
        lock.withLock {
            val rec = record(key)
            val snap = rec.snapshot ?: return
            label = snap.label
            if (rt(key).paused || key in failedWrites) {
                runtime[key] = rt(key).copy(phase = OfflinePhase.CONNECTED_IDLE)
                publish(key)
                return
            }
            if (rec.state.queued.isEmpty()) {
                runtime[key] = rt(key).copy(phase = OfflinePhase.CONNECTED_IDLE)
                publish(key)
                return
            }
            val live = verified?.takeIf { it.first === session }?.second ?: return
            val names = candidateNames(rec.state, live)
            val local = LocalAlbumScanner.scan(app, BodyAlbum.lumixRelativeDir(label), names, listOf(MediaPublisher.DEFAULT_DIR))
            val plan = ImportPlanner.plan(rec.state, live, local)
            val st = ImportPlanner.markImported(rec.state, plan.alreadyLocal)
            val unresolved = plan.missing.toMutableSet()
            if (st != rec.state && !save(rec.copy(state = st))) return
            for (entry in plan.download) {
                val item = lumixItem(entry)
                if (item == null) { unresolved.add(entry.key); continue }
                val part = if (item.originalUrl != null) BatchDownloader.Part.ORIGINAL else BatchDownloader.Part.RAW
                val task = LumixHub.downloads.tasksFor(item, setOf(part)).firstOrNull()
                if (task == null) { unresolved.add(entry.key); continue }
                tasks += task
                keyByItem[task] = entry.key
            }
            waiting[key] = unresolved
            runtime[key] = rt(key).copy(
                phase = if (tasks.isEmpty()) OfflinePhase.CONNECTED_IDLE else OfflinePhase.IMPORTING,
                done = 0,
                total = tasks.size,
            )
            publish(key)
        }
        if (tasks.isEmpty()) return
        val destination = BatchDownloader.Destination(
            stagingKey = key,
            relativeDir = BodyAlbum.lumixRelativeDir(label),
            isInterrupted = { rt(key).paused || !lumixLinkUsable(session) || _lumixLiveBody.value != key },
            onSaved = { task, _ ->
                val entryKey = keyByItem[task]
                mutateNow(key) {
                    runtime[key] = rt(key).let { r -> r.copy(done = r.done + 1) }
                    if (entryKey != null) ImportPlanner.markImported(it, listOf(entryKey)) else it
                }
            },
            onFailed = { task, lost ->
                val entryKey = keyByItem[task]
                if (entryKey != null) mutateNow(key) { ImportPlanner.markFailed(it, entryKey, lost) }
            },
            onFinished = { _, _, stopped ->
                scope.launch {
                    lock.withLock {
                        if (lumixJobSession !== session) return@withLock
                        runtime[key] = if (LumixHub.session.value !== session) Runtime()
                        else rt(key).copy(phase = OfflinePhase.CONNECTED_IDLE, done = 0, total = 0, paused = rt(key).paused || stopped)
                        publish(key)
                    }
                    // Anything queued meanwhile goes next, unless the user or the link stopped us.
                    if (!stopped) drainLumixLater(key, session)
                }
            },
        )
        if (!lumixLinkUsable(session) || verified?.first !== session || _lumixLiveBody.value != key) {
            lock.withLock {
                if (lumixJobSession === session) {
                    runtime[key] = rt(key).copy(phase = OfflinePhase.CONNECTED_IDLE, total = 0, paused = true)
                    publish(key)
                }
            }
            return
        }
        if (!LumixHub.downloads.enqueueTasks(tasks, destination)) {
            lumixDrainWanted = key to session
            lock.withLock { runtime[key] = rt(key).copy(phase = OfflinePhase.CONNECTED_IDLE, total = 0); publish(key) }
        }
    }

    private fun drainLumixLater(key: String, session: CameraSession) {
        scope.launch {
            while (LumixHub.downloads.isActive) delay(150)
            val hasWork = lock.withLock {
                val r = record(key)
                r.state.queued.any { (r.state.failures[it] ?: 0) < ImportPlanner.MAX_FAILURES && it !in r.state.imported }
            }
            if (hasWork || lumixDrainWanted?.first == key) drainLumix(key, session)
        }
    }

    private fun onLumixOffline() {
        val key = _lumixLiveBody.value
        _lumixLiveBody.value = null
        _liveUnsafe.value = _liveUnsafe.value - CameraBrand.LUMIX
        lumixDrainWanted = null
        verified = null
        lumixJob?.cancel()
        lumixJobSession = null
        _lumixLiveBodySession = null
        if (key != null) scope.launch {
            lock.withLock { runtime[key] = Runtime(); publish(key) }
        }
    }

    private fun lumixEntry(item: MediaItem): RemoteEntry {
        val part = if (item.originalUrl != null) BatchDownloader.Part.ORIGINAL else BatchDownloader.Part.RAW
        val name = LumixHub.downloads.tasksFor(item, setOf(part)).firstOrNull()?.name ?: item.title
        val extra = buildMap {
            put("id", item.id)
            put("title", item.title)
            put("date", item.date.orEmpty())
            item.thumbUrl?.let { put("tn", it) }
            item.largeUrl?.let { put("lg", it) }
            item.originalUrl?.let { put("org", it) }
            put("orgSize", item.originalSize.toString())
            item.rawUrl?.let { put("raw", it) }
            put("rawSize", item.rawSize.toString())
        }
        return RemoteEntry(
            key = lumixKey(item),
            name = name,
            takenMs = parseLumixDate(item.date),
            sizeBytes = if (part == BatchDownloader.Part.ORIGINAL) item.originalSize else item.rawSize,
            isVideo = item.isVideo,
            isRaw = part == BatchDownloader.Part.RAW,
            extra = extra,
        )
    }

    private fun parseLumixDate(date: String?): Long = runCatching {
        LocalDateTime.parse(date!!.take(19)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrDefault(0L)

    // endregion

    // region Fujifilm ----------------------------------------------------------------------------

    private val fujiSignal = Channel<Unit>(Channel.CONFLATED)
    /** Body whose current PTP session has been taken in, and the listing size seen last. */
    private var fujiSessionBody: String? = null
    @Volatile private var fujiListed: List<RemoteEntry>? = null
    private var fujiBatch: Set<String> = emptySet()
    @Volatile private var fujiInFlight: List<String>? = null

    private suspend fun processFuji() {
        // CameraPhotos notifies listeners before delivering the stopped flag to importKeys.
        if (fujiInFlight != null && !CameraPhotos.downloading) return
        val ready = CameraPhotos.state is CameraPhotos.State.Ready
        if (!ready) {
            val key = fujiSessionBody ?: return
            if (CameraPhotos.downloading || CameraPhotos.reconnecting) return
            fujiSessionBody = null
            fujiListed = null
            fujiBatch = emptySet()
            _liveUnsafe.value = _liveUnsafe.value - CameraBrand.FUJIFILM
            lock.withLock { runtime[key] = Runtime(); publish(key) }
            return
        }
        val p = FujiPrefs(app)
        val address = p.cameraAddress
        val resolution = BodyIdentity.fuji(address, p.cameraName)
        if (resolution !is BodyResolution.Safe) {
            _liveUnsafe.value = _liveUnsafe.value + (CameraBrand.FUJIFILM to (resolution as BodyResolution.Unsafe).reason)
            return
        }
        val key = resolution.bodyKey
        if (syncTarget?.let { it != key } == true) {
            _liveUnsafe.value = _liveUnsafe.value + (CameraBrand.FUJIFILM to UnsafeReason.CONFLICT)
            return
        }
        if (fujiSessionBody != key) {
            fujiSessionBody = key
            fujiListed = null
            fujiBatch = emptySet()
            lock.withLock { record(key); runtime[key] = Runtime(phase = OfflinePhase.LISTING); publish(key) }
        }
        if (!CameraPhotos.listingComplete) {
            fujiListed = null
            lock.withLock {
                runtime[key] = rt(key).copy(phase = OfflinePhase.LISTING)
                publish(key)
            }
            return
        }
        val photos = CameraPhotos.photos(app)
        val onCamera = photos.filter { it.handle != null }
        if (onCamera.any { !BodyIdentity.fujiKeyBelongs(it.key, address) }) {
            // Listing and saved address disagree (camera switched mid-session): stand still.
            _liveUnsafe.value = _liveUnsafe.value + (CameraBrand.FUJIFILM to UnsafeReason.CONFLICT)
            return
        }
        _liveUnsafe.value = _liveUnsafe.value - CameraBrand.FUJIFILM
        if (!CameraPhotos.listingComplete || CameraPhotos.state !is CameraPhotos.State.Ready) return
        val entries = onCamera.map { ph ->
            RemoteEntry(ph.key, ph.filename, ph.taken, ph.size, ph.isVideo, ph.isRaw, mapOf("slot" to ph.slot.toString()))
        }
        val haveLocal = onCamera.filter { it.uri != null }.map { it.key }
        val downloading = CameraPhotos.downloading
        lock.withLock {
            if (!CameraPhotos.listingComplete || CameraPhotos.state !is CameraPhotos.State.Ready ||
                p.cameraAddress != address || entries.distinctBy { it.key }.size != entries.size) return
            var rec = record(key)
            if (entries != fujiListed) {
                waiting.remove(key)
                fujiListed = entries
                val end = ListingEnd.END
                val now = maxOf(System.currentTimeMillis(), (rec.snapshot?.listedAtMs ?: 0L) + 1)
                val previous = migrateFujiQueue(rec.state, entries)
                rec = OfflineStore.Record(
                    ImportPlanner.mergeListing(rec.snapshot, key, CameraBrand.FUJIFILM, resolution.label, entries, end, now),
                    ImportPlanner.absorbListing(previous, entries, end, _autoImport.value, now),
                )
            }
            val confirmed = haveLocal.filter { it !in rec.state.imported && it !in rec.state.queuedSizes }
            val matched = onCamera.filter { it.uri != null && it.size > 0 && rec.state.queuedSizes[it.key] == it.size }
            var st = ImportPlanner.markImported(rec.state, confirmed + matched.map { it.key })
            if (!downloading && fujiBatch.isNotEmpty()) {
                // The batch we started is over: what is still not on the phone failed, unless the link went.
                val linkLost = !CameraPhotos.listingComplete || rt(key).paused || CameraPhotos.state !is CameraPhotos.State.Ready
                fujiBatch.filter { it !in haveLocal && it in st.queued }.forEach { st = ImportPlanner.markFailed(st, it, linkLost) }
                fujiBatch = emptySet()
            }
            if (rec.state != st || rec.snapshot !== records[key]?.snapshot) {
                if (!save(rec.copy(state = st))) {
                    fujiListed = null
                    return
                }
            }
            runtime[key] = rt(key).copy(phase = if (downloading) OfflinePhase.IMPORTING else OfflinePhase.CONNECTED_IDLE)
            publish(key)
        }
        if (CameraPhotos.listingComplete && !downloading) drainFuji(key, resolution.label, entries)
    }

    private suspend fun drainFuji(key: String, label: String, onCamera: List<RemoteEntry>) {
        val keys = lock.withLock {
            if (rt(key).paused || key in failedWrites) return
            val rec = record(key)
            if (rec.state.queued.isEmpty()) return
            val names = candidateNames(rec.state, onCamera)
            val local = LocalAlbumScanner.scan(app, FujifilmCamera.picturesFolder(app), names) +
                LocalAlbumScanner.scan(app, FujifilmCamera.downloadsFolder(app), names)
            val plan = ImportPlanner.plan(rec.state, onCamera, local)
            val st = ImportPlanner.markImported(rec.state, plan.alreadyLocal)
            waiting[key] = if (CameraPhotos.listingComplete) plan.missing.toSet() else emptySet()
            if (st != rec.state && !save(rec.copy(state = st))) return
            plan.download.map { it.key }.also { keys ->
                if (keys.isNotEmpty()) fujiInFlight = keys
                if (keys.isNotEmpty()) {
                    fujiBatch = keys.toSet()
                    runtime[key] = rt(key).copy(phase = OfflinePhase.IMPORTING, done = 0, total = keys.size)
                }
                publish(key)
            }
        }
        if (keys.isEmpty()) return
        LumixHub.log.add("Offline import: $label importing ${keys.size} queued")
        withContext(Dispatchers.Main) {
            if (rt(key).paused || activeBodyKey(CameraBrand.FUJIFILM) != key || CameraPhotos.state !is CameraPhotos.State.Ready || CameraPhotos.downloading) {
                lock.withLock {
                    fujiBatch = emptySet()
                    fujiInFlight = null
                    runtime[key] = rt(key).copy(phase = OfflinePhase.CONNECTED_IDLE, total = 0)
                    publish(key)
                }
                fujiSignal.trySend(Unit)
                return@withContext
            }
            CameraPhotos.importKeys(app, keys) { imported, stopped ->
                scope.launch {
                    lock.withLock {
                        if (fujiInFlight !== keys) return@withLock
                        fujiInFlight = null
                        runtime[key] = rt(key).copy(paused = rt(key).paused || stopped, done = imported, total = 0)
                    }
                    fujiSignal.trySend(Unit)
                }
            }
        }
    }

    // endregion

    // region State plumbing ------------------------------------------------------------------

    private fun candidateNames(state: BodyImportState, entries: List<RemoteEntry>): Set<String> {
        val queued = state.queued.toHashSet()
        return entries.filter { it.key in queued }.mapTo(HashSet()) { it.name.lowercase() }
    }

    private fun rt(key: String) = runtime[key] ?: Runtime()

    /** Caller holds [lock] (or runs on the downloader's single job via [mutateNow]). */
    private fun record(key: String): OfflineStore.Record = records.getOrPut(key) {
        store.load(key).let { old -> old.copy(state = ImportPlanner.pinSizes(old.state, old.snapshot?.entries.orEmpty())) }.also {
            if (store.damaged(key)) failedWrites.add(key)
            if (store.recovered(key)) restoredBodies.add(key)
        }
    }

    // Called under lock. Never expose a change as confirmed before the atomic replacement.
    private fun save(rec: OfflineStore.Record): Boolean {
        val key = rec.state.bodyKey
        val pinned = rec.copy(state = ImportPlanner.pinSizes(rec.state, rec.snapshot?.entries.orEmpty()))
        try {
            store.save(pinned)
        } catch (e: Exception) {
            failedWrites.add(key)
            runtime[key] = rt(key).copy(paused = true, phase = if (rt(key).phase == OfflinePhase.OFFLINE)
                OfflinePhase.OFFLINE else OfflinePhase.CONNECTED_IDLE)
            publish(key)
            return false
        }
        records[key] = pinned
        failedWrites.remove(key)
        return true
    }

    private fun mutate(bodyKey: String, kick: Boolean, confirmed: (() -> Unit)? = null, change: (BodyImportState) -> BodyImportState) {
        scope.launch {
            lock.withLock {
                val rec = record(bodyKey)
                if (!save(rec.copy(state = change(rec.state)))) return@launch
                publish(bodyKey)
            }
            if (confirmed != null) withContext(Dispatchers.Main) { confirmed() }
            if (kick) kick(bodyKey)
        }
    }

    /** From transfer callbacks: blocking is fine there, they run on the transfer job. */
    private fun mutateNow(bodyKey: String, change: (BodyImportState) -> BodyImportState) {
        kotlinx.coroutines.runBlocking {
            lock.withLock {
                val rec = record(bodyKey)
                save(rec.copy(state = change(rec.state)))
                publish(bodyKey)
            }
        }
    }

    private suspend fun kick(bodyKey: String) {
        if (bodyKey.startsWith(BodyIdentity.LUMIX_PREFIX)) {
            val session = LumixHub.session.value ?: return
            if (_lumixLiveBody.value == bodyKey && lumixJobSession === session && lumixJob?.isActive != true) {
                drainLumix(bodyKey, session)
            }
        } else if (fujiSessionBody == bodyKey) {
            fujiListed = null
            fujiSignal.trySend(Unit)
        }
    }

    private fun publish(key: String) {
        val rec = records[key] ?: return
        val r = rt(key)
        val snap: BodySnapshot? = rec.snapshot
        val st = rec.state
        val ui = OfflineBodyUi(
            bodyKey = key,
            brand = snap?.brand ?: if (key.startsWith(BodyIdentity.FUJI_PREFIX)) CameraBrand.FUJIFILM else CameraBrand.LUMIX,
            label = snap?.label ?: key.substringAfter(':'),
            entries = snap?.entries.orEmpty(),
            queued = st.queued,
            autoQueued = st.autoQueued,
            imported = st.imported,
            waiting = waiting[key].orEmpty().intersect(st.queued.toSet()),
            saveFailed = key in failedWrites,
            restored = key in restoredBodies,
            parked = st.failures.filterValues { it >= ImportPlanner.MAX_FAILURES }.keys,
            phase = r.phase,
            done = r.done,
            total = r.total,
            baselineReady = st.baselineAtMs != null,
            listedAtMs = snap?.listedAtMs ?: 0L,
            complete = snap?.complete == true,
            paused = r.paused,
        )
        _bodies.value = _bodies.value + (key to ui)
    }

    // endregion
}
