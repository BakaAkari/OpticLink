package io.github.bakaakari.opticlink.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.unit.sp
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
import io.github.bakaakari.opticlink.design.components.OpticActionButton
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.StudioHistogram
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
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

    val session by LumixHub.session.collectAsState()
    val downloadedIds by LumixHub.downloads.downloadedIds.collectAsState()
    val cullFlags by LumixHub.cullFlags.collectAsState()

    val pagerState = rememberPagerState(initialPage = startIndex, pageCount = { items.size })
    var chromeVisible by remember { mutableStateOf(true) }
    var showHistogram by remember { mutableStateOf(true) }
    var showShareSheet by remember { mutableStateOf(false) }
    var exportingShare by remember { mutableStateOf(false) }

    val loaded = remember { mutableStateMapOf<String, LoadedPhoto>() }
    val thumbLoader = remember(context) { ThumbLoader(context) }
    val errors = remember { mutableStateMapOf<String, String>() }

    val currentItem = items[pagerState.currentPage]
    val currentLoaded = loaded[currentItem.id]
    val currentFlag = cullFlags[currentItem.id] ?: CullFlag.NONE
    val isSaved = currentItem.id in downloadedIds

    LaunchedEffect(pagerState.currentPage, session) {
        val activeSession = session ?: return@LaunchedEffect
        val indices = listOf(pagerState.currentPage, pagerState.currentPage - 1, pagerState.currentPage + 1)
            .filter { it in items.indices }
        for (idx in indices) {
            val item = items[idx]
            if (loaded.containsKey(item.id)) continue
            launch(Dispatchers.IO) {
                val url = item.largeUrl ?: item.thumbUrl ?: item.originalUrl ?: return@launch
                try {
                    val conn = activeSession.opener.open(URL(url)) as HttpURLConnection
                    conn.connectTimeout = 8000
                    conn.readTimeout = 20000
                    val bytes = try {
                        conn.inputStream.use { it.readBytes() }
                    } finally {
                        conn.disconnect()
                    }
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: thumbLoader.loadBitmap(url, activeSession.opener)
                        ?: throw IllegalStateException("Decode failed")
                    val exifSummary = parseExifSummary(bytes)
                    val hist = ExposureHistogram.compute(bmp)
                    val data = HistogramData(hist.red, hist.green, hist.blue, hist.luma)
                    withContext(Dispatchers.Main) {
                        loaded[item.id] = LoadedPhoto(bmp, exifSummary, data, bytes)
                        errors.remove(item.id)
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        errors[item.id] = e.message ?: "Error"
                    }
                }
            }
        }
    }

    fun triggerSave(raw: Boolean) {
        if (session == null) return
        val parts = if (raw) setOf(BatchDownloader.Part.RAW) else setOf(BatchDownloader.Part.ORIGINAL)
        val ok = LumixHub.downloads.enqueue(listOf(currentItem), parts)
        Toast.makeText(
            context,
            if (ok) R.string.optic_viewer_saving else R.string.optic_viewer_busy,
            Toast.LENGTH_SHORT,
        ).show()
    }

    fun triggerShare(mode: ShareMode) {
        val bytes = currentLoaded?.rawBytes ?: return
        showShareSheet = false
        exportingShare = true
        Toast.makeText(context, R.string.optic_share_preparing, Toast.LENGTH_SHORT).show()
        scope.launch(Dispatchers.IO) {
            val uri = runCatching {
                LumixShareExport.export(
                    context = context,
                    jpegBytes = bytes,
                    title = currentItem.title,
                    mode = mode,
                    fallbackModel = LumixHub.activeCamera?.name ?: "LUMIX",
                )
            }.getOrNull()
            withContext(Dispatchers.Main) {
                exportingShare = false
                if (uri != null) {
                    val intent = LumixShareExport.shareIntent(uri, currentItem.title)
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
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = items[page]
            val photo = loaded[item.id]
            ZoomablePhotoPage(
                bitmap = photo?.bitmap,
                onTap = { chromeVisible = !chromeVisible },
            )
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
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TactileSurface(
                    onClick = onClose,
                    cornerRadius = 14.dp,
                    backgroundColor = OpticColors.Glass,
                    borderColor = OpticColors.BorderBright,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(OpticIcons.Back, stringResource(R.string.optic_action_back), tint = OpticColors.TextPrimary, modifier = Modifier.size(18.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentItem.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = OpticColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${pagerState.currentPage + 1} / ${items.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = OpticColors.TextMuted,
                    )
                }
                if (isSaved) {
                    TelemetryChip(text = stringResource(R.string.optic_gallery_saved_badge), color = OpticColors.Emerald)
                }
                TelemetryChip(
                    text = stringResource(R.string.optic_live_hist),
                    color = if (showHistogram) palette.primary else OpticColors.TextSecondary,
                    onClick = { showHistogram = !showHistogram },
                )
            }
        }

        // Bottom overlay controls
        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(OpticMotion.effectsFast()) + slideInVertically(OpticMotion.spatialFast()) { it / 2 },
            exit = fadeOut(OpticMotion.effectsFast()) + slideOutVertically(OpticMotion.spatialFast()) { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE807080B))))
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (showHistogram && currentLoaded != null) {
                    StudioHistogram(
                        histogram = currentLoaded.histogram,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp),
                    )
                }

                val metaLine = when {
                    errors[currentItem.id] != null -> errors[currentItem.id].orEmpty()
                    currentLoaded != null && currentLoaded.exif.isNotBlank() -> currentLoaded.exif
                    else -> formatSizeInfo(currentItem)
                }
                if (metaLine.isNotBlank()) {
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.labelMedium,
                        color = OpticColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Pick button
                    TactileSurface(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            LumixHub.togglePick(currentItem.id)
                        },
                        cornerRadius = 16.dp,
                        backgroundColor = if (currentFlag == CullFlag.PICK) OpticColors.Emerald.copy(alpha = 0.22f) else OpticColors.SurfaceElevated,
                        borderColor = if (currentFlag == CullFlag.PICK) OpticColors.Emerald else OpticColors.BorderBright,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (currentFlag == CullFlag.PICK) OpticIcons.StarFilled else OpticIcons.Star,
                            contentDescription = stringResource(R.string.optic_viewer_pick),
                            tint = if (currentFlag == CullFlag.PICK) OpticColors.Emerald else OpticColors.TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    // Reject button
                    TactileSurface(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            LumixHub.toggleReject(currentItem.id)
                        },
                        cornerRadius = 16.dp,
                        backgroundColor = if (currentFlag == CullFlag.REJECT) OpticColors.Crimson.copy(alpha = 0.24f) else OpticColors.SurfaceElevated,
                        borderColor = if (currentFlag == CullFlag.REJECT) OpticColors.CrimsonBright else OpticColors.BorderBright,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = OpticIcons.Close,
                            contentDescription = stringResource(R.string.optic_viewer_reject),
                            tint = if (currentFlag == CullFlag.REJECT) OpticColors.CrimsonBright else OpticColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    // Share Frame button (for photos)
                    if (!currentItem.isVideo && currentLoaded?.rawBytes != null) {
                        TactileSurface(
                            onClick = { showShareSheet = true },
                            enabled = !exportingShare,
                            cornerRadius = 16.dp,
                            backgroundColor = OpticColors.SurfaceElevated,
                            borderColor = OpticColors.BorderBright,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = OpticIcons.Share,
                                contentDescription = stringResource(R.string.optic_viewer_share),
                                tint = OpticColors.TextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    // Primary Save JPG / Video button
                    OpticActionButton(
                        text = stringResource(if (currentItem.isVideo) R.string.optic_viewer_save_video else R.string.optic_viewer_save_jpg),
                        onClick = { triggerSave(raw = false) },
                        enabled = session != null,
                        height = 48.dp,
                        cornerRadius = 16.dp,
                        modifier = Modifier.weight(1f),
                    )

                    if (currentItem.rawUrl != null) {
                        TactileSurface(
                            onClick = { triggerSave(raw = true) },
                            enabled = session != null,
                            cornerRadius = 16.dp,
                            backgroundColor = OpticColors.SurfaceElevated,
                            borderColor = OpticColors.BorderBright,
                            modifier = Modifier.height(48.dp),
                        ) {
                            Text(
                                text = "RAW",
                                style = MaterialTheme.typography.labelLarge,
                                color = OpticColors.Amber,
                                modifier = Modifier.padding(horizontal = 14.dp),
                            )
                        }
                    }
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
private fun ZoomablePhotoPage(
    bitmap: Bitmap?,
    onTap: () -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextScale = (scale * zoomChange).coerceIn(1f, 5f)
        scale = nextScale
        offset = if (nextScale > 1.01f) offset + panChange else Offset.Zero
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = {
                        if (scale > 1.2f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.6f
                        }
                    },
                )
            }
            .transformable(state = transformState, lockRotationOnZoomPan = true),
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
        } else {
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
