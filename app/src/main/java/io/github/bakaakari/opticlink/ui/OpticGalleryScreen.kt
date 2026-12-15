package io.github.bakaakari.opticlink.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Size
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.service.BatchDownloader
import io.github.bakaakari.lumixlink.protocol.CullFlag
import io.github.bakaakari.lumixlink.protocol.MediaItem
import io.github.bakaakari.lumixlink.ui.GalleryStore
import io.github.bakaakari.lumixlink.ui.ThumbLoader
import io.github.bakaakari.opticlink.OpticCoordinator
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.ExpressiveSegmentedControl
import io.github.bakaakari.opticlink.design.components.OpticActionButton
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import io.github.bakaakari.opticlink.media.UnifiedLocalGallery
import io.github.bakaakari.opticlink.media.UnifiedLocalItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.mwgo.ffsync.CameraPhotos
import pl.mwgo.ffsync.FilmSimulationIndex
import pl.mwgo.ffsync.PhotoCulling
import pl.mwgo.ffsync.PhotoEditorActivity
import pl.mwgo.ffsync.PhotoViewerActivity
import pl.mwgo.ffsync.VideoPlayerActivity

/**
 * Unified Gallery supporting:
 * - Fujifilm Camera Card (dual-slot + Film Simulation + Pick culling + 102MP PhotoViewerActivity)
 * - Lumix Camera Card (UPnP browse + Pick/Reject + Batch Download + LumixPhotoViewerActivity)
 * - Unified Local MediaStore across all brands (opens in PhotoEditorActivity / VideoPlayerActivity)
 */
@Composable
fun OpticGalleryScreen(
    activeBrand: CameraBrand,
    fujiTick: Int,
    onImportSdCard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showCameraTab = activeBrand != CameraBrand.USB_CARD
    var sourceIndex by remember(activeBrand) { mutableIntStateOf(if (showCameraTab) 0 else 1) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showCameraTab) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExpressiveSegmentedControl(
                    options = listOf(
                        stringResource(R.string.optic_gallery_camera),
                        stringResource(R.string.optic_gallery_local),
                    ),
                    selectedIndex = sourceIndex,
                    onSelect = { sourceIndex = it },
                    modifier = Modifier.weight(1f),
                )
                TactileSurface(
                    onClick = onImportSdCard,
                    cornerRadius = 14.dp,
                    backgroundColor = OpticColors.SurfaceElevated,
                    borderColor = OpticColors.Border,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(OpticIcons.SdCard, null, tint = OpticColors.Amber, modifier = Modifier.size(18.dp))
                }
            }
        }

        if (sourceIndex == 0 && activeBrand == CameraBrand.FUJIFILM) {
            FujiCardGalleryBody(fujiTick = fujiTick, modifier = Modifier.weight(1f))
        } else if (sourceIndex == 0 && activeBrand == CameraBrand.LUMIX) {
            LumixCardGalleryBody(modifier = Modifier.weight(1f))
        } else {
            UnifiedLocalGalleryBody(refreshKey = fujiTick, onImportSdCard = onImportSdCard, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun FujiCardGalleryBody(
    fujiTick: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalBrandPalette.current
    val photos = remember(fujiTick) { CameraPhotos.photos(context) }
    val state = remember(fujiTick) { CameraPhotos.state }
    val downloading = remember(fujiTick) { CameraPhotos.downloading }
    val films = remember(fujiTick) { FilmSimulationIndex.snapshot(context) }
    val culls = remember(fujiTick) { PhotoCulling.snapshot(context) }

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

        // Action row (Full 102MP Viewer / Import New / Download Picked / Cancel)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (downloading) {
                TactileSurface(
                    onClick = { CameraPhotos.stopImport() },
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
            } else if (pickedKeys.isNotEmpty() && CameraPhotos.active) {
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

            if (photos.isNotEmpty()) {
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
                message = if (CameraPhotos.active || state is CameraPhotos.State.Busy) {
                    stringResource(R.string.optic_gallery_empty)
                } else {
                    stringResource(R.string.optic_gallery_connect_prompt)
                },
                actionLabel = if (!CameraPhotos.active) stringResource(R.string.optic_action_connect_wifi) else null,
                onAction = {
                    OpticCoordinator.prepareWifiFor(CameraBrand.FUJIFILM)
                    CameraPhotos.connect(context)
                },
                modifier = Modifier.weight(1f),
            )
        } else {
            val thumbs = remember { mutableStateMapOf<String, Bitmap>() }
            val thumbLoader = remember(context) { ThumbLoader(context) }
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(bottom = 104.dp),
                modifier = Modifier.weight(1f),
            ) {
                itemsIndexed(filtered, key = { _, p -> p.key }) { _, photo ->
                    val bmp = thumbs[photo.key]
                    LaunchedEffect(photo.key, photo.uri) {
                        if (bmp != null) return@LaunchedEffect
                        withContext(Dispatchers.IO) {
                            val loaded = loadFujiThumb(context, photo)
                            if (loaded != null) {
                                withContext(Dispatchers.Main) { thumbs[photo.key] = loaded }
                            }
                        }
                    }
                    val flag = culls[photo.key]
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(OpticColors.SurfaceElevated)
                            .clickable {
                                val localUri = photo.uri
                                if (photo.isVideo && localUri != null) {
                                    context.startActivity(VideoPlayerActivity.intent(context, localUri))
                                } else {
                                    context.startActivity(android.content.Intent(context, PhotoViewerActivity::class.java))
                                }
                            },
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = photo.filename,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        if (photo.uri != null) {
                            BadgeDot(color = OpticColors.Emerald, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
                        }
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
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalBrandPalette.current
    val scope = rememberCoroutineScope()
    val session by LumixHub.session.collectAsState()
    val dl by LumixHub.downloads.state.collectAsState()
    val downloadedIds by LumixHub.downloads.downloadedIds.collectAsState()
    val cullFlags by LumixHub.cullFlags.collectAsState()

    var items by remember { mutableStateOf<List<MediaItem>>(GalleryStore.items) }
    var loading by remember { mutableStateOf(false) }
    var filterIndex by remember { mutableIntStateOf(0) } // 0=All, 1=Picked, 2=Photo, 3=Video

    fun reload() {
        val activeSession = session ?: return
        loading = true
        scope.launch(Dispatchers.IO) {
            val loaded = runCatching {
                activeSession.ensureMode("play")
                val total = activeSession.upnp.totalCount(); if (total > 0) activeSession.upnp.newestPage(total, 0, pageSize = 120) else emptyList()
            }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) {
                items = loaded
                GalleryStore.items = loaded
                loading = false
            }
        }
    }

    LaunchedEffect(session) {
        if (session != null && items.isEmpty()) reload()
    }

    val pickedItems = remember(items, cullFlags) {
        items.filter { cullFlags[it.id] == CullFlag.PICK }
    }
    val filtered = remember(items, filterIndex, cullFlags) {
        when (filterIndex) {
            1 -> items.filter { cullFlags[it.id] == CullFlag.PICK }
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
            FilterPill("${stringResource(R.string.optic_gallery_picked)} (${pickedItems.size})", filterIndex == 1, OpticColors.Emerald) { filterIndex = 1 }
            FilterPill(stringResource(R.string.optic_gallery_photo), filterIndex == 2, palette.primary) { filterIndex = 2 }
            FilterPill(stringResource(R.string.optic_gallery_video), filterIndex == 3, OpticColors.Amber) { filterIndex = 3 }
            if (session != null) {
                TactileSurface(
                    onClick = { reload() },
                    cornerRadius = 12.dp,
                    backgroundColor = OpticColors.SurfaceElevated,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(OpticIcons.Refresh, null, tint = OpticColors.TextSecondary, modifier = Modifier.size(14.dp))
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
                    onClick = { LumixHub.cancelActiveTransfer() },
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
        } else if (pickedItems.isNotEmpty() && session != null) {
            TactileSurface(
                onClick = {
                    if (session == null) return@TactileSurface
                    val toDownload = pickedItems.filter { it.id !in downloadedIds }
                    if (toDownload.isNotEmpty()) LumixHub.downloads.enqueue(toDownload, setOf(BatchDownloader.Part.ORIGINAL))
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

        if (session == null) {
            EmptyGalleryCard(
                message = stringResource(R.string.optic_gallery_connect_prompt),
                actionLabel = stringResource(R.string.optic_action_connect_wifi),
                onAction = {
                    OpticCoordinator.prepareWifiFor(CameraBrand.LUMIX)
                    LumixHub.bleWakeConnect(pairing = LumixHub.cameras.value.isEmpty())
                },
                modifier = Modifier.weight(1f),
            )
        } else if (loading) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = palette.primary, strokeWidth = 2.5.dp)
            }
        } else if (filtered.isEmpty()) {
            EmptyGalleryCard(
                message = stringResource(R.string.optic_gallery_empty),
                actionLabel = stringResource(R.string.optic_action_refresh),
                onAction = { reload() },
                modifier = Modifier.weight(1f),
            )
        } else {
            val thumbs = remember { mutableStateMapOf<String, Bitmap>() }
            val thumbLoader = remember(context) { ThumbLoader(context) }
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(bottom = 104.dp),
                modifier = Modifier.weight(1f),
            ) {
                itemsIndexed(filtered, key = { _, item -> item.id }) { _, item ->
                    val bmp = thumbs[item.id]
                    val activeSession = session
                    LaunchedEffect(item.id, activeSession) {
                        if (bmp != null || activeSession == null) return@LaunchedEffect
                        val url = item.thumbUrl ?: item.largeUrl ?: return@LaunchedEffect
                        val loaded = withContext(Dispatchers.IO) {
                            thumbLoader.loadBitmap(url, activeSession.opener)
                        }
                        if (loaded != null) thumbs[item.id] = loaded
                    }
                    val flag = cullFlags[item.id] ?: CullFlag.NONE
                    val saved = item.id in downloadedIds
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(OpticColors.SurfaceElevated)
                            .clickable {
                                val fullIdx = items.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                                GalleryStore.items = items
                                context.startActivity(LumixPhotoViewerActivity.intent(context, fullIdx))
                            },
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        if (saved) BadgeDot(OpticColors.Emerald, Modifier.align(Alignment.TopEnd).padding(6.dp))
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
            }
        }
    }
}

@Composable
private fun UnifiedLocalGalleryBody(
    refreshKey: Int,
    onImportSdCard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalBrandPalette.current
    var items by remember { mutableStateOf<List<UnifiedLocalItem>>(emptyList()) }
    var brandFilter by remember { mutableStateOf<CameraBrand?>(null) }
    val thumbs = remember { mutableStateMapOf<Long, Bitmap>() }

    LaunchedEffect(refreshKey) {
        items = withContext(Dispatchers.IO) { UnifiedLocalGallery.queryImportedMedia(context) }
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
            FilterPill("USB-C", brandFilter == CameraBrand.USB_CARD, OpticColors.Amber) {
                brandFilter = if (brandFilter == CameraBrand.USB_CARD) null else CameraBrand.USB_CARD
            }
        }

        if (filtered.isEmpty()) {
            EmptyGalleryCard(
                message = stringResource(R.string.optic_gallery_empty),
                actionLabel = stringResource(R.string.optic_action_import_sd),
                onAction = onImportSdCard,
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
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(OpticColors.SurfaceElevated)
                            .clickable {
                                if (item.isVideo) {
                                    context.startActivity(VideoPlayerActivity.intent(context, item.uri))
                                } else {
                                    context.startActivity(PhotoEditorActivity.intent(context, item.uri))
                                }
                            },
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = item.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        BadgePill(
                            text = item.brand.shortCode,
                            modifier = Modifier.align(Alignment.BottomStart).padding(5.dp),
                        )
                        if (item.isVideo) {
                            BadgePill("VID", Modifier.align(Alignment.TopEnd).padding(5.dp))
                        }
                    }
                }
            }
        }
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
private fun BadgeDot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(color)
            .border(1.dp, OpticColors.Void, CircleShape),
    )
}

@Composable
private fun BadgePill(text: String, modifier: Modifier = Modifier) {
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
    actionLabel: String?,
    onAction: () -> Unit,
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
            if (actionLabel != null) {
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

private fun loadFujiThumb(context: android.content.Context, photo: CameraPhotos.Photo): Bitmap? = runCatching {
    val uri = photo.uri
    if (uri != null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.loadThumbnail(uri, Size(256, 256), null)
        } else {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inSampleSize = 4 })
            }
        }
    } else {
        CameraPhotos.cachedPreviewFile(context, photo.key)?.takeIf { it.exists() }?.let { file ->
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = 2 })
        }
    }
}.getOrNull()

private fun loadLocalThumb(context: android.content.Context, item: UnifiedLocalItem): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        context.contentResolver.loadThumbnail(item.uri, Size(256, 256), null)
    } else {
        context.contentResolver.openInputStream(item.uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inSampleSize = 4 })
        }
    }
}.getOrNull()
