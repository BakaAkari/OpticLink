package io.github.bakaakari.opticlink.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.design.components.OpticActionButton
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import io.github.bakaakari.opticlink.media.EditRecipe
import io.github.bakaakari.opticlink.media.FilmPreset
import io.github.bakaakari.opticlink.media.FrameGeometry
import io.github.bakaakari.opticlink.media.FrameStyle
import io.github.bakaakari.opticlink.media.LocalMediaRules
import io.github.bakaakari.opticlink.media.LocalPhotoStudio
import io.github.bakaakari.opticlink.media.UnifiedLocalItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.mwgo.ffsync.PhotoEditorActivity
import pl.mwgo.ffsync.VideoPlayerActivity
import java.util.Locale

/** Shares untouched originals (RAW stays RAW) with read grants for every Uri. */
internal fun shareOriginals(context: Context, items: List<UnifiedLocalItem>) {
    if (items.isEmpty()) return
    val uris = items.map { it.uri }
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(uris))
    }
    intent.type = LocalMediaRules.batchMime(items.map { it.name })
    intent.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.optic_media_share_title)))
}

private fun shareEdited(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType("image/jpeg")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.clipData = ClipData.newRawUri(null, uri)
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.optic_media_share_title)))
}

private fun presetLabel(p: FilmPreset): String =
    if (Locale.getDefault().language == "zh") p.zh else p.en

private fun loadPreview(context: Context, item: UnifiedLocalItem): Bitmap? =
    if (LocalMediaRules.isEditable(item.name)) {
        LocalPhotoStudio.decodeUpright(context, item.uri, LocalPhotoStudio.PREVIEW_SIDE)
    } else {
        // RAW / video: only the system thumbnail; never decoded or re-encoded as JPEG.
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(item.uri, Size(1024, 1024), null)
            } else {
                null
            }
        }.getOrNull()
    }

/** Full-screen phone viewer + light editor over local imports. Originals are read-only here. */
@Composable
fun OpticPhotoStudio(
    items: List<UnifiedLocalItem>,
    startIndex: Int,
    onDismiss: () -> Unit,
) {
    if (items.isEmpty()) return
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        StudioBody(items, startIndex.coerceIn(0, items.lastIndex), onDismiss)
    }
}

@Composable
private fun StudioBody(items: List<UnifiedLocalItem>, startIndex: Int, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val palette = LocalBrandPalette.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = startIndex, pageCount = { items.size })
    val previews = remember { mutableStateMapOf<Long, Bitmap>() }
    val failed = remember { mutableStateMapOf<Long, Boolean>() }
    var editing by remember { mutableStateOf(false) }
    var recipe by remember { mutableStateOf(EditRecipe()) }
    var busy by remember { mutableStateOf(false) }

    val original = items[pager.currentPage]
    val crops = remember { mutableStateMapOf<Long, Uri>() }
    val current = crops[original.id]?.let { original.copy(uri = it) } ?: original
    val cropLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && uri != null) {
            crops[original.id] = uri
            previews.remove(original.id)
            failed.remove(original.id)
        }
    }
    val editable = LocalMediaRules.isEditable(current.name)

    LaunchedEffect(pager.currentPage) {
        editing = false
        recipe = EditRecipe()
    }
    LaunchedEffect(pager.currentPage, current.uri) {
        listOf(pager.currentPage, pager.currentPage + 1, pager.currentPage - 1)
            .filter { it in items.indices }
            .map { items[it] }.map { item -> crops[item.id]?.let { item.copy(uri = it) } ?: item }
            .filter { it.id !in previews && it.id !in failed }
            .forEach { item ->
                launch {
                    val bmp = withContext(Dispatchers.IO) { loadPreview(context, item) }
                    if (bmp != null) previews[item.id] = bmp else failed[item.id] = true
                }
            }
        // Keep memory bounded on long swipes.
        val keep = (pager.currentPage - 2..pager.currentPage + 2).mapNotNull { items.getOrNull(it)?.id }.toSet()
        previews.keys.filter { it !in keep }.forEach { previews.remove(it) }
    }

    fun export(thenShare: Boolean) {
        if (busy || !editable) return
        busy = true
        val item = current
        val snapshot = recipe
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching { LocalPhotoStudio.saveCopy(context, item.uri, item.name, snapshot) }.getOrNull()
            }
            busy = false
            if (uri == null) {
                Toast.makeText(context, R.string.optic_media_save_failed, Toast.LENGTH_SHORT).show()
            } else if (thenShare) {
                shareEdited(context, uri)
            } else {
                Toast.makeText(context, R.string.optic_media_saved_copy, Toast.LENGTH_SHORT).show()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(OpticColors.Void)) {
        HorizontalPager(
            state = pager,
            userScrollEnabled = !editing,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = items[page]
            val bmp = previews[item.id]
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(top = 72.dp, bottom = if (editing && page == pager.currentPage) 300.dp else 120.dp)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    bmp != null -> PreviewImage(bmp, if (page == pager.currentPage) recipe else EditRecipe())
                    failed[item.id] == true -> Text(
                        stringResource(if (item.isRaw) R.string.optic_media_raw_no_preview else R.string.optic_media_preview_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = OpticColors.TextMuted,
                    )
                    else -> CircularProgressIndicator(color = palette.primary, strokeWidth = 2.dp)
                }
                if (item.isVideo) {
                    OpticActionButton(
                        text = stringResource(R.string.optic_media_play),
                        onClick = { context.startActivity(VideoPlayerActivity.intent(context, item.uri)) },
                        height = 44.dp,
                        modifier = Modifier.align(Alignment.Center).width(140.dp),
                    )
                }
            }
        }

        // Top bar
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TactileSurface(
                onClick = onDismiss,
                cornerRadius = 14.dp,
                backgroundColor = OpticColors.Glass,
                borderColor = OpticColors.BorderBright,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(OpticIcons.Back, stringResource(R.string.optic_action_back), tint = OpticColors.TextPrimary, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(current.name, style = MaterialTheme.typography.titleSmall, color = OpticColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${pager.currentPage + 1} / ${items.size}", style = MaterialTheme.typography.labelSmall, color = OpticColors.TextMuted)
            }
            if (current.isRaw) TelemetryChip(text = "RAW", color = OpticColors.Amber)
            TactileSurface(
                onClick = { shareOriginals(context, listOf(original)) },
                cornerRadius = 14.dp,
                backgroundColor = OpticColors.Glass,
                borderColor = OpticColors.BorderBright,
                modifier = Modifier.height(40.dp),
            ) {
                Text(
                    stringResource(R.string.optic_media_share_original),
                    style = MaterialTheme.typography.labelMedium,
                    color = OpticColors.TextPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }

        // Bottom panel
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(OpticColors.Void.copy(alpha = 0.94f))
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (editing && editable) {
                EditPanel(recipe = recipe, onChange = { recipe = it })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    StudioPill(stringResource(R.string.optic_media_crop)) {
                        cropLauncher.launch(PhotoEditorActivity.intent(context, current.uri).putExtra(PhotoEditorActivity.STUDIO_COPY, true))
                    }
                    StudioPill(stringResource(R.string.optic_media_reset)) { recipe = EditRecipe() }
                    StudioPill(stringResource(R.string.optic_media_share_copy), enabled = !busy) { export(thenShare = true) }
                    OpticActionButton(
                        text = stringResource(if (busy) R.string.optic_media_saving else R.string.optic_media_save_copy),
                        onClick = { export(thenShare = false) },
                        enabled = !busy && !recipe.isIdentity,
                        height = 42.dp,
                        cornerRadius = 14.dp,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Text(
                    text = when {
                        current.isRaw -> stringResource(R.string.optic_media_raw_note)
                        current.isVideo -> stringResource(R.string.optic_media_video_note)
                        else -> stringResource(R.string.optic_media_original_note)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = OpticColors.TextSecondary,
                )
                if (editable) {
                    OpticActionButton(
                        text = stringResource(R.string.optic_media_edit),
                        onClick = { editing = true },
                        height = 46.dp,
                        cornerRadius = 16.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewImage(bmp: Bitmap, recipe: EditRecipe) {
    val image = remember(bmp) { bmp.asImageBitmap() }
    val filter = remember(recipe.preset, recipe.strength, recipe.exposureEv) {
        if (recipe.preset == FilmPreset.NONE && recipe.exposureEv == 0f) null
        else ColorFilter.colorMatrix(ColorMatrix(recipe.colorMatrix()))
    }
    if (recipe.frame == FrameStyle.NONE) {
        Image(image, null, colorFilter = filter, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        return
    }
    val geo = remember(bmp) { FrameGeometry.of(bmp.width, bmp.height) }
    val bg = if (recipe.frame == FrameStyle.LIGHT) Color(0xFFF4F1EA) else Color(0xFF0B0C0E)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val ratio = geo.outWidth.toFloat() / geo.outHeight
        val w = if (maxWidth / maxHeight > ratio) maxHeight * ratio else maxWidth
        val unit = w / geo.outWidth.toFloat()
        Box(
            Modifier
                .width(w)
                .aspectRatio(ratio)
                .background(bg)
                .border(0.5.dp, OpticColors.Border)
                .padding(start = unit * geo.side.toFloat(), end = unit * geo.side.toFloat(), top = unit * geo.top.toFloat(), bottom = unit * geo.bottom.toFloat()),
        ) {
            Image(image, null, colorFilter = filter, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun EditPanel(recipe: EditRecipe, onChange: (EditRecipe) -> Unit) {
    val palette = LocalBrandPalette.current
    val sliderColors = SliderDefaults.colors(
        thumbColor = OpticColors.TextPrimary,
        activeTrackColor = palette.primary,
        inactiveTrackColor = OpticColors.Border,
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilmPreset.entries.forEach { p ->
            val active = recipe.preset == p
            TelemetryChip(
                text = presetLabel(p),
                color = if (active) palette.primary else OpticColors.TextSecondary,
                accentBackground = if (active) palette.primary.copy(alpha = 0.16f) else OpticColors.SurfaceElevated,
                onClick = { onChange(recipe.copy(preset = p, strength = if (recipe.preset == p) recipe.strength else 0.8f)) },
            )
        }
    }
    if (recipe.preset != FilmPreset.NONE) {
        LabeledSlider(stringResource(R.string.optic_media_strength), "${(recipe.strength * 100).toInt()}%") {
            Slider(recipe.strength, { onChange(recipe.copy(strength = it)) }, valueRange = 0f..1f, colors = sliderColors)
        }
    }
    LabeledSlider(stringResource(R.string.optic_media_exposure), "%+.1f EV".format(recipe.exposureEv)) {
        Slider(
            recipe.exposureEv,
            { onChange(recipe.copy(exposureEv = (it * 10).toInt() / 10f)) },
            valueRange = -2f..2f,
            colors = sliderColors,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.optic_media_frame), style = MaterialTheme.typography.labelMedium, color = OpticColors.TextSecondary, modifier = Modifier.width(56.dp))
        listOf(
            FrameStyle.NONE to R.string.optic_media_frame_none,
            FrameStyle.LIGHT to R.string.optic_media_frame_light,
            FrameStyle.DARK to R.string.optic_media_frame_dark,
        ).forEach { (style, label) ->
            val active = recipe.frame == style
            TelemetryChip(
                text = stringResource(label),
                color = if (active) palette.primary else OpticColors.TextSecondary,
                accentBackground = if (active) palette.primary.copy(alpha = 0.16f) else OpticColors.SurfaceElevated,
                onClick = { onChange(recipe.copy(frame = style)) },
            )
        }
    }
}

@Composable
private fun LabeledSlider(label: String, value: String, slider: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = OpticColors.TextSecondary, modifier = Modifier.width(56.dp))
        Box(Modifier.weight(1f)) { slider() }
        Text(
            value,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = OpticColors.TextPrimary,
            modifier = Modifier.width(64.dp).padding(start = 8.dp),
        )
    }
}

@Composable
private fun StudioPill(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = if (enabled) OpticColors.TextPrimary else OpticColors.TextMuted,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(OpticColors.SurfaceElevated)
            .border(0.8.dp, OpticColors.BorderBright, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
    )
}
