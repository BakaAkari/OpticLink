package io.github.bakaakari.opticlink.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.ensureActive
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import io.github.bakaakari.opticlink.offline.OfflineImportEngine
import io.github.bakaakari.opticlink.media.offline.BodyAlbum
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.service.BatchDownloader
import io.github.bakaakari.lumixlink.protocol.CullFlag
import io.github.bakaakari.lumixlink.protocol.MediaItem
import io.github.bakaakari.lumixlink.ui.ExposureHistogram
import io.github.bakaakari.lumixlink.ui.GalleryStore
import io.github.bakaakari.lumixlink.ui.LumixShareExport
import io.github.bakaakari.lumixlink.ui.ShareMode
import io.github.bakaakari.lumixlink.ui.ThumbLoader
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.HistogramData
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.StudioHistogram
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import io.github.bakaakari.opticlink.design.theme.OpticLinkTheme
import io.github.bakaakari.opticlink.design.theme.OpticMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

class LumixPhotoViewerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val items = GalleryStore.items
        if (items.isEmpty()) {
            finish()
            return
        }
        val startIndex = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, items.lastIndex)
        setContent {
            OpticLinkTheme(brand = CameraBrand.LUMIX) {
                LumixViewerRoot(
                    items = items,
                    startIndex = startIndex,
                    onClose = { finish() },
                )
            }
        }
    }

    companion object {
        private const val EXTRA_INDEX = "index"

        fun intent(context: Context, index: Int): Intent =
            Intent(context, LumixPhotoViewerActivity::class.java).putExtra(EXTRA_INDEX, index)
    }
}

private data class LoadedPhoto(
    val bitmap: Bitmap,
    val exif: String,
    val histogram: HistogramData,
    val rawBytes: ByteArray?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LumixViewerRoot(
    items: List<MediaItem>,
    startIndex: Int,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val palette = LocalBrandPalette.current

    val cameraId = remember { LumixHub.activeCamera?.id }
    val selectedId by LumixHub.activeCameraId.collectAsState()
    val liveSession by LumixHub.session.collectAsState()
    val openedSession = remember { liveSession }
    val session = liveSession?.takeIf { it === openedSession && selectedId == cameraId }
    LaunchedEffect(selectedId) {
        if (selectedId != cameraId) onClose()
    }
    val downloadedIds by LumixHub.downloads.downloadedIds.collectAsState()
    val cullFlags by LumixHub.cullFlags.collectAsState()

    val pagerState = rememberPagerState(initialPage = startIndex, pageCount = { items.size })
    var chromeVisible by remember { mutableStateOf(true) }
    var showDetails by remember { mutableStateOf(false) }
    var showShareSheet by remember { mutableStateOf(false) }
    var exportingShare by remember { mutableStateOf(false) }

    val loaded = remember { mutableStateMapOf<String, LoadedPhoto>() }
    val thumbLoader = remember(session) {
        ThumbLoader(context, cameraId ?: "session-${System.identityHashCode(session)}")
    }
    var retry by remember { mutableIntStateOf(0) }
    var failedId by remember { mutableStateOf<String?>(null) }

    val currentItem = items[pagerState.currentPage]
    val currentLoaded = loaded[currentItem.id]
    val flagKey = OfflineImportEngine.cullKey(cameraId, OfflineImportEngine.lumixKey(currentItem))
    val currentFlag = cullFlags[flagKey] ?: CullFlag.NONE
    val bodies by OfflineImportEngine.bodies.collectAsState()
    val liveBody by OfflineImportEngine.lumixLiveBody.collectAsState()
    val bodyKey = remember(cameraId, liveBody) { OfflineImportEngine.activeBodyKey(CameraBrand.LUMIX) }
    LaunchedEffect(bodyKey) { bodyKey?.let(OfflineImportEngine::ensureLoaded) }
    val body = bodies[bodyKey]
    val entryKey = OfflineImportEngine.lumixKey(currentItem)
    val queued = body?.queued?.contains(entryKey) == true
    val isSaved = body?.imported?.contains(entryKey) == true || (body == null && currentItem.id in downloadedIds)

    LaunchedEffect(pagerState.currentPage, session, retry) {
        val page = pagerState.currentPage
        val indices = listOf(page, page + 1, page - 1).filter { it in items.indices }
        val keep = indices.map { items[it].id }
        loaded.keys.toList().filterNot { it in keep }.forEach { loaded.remove(it) }
        failedId = null
        val opener = session?.opener ?: OfflineImportEngine.offlineOpener
        for (idx in indices) {
            val item = items[idx]
            if (loaded.containsKey(item.id)) continue
            val photo = try {
                val image = thumbLoader.preview(item, opener, allowOriginal = idx == page)
                image?.let {
                    withContext(Dispatchers.Default) {
                        val hist = ExposureHistogram.compute(it.bitmap)
                        LoadedPhoto(it.bitmap, parseExifSummary(it.bytes),
                            HistogramData(hist.red, hist.green, hist.blue, hist.luma), it.bytes)
                    }
                }
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                LumixHub.log.add("Preview error: ${e.javaClass.simpleName}")
                null
            }
            if (photo != null) loaded[item.id] = photo
            else if (idx == page) {
                failedId = item.id
                break
            }
        }
    }

    fun triggerSave(raw: Boolean) {
        if (session == null) return
        val parts = if (raw) setOf(BatchDownloader.Part.RAW) else setOf(BatchDownloader.Part.ORIGINAL)
        val ok = when {
            liveBody == null || body == null -> LumixHub.downloads.enqueue(listOf(currentItem), parts)
            raw && currentItem.originalUrl != null -> LumixHub.downloads.enqueueTasks(
                LumixHub.downloads.tasksFor(currentItem, parts),
                BatchDownloader.Destination(body.bodyKey, BodyAlbum.lumixRelativeDir(body.label)))
            else -> {
                OfflineImportEngine.enqueue(body.bodyKey, listOf(entryKey))
                true
            }
        }
        Toast.makeText(
            context,
            if (ok) R.string.optic_viewer_saving else R.string.optic_viewer_busy,
            Toast.LENGTH_SHORT,
        ).show()
    }

    fun triggerShare(mode: ShareMode) {
        val previewBytes = currentLoaded?.rawBytes
        val item = currentItem
        val activeSession = session
        showShareSheet = false
        exportingShare = true
        Toast.makeText(context, R.string.optic_share_preparing, Toast.LENGTH_SHORT).show()
        scope.launch(Dispatchers.IO) {
            val uri = runCatching {
                // Original/HD/frames start from the full-size camera JPEG; the screen preview
                // is only a fallback for framed/HD copies, never passed off as the original.
                val full = item.originalUrl?.takeIf { activeSession != null }?.let { url ->
                    runCatching {
                        val conn = activeSession!!.opener.open(URL(url)) as HttpURLConnection
                        conn.connectTimeout = 8000
                        conn.readTimeout = 60000
                        try { conn.inputStream.use { it.readBytes() } } finally { conn.disconnect() }
                    }.getOrNull()
                }
                val bytes = full ?: previewBytes.takeIf { mode != ShareMode.ORIGINAL }
                    ?: throw IllegalStateException("Original unavailable")
                LumixShareExport.export(
                    context = context,
                    jpegBytes = bytes,
                    title = item.title,
                    mode = mode,
                    fallbackModel = LumixHub.activeCamera?.name ?: "LUMIX",
                )
            }.getOrNull()
            withContext(Dispatchers.Main) {
                exportingShare = false
                if (uri != null) {
                    val intent = LumixShareExport.shareIntent(uri, item.title)
                    context.startActivity(Intent.createChooser(intent, resources.getString(R.string.optic_share_title)))
                } else {
                    Toast.makeText(context, R.string.optic_share_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OpticColors.Void),
    ) {
        LaunchedEffect(pagerState.settledPage) { chromeVisible = true }
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = items[page]
            val photo = loaded[item.id]
            ZoomablePhotoPage(
                settled = page == pagerState.settledPage,
                bitmap = photo?.bitmap ?: thumbLoader.cached(item),
                loading = session != null && failedId != item.id,
                onTap = { chromeVisible = !chromeVisible },
                onZoomChanged = { zoomed -> chromeVisible = !zoomed },
            )
        }

        if (currentLoaded == null && failedId == currentItem.id && thumbLoader.cached(currentItem) == null) {
            TextButton(onClick = { if (session == null) onClose() else retry++ },
                modifier = Modifier.align(Alignment.Center).background(OpticColors.Surface)) {
                Text(stringResource(if (session == null) R.string.optic_preview_offline else R.string.optic_media_retry))
            }
        }

        // Top overlay chrome
        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(OpticMotion.effectsFast()) + slideInVertically(OpticMotion.spatialFast()) { -it / 2 },
            exit = fadeOut(OpticMotion.effectsFast()) + slideOutVertically(OpticMotion.spatialFast()) { -it / 2 },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color(0xD907080B), Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                IconButton(onClick = onClose) {
                    Icon(OpticIcons.Back, stringResource(R.string.optic_action_back), tint = Color.White)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(currentItem.title, style = MaterialTheme.typography.titleSmall, color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val status = buildList {
                        add("${pagerState.currentPage + 1} / ${items.size}")
                        if (isSaved) add(resources.getString(R.string.optic_gallery_saved_badge))
                        if (currentFlag == CullFlag.REJECT) add(resources.getString(R.string.optic_viewer_reject))
                    }
                    Text(status.joinToString("   ·   "), style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.76f), maxLines = 1)
                }
                val more = stringResource(R.string.optic_viewer_details)
                IconButton(onClick = { showDetails = true }, modifier = Modifier.semantics { contentDescription = more }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        repeat(3) { Box(Modifier.size(4.dp).background(Color.White, CircleShape)) }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(OpticMotion.effectsFast()) + slideInVertically(OpticMotion.spatialFast()) { it / 2 },
            exit = fadeOut(OpticMotion.effectsFast()) + slideOutVertically(OpticMotion.spatialFast()) { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Box(Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000))))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 16.dp),
                contentAlignment = Alignment.Center) {
                val rawOnly = currentItem.originalUrl == null && currentItem.rawUrl != null
                val canShare = session != null && !currentItem.isVideo && !rawOnly
                Row(Modifier.widthIn(max = 356.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val picked = currentFlag == CullFlag.PICK
                    Surface(onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        LumixHub.togglePick(flagKey)
                    }, modifier = Modifier.size(52.dp), shape = CircleShape, color = OpticColors.Glass) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(if (picked) OpticIcons.StarFilled else OpticIcons.Star,
                                stringResource(if (picked) R.string.optic_viewer_unpick else R.string.optic_viewer_pick),
                                tint = if (picked) OpticColors.BrassBright else Color.White, modifier = Modifier.size(23.dp))
                        }
                    }
                    val label = when {
                        session == null && queued -> R.string.viewer_remove_pending
                        session == null -> R.string.viewer_add_pending
                        rawOnly -> R.string.optic_viewer_save_raw
                        currentItem.isVideo -> R.string.optic_viewer_save_video
                        else -> R.string.optic_viewer_save_jpg
                    }
                    val canSave = (rawOnly || currentItem.originalUrl != null) &&
                        (session != null || body?.entries?.any { it.key == entryKey } == true)
                    Surface(onClick = {
                        if (session != null) triggerSave(rawOnly)
                        else if (bodyKey != null) {
                            if (queued) OfflineImportEngine.dequeue(bodyKey, listOf(entryKey))
                            else OfflineImportEngine.enqueue(bodyKey, listOf(entryKey))
                        }
                    }, enabled = canSave,
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        shape = RoundedCornerShape(28.dp), color = if (canSave) OpticColors.TextPrimary else OpticColors.SurfaceElevated,
                        contentColor = if (canSave) OpticColors.Void else OpticColors.TextSecondary) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(OpticIcons.Download, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(label), style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                        }
                    }
                    if (canShare) {
                        val enabled = !exportingShare && currentLoaded?.rawBytes != null
                        Surface(onClick = { showShareSheet = true }, enabled = enabled, modifier = Modifier.size(52.dp),
                            shape = CircleShape, color = OpticColors.Glass) {
                            Box(contentAlignment = Alignment.Center) {
                                if (exportingShare) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                else Icon(OpticIcons.Share, stringResource(R.string.optic_viewer_share),
                                    tint = if (enabled) Color.White else OpticColors.TextMuted, modifier = Modifier.size(22.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDetails) {
        ModalBottomSheet(onDismissRequest = { showDetails = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = OpticColors.Surface) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(currentItem.title, style = MaterialTheme.typography.titleMedium, color = Color.White)
                val info = listOfNotNull(currentLoaded?.exif, formatSizeInfo(currentItem)).filter { it.isNotBlank() }
                if (info.isNotEmpty()) Text(info.joinToString("   ·   "), color = OpticColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall)
                currentLoaded?.let {
                    StudioHistogram(histogram = it.histogram, modifier = Modifier.fillMaxWidth().height(80.dp))
                }
                HorizontalDivider(color = OpticColors.BorderBright)
                if (currentItem.rawUrl != null && currentItem.originalUrl != null) {
                    ViewerOption(stringResource(R.string.optic_viewer_save_raw), OpticIcons.Download,
                        enabled = session != null) { showDetails = false; triggerSave(true) }
                }
                val rejected = currentFlag == CullFlag.REJECT
                ViewerOption(stringResource(if (rejected) R.string.optic_viewer_unreject else R.string.optic_viewer_reject),
                    if (rejected) OpticIcons.Refresh else OpticIcons.Close) {
                    LumixHub.toggleReject(flagKey)
                    showDetails = false
                }
            }
        }
    }

    if (showShareSheet) {
        ModalBottomSheet(
            onDismissRequest = { showShareSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = OpticColors.SurfaceElevated,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.optic_share_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = OpticColors.TextPrimary,
                )
                val modes = listOf(
                    Triple(ShareMode.FRAME_LIGHT, R.string.optic_share_frame_light, palette.primary),
                    Triple(ShareMode.FRAME_DARK, R.string.optic_share_frame_dark, palette.primary),
                    Triple(ShareMode.HD, R.string.optic_share_hd, OpticColors.TextPrimary),
                    Triple(ShareMode.ORIGINAL, R.string.optic_share_original, OpticColors.TextPrimary),
                )
                modes.forEach { (mode, labelRes, tint) ->
                    TactileSurface(
                        onClick = { triggerShare(mode) },
                        cornerRadius = 16.dp,
                        backgroundColor = OpticColors.Surface,
                        borderColor = if (mode == ShareMode.FRAME_LIGHT || mode == ShareMode.FRAME_DARK) {
                            palette.primary.copy(alpha = 0.4f)
                        } else {
                            OpticColors.Border
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(tint),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = stringResource(labelRes),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                                color = OpticColors.TextPrimary,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun ViewerOption(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
                         enabled: Boolean = true, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(16.dp),
        color = OpticColors.SurfaceElevated, contentColor = if (enabled) Color.White else OpticColors.TextMuted) {
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, Modifier.size(20.dp))
            Text(label, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun ZoomablePhotoPage(
    settled: Boolean,
    bitmap: Bitmap?,
    loading: Boolean,
    onTap: () -> Unit,
    onZoomChanged: (Boolean) -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    fun bounds(zoom: Float) = PhotoPan.fit(viewport.width, viewport.height,
        bitmap?.width ?: 0, bitmap?.height ?: 0, zoom)
    fun clamp(point: Offset, zoom: Float): Offset {
        val limit = bounds(zoom)
        return Offset(point.x.coerceIn(-limit.x, limit.x), point.y.coerceIn(-limit.y, limit.y))
    }
    LaunchedEffect(settled, viewport, bitmap) {
        if (!settled) scale = 1f
        offset = clamp(offset, scale)
    }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextScale = (scale * zoomChange).coerceIn(1f, 5f)
        if ((nextScale > 1.01f) != (scale > 1.01f)) onZoomChanged(nextScale > 1.01f)
        scale = nextScale
        offset = clamp(offset + panChange, nextScale)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { viewport = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = {
                        if (scale > 1.01f) {
                            onZoomChanged(false)
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            onZoomChanged(true)
                            scale = 2.6f
                        }
                    },
                )
            }
            .transformable(state = transformState, lockRotationOnZoomPan = true,
                canPan = { delta -> bounds(scale).consumes(offset.x, offset.y, delta.x, delta.y) }),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        } else if (loading) {
            CircularProgressIndicator(
                color = LocalBrandPalette.current.primary,
                strokeWidth = 2.5.dp,
            )
        }
    }
}

private fun parseExifSummary(bytes: ByteArray): String = runCatching {
    val exif = ExifInterface(ByteArrayInputStream(bytes))
    val parts = mutableListOf<String>()
    exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)?.toIntOrNull()?.let { parts += "${it}mm" }
    exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0.0 }?.let { parts += "f/%.1f".format(it) }
    exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0.0 }?.let { sec ->
        parts += if (sec < 1.0) "1/${(1.0 / sec).toInt()}s" else "%.1fs".format(sec)
    }
    exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { parts += "ISO $it" }
    parts.joinToString("  ·  ")
}.getOrDefault("")

private fun formatSizeInfo(item: MediaItem): String {
    val bytes = item.originalSize.takeIf { it > 0L } ?: return ""
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) "%.1f MB".format(mb) else "${bytes / 1024} KB"
}
