package io.github.bakaakari.opticlink.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.WifiLink
import io.github.bakaakari.lumixlink.protocol.CullFlag
import io.github.bakaakari.lumixlink.protocol.MediaItem
import io.github.bakaakari.lumixlink.service.BatchDownloader
import io.github.bakaakari.lumixlink.ui.GalleryStore
import io.github.bakaakari.lumixlink.ui.ThumbLoader
import io.github.bakaakari.opticlink.OpticCoordinator
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import androidx.compose.material3.TextButton
import io.github.bakaakari.opticlink.design.components.OpticActionButton
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import io.github.bakaakari.opticlink.media.PageMath
import io.github.bakaakari.opticlink.media.UnifiedLocalGallery
import io.github.bakaakari.opticlink.media.UnifiedLocalItem
import io.github.bakaakari.opticlink.offline.OfflineImportEngine
import io.github.bakaakari.opticlink.offline.OfflinePhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.mwgo.ffsync.CameraPhotos
import pl.mwgo.ffsync.FilmSimulationIndex
import pl.mwgo.ffsync.PhotoCulling
import pl.mwgo.ffsync.PhotoViewerActivity
import pl.mwgo.ffsync.VideoPlayerActivity

private const val LUMIX_PAGE = 50
/** Session whose listing [GalleryStore.items] holds; anything else is a different camera. */
private var lumixListedFor: Any? = null
private var lumixListedTotal = 0

@Composable
fun OpticGalleryScreen(
    activeBrand: CameraBrand,
    fujiTick: Int,
    requestWifi: (String?) -> Unit,
    onEditImports: () -> Unit,
    onChooseCamera: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        when {
            onChooseCamera != null -> EmptyGalleryCard(
                message = stringResource(R.string.optic_gallery_choose_camera),
                actionLabel = stringResource(R.string.optic_gallery_select),
                onAction = onChooseCamera,
                modifier = Modifier.weight(1f),
            )
            activeBrand == CameraBrand.FUJIFILM ->
                FujiCardGalleryBody(requestWifi, fujiTick = fujiTick, modifier = Modifier.weight(1f))
            else -> LumixCardGalleryBody(requestWifi, Modifier.weight(1f))
        }
        TextButton(onClick = onEditImports, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(stringResource(R.string.optic_edit_imports), color = OpticColors.TextSecondary)
        }
    }
}

@Composable
private fun FujiCardGalleryBody(
    requestWifi: (String?) -> Unit,
    fujiTick: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalBrandPalette.current
    val photos = remember(fujiTick) {
        CameraPhotos.photos(context)
    }
    val state = remember(fujiTick) { CameraPhotos.state }
    val downloading = remember(fujiTick) { CameraPhotos.downloading }
    val films = remember(fujiTick) { FilmSimulationIndex.snapshot(context) }
    val culls = remember(fujiTick) { PhotoCulling.snapshot(context) }

    val offlineBodies by OfflineImportEngine.bodies.collectAsState()
    val autoImport by OfflineImportEngine.autoImport.collectAsState()
    val liveUnsafe by OfflineImportEngine.liveUnsafe.collectAsState()
    val bodyKey = remember(fujiTick) {
        if (OfflineImportEngine.isInitialized) OfflineImportEngine.activeBodyKey(CameraBrand.FUJIFILM) else null
    }
    LaunchedEffect(bodyKey) { bodyKey?.let(OfflineImportEngine::ensureLoaded) }
    val body = bodyKey?.let { offlineBodies[it] }
    val queuedKeys = remember(body?.queued) { body?.queued?.toHashSet() ?: emptySet() }
    val selected = remember(bodyKey) { mutableStateMapOf<String, Boolean>() }

    var slotFilter by remember { mutableIntStateOf(0) } // 0 = all, 1 = slot 1, 2 = slot 2
    var pickedOnly by remember { mutableStateOf(false) }
    var filmFilter by remember { mutableStateOf<String?>(null) }

    val availableFilms = remember(photos, films) {
        photos.mapNotNull { films[it.key] }.distinct().sorted()
    }
    val hasMultipleSlots = remember(photos) {
        photos.map { it.slot }.filter { it > 0 }.distinct().size > 1
    }
    val pickedKeys = remember(photos, culls) {
        photos.filter { culls[it.key] == PhotoCulling.Flag.PICK }.map { it.key }
    }
    // Picks still only on the camera and not yet queued for this body.
    val pickedToQueue = remember(photos, culls, queuedKeys) {
        photos.filter { culls[it.key] == PhotoCulling.Flag.PICK && it.uri == null && it.key !in queuedKeys }.map { it.key }
    }
    val filtered = remember(photos, slotFilter, pickedOnly, filmFilter, films, culls) {
        photos.filter { p ->
            val slotOk = slotFilter == 0 || p.slot == slotFilter
            val pickOk = !pickedOnly || culls[p.key] == PhotoCulling.Flag.PICK
            val filmOk = filmFilter == null || films[p.key] == filmFilter
            slotOk && pickOk && filmOk
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Filter strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasMultipleSlots) {
                listOf(
                    0 to stringResource(R.string.optic_gallery_slot_all),
                    1 to stringResource(R.string.optic_gallery_slot1),
                    2 to stringResource(R.string.optic_gallery_slot2),
                ).forEach { (slot, label) ->
                    FilterPill(
                        label = label,
                        active = slotFilter == slot,
                        color = palette.primary,
                        onClick = { slotFilter = slot },
                    )
                }
            }
            FilterPill(
                label = "${stringResource(R.string.optic_gallery_picked)} (${pickedKeys.size})",
                active = pickedOnly,
                color = OpticColors.Emerald,
                onClick = { pickedOnly = !pickedOnly },
            )
            availableFilms.forEach { film ->
                FilterPill(
                    label = film,
                    active = filmFilter == film,
                    color = OpticColors.Brass,
                    onClick = { filmFilter = if (filmFilter == film) null else film },
                )
            }
        }

        OfflineImportStrip(body, liveUnsafe[CameraBrand.FUJIFILM], autoImport)
        if (!CameraPhotos.active && filtered.isNotEmpty()) {
            TextButton(onClick = {
                requestWifi(null)
            }) { Text(stringResource(R.string.optic_action_connect_wifi)) }
        }
        if (bodyKey != null) {
            OfflineSelectionBar(bodyKey, selected)
            if (body?.queued?.isNotEmpty() == true && body.phase == OfflinePhase.OFFLINE) {
                TextButton(onClick = { requestWifi(bodyKey) }) {
                    Text(stringResource(R.string.only_sync_pending, body.queued.size))
                }
            }
        }

        // Action row (Full 102MP Viewer / Import New / Download Picked / Cancel)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (downloading) {
                TactileSurface(
                    onClick = {
                        if (body != null) OfflineImportEngine.cancelActive(body.bodyKey)
                        else CameraPhotos.stopImport()
                    },
                    cornerRadius = 14.dp,
                    backgroundColor = OpticColors.Crimson.copy(alpha = 0.2f),
                    borderColor = OpticColors.CrimsonBright,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                ) {
                    Text(
                        text = stringResource(R.string.optic_action_cancel),
                        style = MaterialTheme.typography.labelLarge,
                        color = OpticColors.CrimsonBright,
                    )
                }
            } else if (bodyKey != null && pickedToQueue.isNotEmpty()) {
                // Offline or online, picks go through the body's persistent queue.
                TactileSurface(
                    onClick = { OfflineImportEngine.enqueue(bodyKey, pickedToQueue) },
                    cornerRadius = 14.dp,
                    backgroundColor = OpticColors.Emerald.copy(alpha = 0.18f),
                    borderColor = OpticColors.Emerald.copy(alpha = 0.55f),
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (CameraPhotos.active) R.string.optic_gallery_dl_picked else R.string.optic_offline_queue_n,
                            pickedToQueue.size,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = OpticColors.Emerald,
                    )
                }
            } else if (bodyKey == null && pickedKeys.isNotEmpty() && CameraPhotos.active) {
                TactileSurface(
                    onClick = {
                        CameraPhotos.importKeys(context, pickedKeys) { _, _ -> }
                    },
                    cornerRadius = 14.dp,
                    backgroundColor = OpticColors.Emerald.copy(alpha = 0.18f),
                    borderColor = OpticColors.Emerald.copy(alpha = 0.55f),
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                ) {
                    Text(
                        text = stringResource(R.string.optic_gallery_dl_picked, pickedKeys.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = OpticColors.Emerald,
                    )
                }
            } else if (CameraPhotos.active) {
                TactileSurface(
                    onClick = {
                        CameraPhotos.importNew(context) { _, _ -> }
                    },
                    cornerRadius = 14.dp,
                    backgroundColor = palette.primary.copy(alpha = 0.16f),
                    borderColor = palette.primary.copy(alpha = 0.5f),
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                ) {
                    Text(
                        text = stringResource(R.string.optic_gallery_import_all),
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.primary,
                    )
                }
            }

            if (CameraPhotos.active && photos.isNotEmpty()) {
                TactileSurface(
                    onClick = {
                        context.startActivity(android.content.Intent(context, PhotoViewerActivity::class.java))
                    },
                    cornerRadius = 14.dp,
                    backgroundColor = OpticColors.SurfaceElevated,
                    borderColor = OpticColors.BorderBright,
                    modifier = Modifier.height(40.dp),
                ) {
                    Text(
                        text = "102MP PRO",
                        style = MaterialTheme.typography.labelMedium,
                        color = OpticColors.TextPrimary,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            EmptyGalleryCard(
                message = if (state is CameraPhotos.State.Busy) {
                    stringResource(R.string.optic_state_connecting)
                } else if (photos.isNotEmpty()) {
                    stringResource(R.string.optic_gallery_no_match)
                } else if (CameraPhotos.active) {
                    stringResource(R.string.optic_gallery_empty)
                } else {
                    stringResource(R.string.optic_gallery_connect_prompt)
                },
                actionLabel = if (!CameraPhotos.active) stringResource(R.string.optic_action_connect_wifi) else null,
                onAction = {
                    requestWifi(null)
                },
                modifier = Modifier.weight(1f),
            )
        } else {
            val thumbs = rememberFujiGridThumbnails(filtered, photos)
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(bottom = 104.dp),
                modifier = Modifier.weight(1f),
            ) {
                itemsIndexed(filtered, key = { _, p -> p.key }) { index, photo ->
                    val bmp = thumbs.bitmap(photo, index)
                    val flag = culls[photo.key]
                    val isSelected = selected[photo.key] == true
                    val toggle = { if (isSelected) selected.remove(photo.key) else selected[photo.key] = true }
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(OpticColors.SurfaceElevated)
                            .combinedClickable(
                                onLongClick = { if (bodyKey != null && photo.uri == null) toggle() },
                                onClick = {
                                    val localUri = photo.uri
                                    if (selected.isNotEmpty()) {
                                        if (photo.uri == null) toggle()
                                    } else if (photo.isVideo && localUri != null) {
                                        context.startActivity(VideoPlayerActivity.intent(context, localUri))
                                    } else {
                                        context.startActivity(PhotoViewerActivity.intentAt(context, photo.key))
                                    }
                                },
                            ),
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = photo.filename,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        OfflineTileOverlay(queued = photo.key in queuedKeys, imported = photo.uri != null, selected = isSelected)
                        if (flag == PhotoCulling.Flag.PICK) {
                            Icon(
                                OpticIcons.StarFilled,
                                null,
                                tint = OpticColors.Emerald,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(5.dp)
                                    .size(14.dp),
                            )
                        }
                        if (photo.isVideo) {
                            BadgePill("MOV", Modifier.align(Alignment.BottomStart).padding(5.dp))
                        } else if (photo.slot > 0) {
                            BadgePill("S${photo.slot}", Modifier.align(Alignment.BottomStart).padding(5.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LumixCardGalleryBody(
    requestWifi: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalBrandPalette.current
    val scope = rememberCoroutineScope()
    val session by LumixHub.session.collectAsState()
    val wifi by LumixHub.wifi.collectAsState()
    val joining = wifi.link == WifiLink.JOINING || wifi.link == WifiLink.PAIRING
    val dl by LumixHub.downloads.state.collectAsState()
    val downloadedIds by LumixHub.downloads.downloadedIds.collectAsState()
    val cullFlags by LumixHub.cullFlags.collectAsState()
    val cameras by LumixHub.cameras.collectAsState()
    val cameraId by LumixHub.activeCameraId.collectAsState()
    val offlineBodies by OfflineImportEngine.bodies.collectAsState()
    val autoImport by OfflineImportEngine.autoImport.collectAsState()
    val liveUnsafe by OfflineImportEngine.liveUnsafe.collectAsState()
    val liveBody by OfflineImportEngine.lumixLiveBody.collectAsState()
    val savedBody = remember(cameras, liveBody, session) {
        if (OfflineImportEngine.isInitialized) OfflineImportEngine.activeBodyKey(CameraBrand.LUMIX) else null
    }
    val bodyKey = if (session != null) liveBody else savedBody
    LaunchedEffect(bodyKey) { bodyKey?.let(OfflineImportEngine::ensureLoaded) }
    val body = bodyKey?.let { offlineBodies[it] }
    val queuedKeys = remember(body?.queued) { body?.queued?.toHashSet() ?: emptySet() }
    val selected = remember(bodyKey) { mutableStateMapOf<String, Boolean>() }

    // Items belong to the session that listed them; a new camera never shows the last one's card.
    var items by remember {
        mutableStateOf(if (session != null && session === lumixListedFor) GalleryStore.items else emptyList())
    }
    var total by remember { mutableIntStateOf(if (session != null && session === lumixListedFor) lumixListedTotal else 0) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var listFailed by remember { mutableStateOf(false) }
    var filterIndex by rememberSaveable { mutableIntStateOf(0) } // 0=All, 1=Picked, 2=Photo, 3=Video

    fun reload(force: Boolean = false) {
        val activeSession = session ?: return
        if (loading || loadingMore) return
        loading = true
        listFailed = false
        scope.launch(Dispatchers.IO) {
            val owned = OfflineImportEngine.syncPage(activeSession)
            val result = runCatching {
                owned?.await() ?: activeSession.firstMediaPage(LUMIX_PAGE)
            }
            withContext(Dispatchers.Main) {
                if (session !== activeSession) return@withContext
                loading = false
                result.onSuccess { (count, loaded) ->
                    items = loaded
                    total = count
                    GalleryStore.items = loaded
                    lumixListedFor = activeSession
                    lumixListedTotal = count
                    if (owned == null) OfflineImportEngine.onLumixAlbumListed(activeSession, count, loaded, force)
                }.onFailure {
                    LumixHub.log.add("Gallery listing failed: ${it.javaClass.simpleName}")
                    listFailed = true
                }
            }
        }
    }

    fun loadMore() {
        val activeSession = session ?: return
        if (loadingMore || loading || !PageMath.hasMore(total, items.size)) return
        loadingMore = true
        val page = PageMath.nextPageIndex(items.size, LUMIX_PAGE)
        scope.launch(Dispatchers.IO) {
            val more = runCatching { activeSession.upnp.newestPage(total, page, pageSize = LUMIX_PAGE) }.getOrNull()
            withContext(Dispatchers.Main) {
                loadingMore = false
                if (session !== activeSession || more == null) return@withContext
                val seen = items.mapTo(HashSet()) { it.id }
                items = items + more.filter { seen.add(it.id) }
                GalleryStore.items = items
            }
        }
    }

    LaunchedEffect(session) {
        val active = session
        if (active == null) {
            loading = false
            loadingMore = false
            return@LaunchedEffect
        }
        if (active !== lumixListedFor) {
            filterIndex = 0
            listFailed = false
            loading = false
            loadingMore = false
            items = emptyList()
            total = 0
            GalleryStore.items = emptyList()
        }
        if (items.isEmpty() || active.mode != "play") reload(force = true)
        else OfflineImportEngine.onLumixAlbumListed(active, total, items)
    }

    val warmItems = remember(body?.entries, body?.phase, items, session) {
        if (session != null && body != null && body.entries.size > items.size && body.complete && body.phase == OfflinePhase.CONNECTED_IDLE)
            body.entries.mapNotNull(OfflineImportEngine::lumixItem) else items
    }
    WarmAlbumTiles(warmItems, session, dl.active || loading || listFailed || session !== lumixListedFor)
    fun flagKey(item: MediaItem) = OfflineImportEngine.cullKey(cameraId, OfflineImportEngine.lumixKey(item))
    val pickedItems = remember(items, cameraId, cullFlags) {
        items.filter { cullFlags[flagKey(it)] == CullFlag.PICK }
    }
    val pickCount = remember(session, body?.entries, pickedItems, cullFlags, cameraId) {
        if (session != null) pickedItems.size else body?.entries?.count {
            cullFlags[OfflineImportEngine.cullKey(cameraId, it.key)] == CullFlag.PICK
        } ?: 0
    }
    val filtered = remember(items, cameraId, filterIndex, cullFlags) {
        when (filterIndex) {
            1 -> items.filter { cullFlags[flagKey(it)] == CullFlag.PICK }
            2 -> items.filter { !it.isVideo }
            3 -> items.filter { it.isVideo }
            else -> items
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterPill(stringResource(R.string.optic_gallery_all), filterIndex == 0, palette.primary) { filterIndex = 0 }
            FilterPill("${stringResource(R.string.optic_gallery_picked)} ($pickCount)", filterIndex == 1, OpticColors.Emerald) { filterIndex = 1 }
            FilterPill(stringResource(R.string.optic_gallery_photo), filterIndex == 2, palette.primary) { filterIndex = 2 }
            FilterPill(stringResource(R.string.optic_gallery_video), filterIndex == 3, OpticColors.Amber) { filterIndex = 3 }
            if (session != null) {
                TactileSurface(
                    onClick = { reload(force = true) },
                    cornerRadius = 12.dp,
                    backgroundColor = OpticColors.SurfaceElevated,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(OpticIcons.Refresh, null, tint = OpticColors.TextSecondary, modifier = Modifier.size(14.dp))
                }
            }
        }

        OfflineImportStrip(body, if (session != null) liveUnsafe[CameraBrand.LUMIX] else null, autoImport)
        if (bodyKey != null) {
            OfflineSelectionBar(bodyKey, selected)
            if (body?.queued?.isNotEmpty() == true && body.phase == OfflinePhase.OFFLINE) {
                TextButton(onClick = { requestWifi(bodyKey) }) {
                    Text(stringResource(R.string.only_sync_pending, body.queued.size))
                }
            }
        }

        if (dl.active) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(OpticColors.SurfaceElevated)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LinearProgressIndicator(
                    progress = { dl.fraction.coerceIn(0f, 1f) },
                    color = palette.primary,
                    trackColor = OpticColors.Border,
                    modifier = Modifier.weight(1f).height(3.dp).clip(CircleShape),
                )
                Text("${dl.done}/${dl.count}", style = MaterialTheme.typography.labelSmall, color = OpticColors.TextPrimary)
                TactileSurface(
                    onClick = {
                        if (liveBody != null && body?.phase == OfflinePhase.IMPORTING)
                            OfflineImportEngine.cancelActive(body.bodyKey)
                        else LumixHub.cancelActiveTransfer()
                    },
                    cornerRadius = 8.dp,
                    backgroundColor = OpticColors.Crimson.copy(alpha = 0.2f),
                    modifier = Modifier.height(26.dp),
                ) {
                    Text(
                        stringResource(R.string.optic_action_cancel),
                        style = MaterialTheme.typography.labelSmall,
                        color = OpticColors.CrimsonBright,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            }
        } else if (session != null && pickedItems.isNotEmpty()) {
            TactileSurface(
                onClick = {
                    if (session == null) return@TactileSurface
                    val pinned = liveBody
                    if (pinned != null) {
                        // Pinned body: the per-body queue (own album, own ledger, resumable).
                        val keys = pickedItems.map(OfflineImportEngine::lumixKey).filter { it !in (body?.imported ?: emptySet()) }
                        if (keys.isNotEmpty()) OfflineImportEngine.enqueue(pinned, keys)
                    } else {
                        val toDownload = pickedItems.filter { it.id !in downloadedIds }
                        if (toDownload.isNotEmpty()) LumixHub.downloads.enqueue(toDownload, setOf(BatchDownloader.Part.ORIGINAL))
                    }
                },
                cornerRadius = 14.dp,
                backgroundColor = OpticColors.Emerald.copy(alpha = 0.16f),
                borderColor = OpticColors.Emerald.copy(alpha = 0.5f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp),
            ) {
                Text(
                    text = stringResource(R.string.optic_gallery_dl_picked, pickedItems.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = OpticColors.Emerald,
                )
            }
        }

        if (session == null && body != null && body.entries.isNotEmpty()) {
            if (!joining) {
                TelemetryChip(
                    text = stringResource(R.string.optic_action_connect_wifi),
                    color = palette.primary,
                    accentBackground = palette.primary.copy(alpha = 0.16f),
                    onClick = {
                        requestWifi(null)
                    },
                )
            }
            val visible = remember(body, filterIndex, cullFlags) {
                if (filterIndex == 0) body else body.copy(entries = body.entries.filter { entry ->
                    when (filterIndex) {
                        1 -> cullFlags[OfflineImportEngine.cullKey(cameraId, entry.key)] == CullFlag.PICK
                        2 -> !entry.isVideo
                        else -> entry.isVideo
                    }
                })
            }
            LumixOfflineGrid(visible, selected, Modifier.weight(1f))
        } else if (session == null) {
            EmptyGalleryCard(
                message = stringResource(if (joining) R.string.optic_state_connecting else R.string.optic_gallery_connect_prompt),
                actionLabel = if (joining) null else stringResource(R.string.optic_action_connect_wifi),
                onAction = {
                    requestWifi(null)
                },
                modifier = Modifier.weight(1f),
            )
        } else if (loading) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = palette.primary, strokeWidth = 2.5.dp)
            }
        } else if (listFailed && items.isEmpty()) {
            EmptyGalleryCard(
                message = stringResource(R.string.optic_media_list_failed),
                actionLabel = stringResource(R.string.optic_media_retry),
                onAction = { reload() },
                modifier = Modifier.weight(1f),
            )
        } else if (filtered.isEmpty() && !PageMath.hasMore(total, items.size)) {
            EmptyGalleryCard(
                message = stringResource(if (items.isEmpty()) R.string.optic_gallery_empty else R.string.optic_gallery_no_match),
                actionLabel = stringResource(if (items.isEmpty()) R.string.optic_action_refresh else R.string.optic_gallery_all),
                onAction = { if (items.isEmpty()) reload() else filterIndex = 0 },
                modifier = Modifier.weight(1f),
            )
        } else {
            val thumbLoader = remember(session) {
                ThumbLoader(context, LumixHub.activeCamera?.id ?: "session-${System.identityHashCode(session)}")
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(bottom = 104.dp),
                modifier = Modifier.weight(1f),
            ) {
                itemsIndexed(filtered, key = { _, item -> item.id }) { _, item ->
                    var bmp by remember(item, thumbLoader) { mutableStateOf(thumbLoader.cached(item)) }
                    var failed by remember(item, thumbLoader) { mutableStateOf(false) }
                    var retry by remember(item, thumbLoader) { mutableIntStateOf(0) }
                    LaunchedEffect(item, thumbLoader, retry) {
                        if (bmp != null) return@LaunchedEffect
                        val active = session ?: return@LaunchedEffect
                        failed = false
                        bmp = thumbLoader.tile(item, active.opener)
                        failed = bmp == null
                    }
                    val flag = cullFlags[flagKey(item)] ?: CullFlag.NONE
                    val entryKey = OfflineImportEngine.lumixKey(item)
                    // Pinned body: its own ledger only; the legacy global id set can mix bodies.
                    val saved = if (liveBody != null) body?.imported?.contains(entryKey) == true else item.id in downloadedIds
                    val isSelected = selected[entryKey] == true
                    val toggle = { if (isSelected) selected.remove(entryKey) else selected[entryKey] = true }
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(OpticColors.SurfaceElevated)
                            .combinedClickable(
                                onLongClick = { if (liveBody != null) toggle() },
                                onClick = {
                                    if (selected.isNotEmpty()) {
                                        toggle()
                                    } else {
                                        val fullIdx = items.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                                        GalleryStore.items = items
                                        context.startActivity(LumixPhotoViewerActivity.intent(context, fullIdx))
                                    }
                                },
                            ),
                    ) {
                        bmp?.let { image ->
                            Image(
                                bitmap = image.asImageBitmap(),
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        if (bmp == null) {
                            if (failed) TextButton(onClick = { retry++ }, modifier = Modifier.align(Alignment.Center)) {
                                Text(stringResource(R.string.optic_media_retry))
                            } else CircularProgressIndicator(Modifier.align(Alignment.Center).size(18.dp), strokeWidth = 2.dp)
                        }
                        OfflineTileOverlay(queued = entryKey in queuedKeys, imported = saved, selected = isSelected)
                        if (flag == CullFlag.PICK) {
                            Icon(OpticIcons.StarFilled, null, tint = OpticColors.Emerald, modifier = Modifier.align(Alignment.TopStart).padding(5.dp).size(14.dp))
                        } else if (flag == CullFlag.REJECT) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0x88000000)),
                            )
                        }
                        if (item.isVideo) BadgePill("MP4", Modifier.align(Alignment.BottomStart).padding(5.dp))
                        else if (item.rawUrl != null) BadgePill("RW2", Modifier.align(Alignment.BottomEnd).padding(5.dp))
                    }
                }
                if (PageMath.hasMore(total, items.size)) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "more") {
                        LaunchedEffect(items.size) { loadMore() }
                        Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) {
                            if (loadingMore) {
                                CircularProgressIndicator(color = palette.primary, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                            } else {
                                TelemetryChip(
                                    text = "${stringResource(R.string.optic_media_load_more)}  ${items.size}/$total",
                                    color = OpticColors.TextSecondary,
                                    onClick = { loadMore() },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ImportedPhotoEditorPicker(
    refreshKey: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalBrandPalette.current
    var items by remember { mutableStateOf<List<UnifiedLocalItem>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var brandFilter by remember { mutableStateOf<CameraBrand?>(null) }
    val thumbs = remember { mutableStateMapOf<Long, Bitmap>() }
    val selected = remember { mutableStateMapOf<Long, Boolean>() }
    var studioAt by remember { mutableStateOf<Pair<List<UnifiedLocalItem>, Int>?>(null) }
    var studioReturns by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshKey, studioReturns) {
        items = withContext(Dispatchers.IO) { UnifiedLocalGallery.queryImportedMedia(context) }
        loaded = true
        val ids = items.mapTo(HashSet()) { it.id }
        selected.keys.filter { it !in ids }.forEach { selected.remove(it) }
    }

    val filtered = remember(items, brandFilter) {
        if (brandFilter == null) items else items.filter { it.brand == brandFilter }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterPill("${stringResource(R.string.optic_gallery_all)} (${items.size})", brandFilter == null, palette.primary) { brandFilter = null }
            FilterPill("FUJI", brandFilter == CameraBrand.FUJIFILM, OpticColors.Emerald) {
                brandFilter = if (brandFilter == CameraBrand.FUJIFILM) null else CameraBrand.FUJIFILM
            }
            FilterPill("LUMIX", brandFilter == CameraBrand.LUMIX, OpticColors.CrimsonBright) {
                brandFilter = if (brandFilter == CameraBrand.LUMIX) null else CameraBrand.LUMIX
            }
        }

        val selecting = selected.isNotEmpty()
        if (selecting) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(OpticColors.SurfaceElevated)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.optic_media_selected, selected.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = OpticColors.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                TelemetryChip(text = stringResource(R.string.optic_action_cancel), color = OpticColors.TextSecondary, onClick = { selected.clear() })
                TelemetryChip(
                    text = stringResource(R.string.optic_media_share_n, selected.size),
                    color = palette.primary,
                    accentBackground = palette.primary.copy(alpha = 0.16f),
                    onClick = { shareOriginals(context, items.filter { selected[it.id] == true }) },
                )
            }
        }

        if (!loaded) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = palette.primary, strokeWidth = 2.5.dp)
            }
        } else if (filtered.isEmpty()) {
            EmptyGalleryCard(
                message = stringResource(if (items.isEmpty()) R.string.optic_no_imports else R.string.optic_gallery_no_match),
                modifier = Modifier.weight(1f),
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(bottom = 104.dp),
                modifier = Modifier.weight(1f),
            ) {
                itemsIndexed(filtered, key = { _, item -> item.id }) { _, item ->
                    val bmp = thumbs[item.id]
                    LaunchedEffect(item.id) {
                        if (bmp != null) return@LaunchedEffect
                        val loaded = withContext(Dispatchers.IO) { loadLocalThumb(context, item) }
                        if (loaded != null) thumbs[item.id] = loaded
                    }
                    val isSelected = selected[item.id] == true
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(OpticColors.SurfaceElevated)
                            .combinedClickable(
                                onLongClick = { selected[item.id] = true },
                                onClick = {
                                    when {
                                        selecting -> if (isSelected) selected.remove(item.id) else selected[item.id] = true
                                        item.isVideo -> context.startActivity(VideoPlayerActivity.intent(context, item.uri))
                                        else -> studioAt = filtered to filtered.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                                    }
                                },
                            ),
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = item.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        item.brand?.let { brand ->
                            BadgePill(brand.shortCode, Modifier.align(Alignment.BottomStart).padding(5.dp))
                        }
                        if (item.isVideo) {
                            BadgePill("VID", Modifier.align(Alignment.TopEnd).padding(5.dp))
                        } else if (item.isRaw) {
                            BadgePill("RAW", Modifier.align(Alignment.TopEnd).padding(5.dp))
                        }
                        if (isSelected) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(palette.primary.copy(alpha = 0.22f))
                                    .border(2.dp, palette.primary, RoundedCornerShape(8.dp)),
                            )
                            Icon(OpticIcons.StarFilled, null, tint = palette.primary, modifier = Modifier.align(Alignment.TopStart).padding(5.dp).size(14.dp))
                        }
                    }
                }
            }
        }
    }

    studioAt?.let { (album, start) ->
        OpticPhotoStudio(
            items = album,
            startIndex = start,
            onDismiss = {
                studioAt = null
                studioReturns++
            },
        )
    }
}

@Composable
private fun FilterPill(
    label: String,
    active: Boolean,
    color: Color,
    onClick: () -> Unit,
) {
    TelemetryChip(
        text = label,
        color = if (active) color else OpticColors.TextSecondary,
        accentBackground = if (active) color.copy(alpha = 0.16f) else OpticColors.SurfaceElevated,
        onClick = onClick,
    )
}

@Composable
internal fun BadgeDot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(color)
            .border(1.dp, OpticColors.Void, CircleShape),
    )
}

@Composable
internal fun BadgePill(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.SemiBold),
        color = OpticColors.TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Clip,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xAA090A0D))
            .padding(horizontal = 5.dp, vertical = 2.dp),
    )
}

@Composable
private fun EmptyGalleryCard(
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 96.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(OpticColors.Surface)
            .border(0.8.dp, OpticColors.Border, RoundedCornerShape(22.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Icon(OpticIcons.Gallery, null, tint = OpticColors.TextMuted, modifier = Modifier.size(32.dp))
            Text(text = message, style = MaterialTheme.typography.titleSmall, color = OpticColors.TextSecondary)
            if (actionLabel != null && onAction != null) {
                OpticActionButton(
                    text = actionLabel,
                    onClick = onAction,
                    height = 46.dp,
                    modifier = Modifier.fillMaxWidth(0.65f),
                )
            }
        }
    }
}

private fun loadLocalThumb(context: android.content.Context, item: UnifiedLocalItem): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        context.contentResolver.loadThumbnail(item.uri, Size(256, 256), null)
    } else {
        context.contentResolver.openInputStream(item.uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inSampleSize = 4 })
        }
    }
}.getOrNull()
