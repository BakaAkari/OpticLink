package io.github.bakaakari.opticlink.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import io.github.bakaakari.lumixlink.ui.GalleryStore
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.ui.ThumbLoader
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import io.github.bakaakari.opticlink.media.offline.UnsafeReason
import io.github.bakaakari.opticlink.offline.OfflineBodyUi
import io.github.bakaakari.opticlink.offline.OfflineImportEngine
import io.github.bakaakari.opticlink.offline.OfflinePhase

/** One-line status of a body's offline catalogue and import queue, with its controls. */
@Composable
internal fun OfflineImportStrip(
    body: OfflineBodyUi?,
    unsafe: UnsafeReason?,
    autoImport: Boolean,
    modifier: Modifier = Modifier,
) {
    if (body == null && unsafe == null) return
    val palette = LocalBrandPalette.current
    val queued = body?.queued?.size ?: 0
    val status = when {
        unsafe != null -> stringResource(R.string.optic_offline_unsafe)
        body == null -> ""
        body.phase == OfflinePhase.LISTING -> stringResource(R.string.optic_offline_listing)
        body.phase == OfflinePhase.IMPORTING && body.total > 0 ->
            stringResource(R.string.optic_offline_importing, body.done.coerceAtMost(body.total), body.total)
        body.phase == OfflinePhase.OFFLINE -> stringResource(R.string.optic_offline_snapshot, body.entries.size, queued)
        body.paused -> stringResource(R.string.optic_offline_paused, queued)
        else -> stringResource(R.string.optic_offline_idle, queued)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(OpticColors.SurfaceElevated)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            status,
            style = MaterialTheme.typography.labelMedium,
            color = if (unsafe != null) OpticColors.Amber else OpticColors.TextPrimary,
        )
        if (body != null) {
            val warning = when {
                body.saveFailed -> stringResource(R.string.optic_queue_save_error)
                body.waiting.isNotEmpty() -> stringResource(R.string.optic_queue_waiting, body.waiting.size)
                body.restored -> stringResource(R.string.optic_queue_restored)
                else -> null
            }
            if (warning != null) Text(warning, style = MaterialTheme.typography.labelSmall, color = OpticColors.Amber)
        }
        if (autoImport && body != null && !body.baselineReady && unsafe == null) {
            Text(stringResource(R.string.optic_offline_baseline_pending), style = MaterialTheme.typography.labelSmall, color = OpticColors.TextSecondary)
        }
        if (body == null) return@Column
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TelemetryChip(
                text = stringResource(R.string.optic_offline_auto),
                color = if (autoImport) OpticColors.Emerald else OpticColors.TextSecondary,
                accentBackground = if (autoImport) OpticColors.Emerald.copy(alpha = 0.16f) else OpticColors.Surface,
                onClick = { OfflineImportEngine.setAutoImport(!autoImport) },
            )
            val online = body.phase != OfflinePhase.OFFLINE
            if (body.phase == OfflinePhase.IMPORTING) {
                TelemetryChip(
                    text = stringResource(R.string.optic_action_cancel),
                    color = OpticColors.CrimsonBright,
                    accentBackground = OpticColors.Crimson.copy(alpha = 0.2f),
                    onClick = { OfflineImportEngine.cancelActive(body.bodyKey) },
                )
            } else if (online && queued > 0 && (body.paused || body.parked.isNotEmpty())) {
                TelemetryChip(
                    text = stringResource(R.string.optic_offline_import_now),
                    color = palette.primary,
                    accentBackground = palette.primary.copy(alpha = 0.16f),
                    onClick = {
                        if (body.parked.isNotEmpty()) OfflineImportEngine.enqueue(body.bodyKey, body.parked.toList())
                        OfflineImportEngine.importNow(body.bodyKey)
                    },
                )
            }
            if (body.parked.isNotEmpty()) {
                TelemetryChip(text = stringResource(R.string.optic_offline_parked, body.parked.size), color = OpticColors.Amber, onClick = {})
            }
            if (queued > 0 && body.phase != OfflinePhase.IMPORTING) {
                TelemetryChip(
                    text = stringResource(R.string.optic_offline_clear_queue),
                    color = OpticColors.TextSecondary,
                    onClick = { OfflineImportEngine.clearQueue(body.bodyKey) },
                )
            }
        }
    }
}

/** Shown while tiles are selected: queue or unqueue them for this body. */
@Composable
internal fun OfflineSelectionBar(
    bodyKey: String,
    selected: SnapshotStateMap<String, Boolean>,
    modifier: Modifier = Modifier,
) {
    if (selected.isEmpty()) return
    val palette = LocalBrandPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(OpticColors.SurfaceElevated)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.optic_media_selected, selected.size), style = MaterialTheme.typography.labelLarge, color = OpticColors.TextPrimary)
        TelemetryChip(text = stringResource(R.string.optic_action_cancel), color = OpticColors.TextSecondary, onClick = { selected.clear() })
        TelemetryChip(
            text = stringResource(R.string.optic_offline_unqueue),
            color = OpticColors.TextSecondary,
            onClick = {
                val keys = selected.keys.toList()
                OfflineImportEngine.dequeue(bodyKey, keys) { keys.forEach { selected.remove(it) } }
            },
        )
        TelemetryChip(
            text = stringResource(R.string.optic_offline_queue_n, selected.size),
            color = palette.primary,
            accentBackground = palette.primary.copy(alpha = 0.16f),
            onClick = {
                val keys = selected.keys.toList()
                OfflineImportEngine.enqueue(bodyKey, keys) { keys.forEach { selected.remove(it) } }
            },
        )
    }
}

/** Badges a tile with the body's queue / import state and the selection ring. */
@Composable
internal fun BoxScope.OfflineTileOverlay(queued: Boolean, imported: Boolean, selected: Boolean) {
    val palette = LocalBrandPalette.current
    if (imported) BadgeDot(OpticColors.Emerald, Modifier.align(Alignment.TopEnd).padding(6.dp))
    else if (queued) BadgePill(stringResource(R.string.optic_offline_queued_badge), Modifier.align(Alignment.TopEnd).padding(5.dp))
    if (selected) {
        Box(
            Modifier
                .fillMaxSize()
                .background(palette.primary.copy(alpha = 0.22f))
                .border(2.dp, palette.primary, RoundedCornerShape(8.dp)),
        )
    }
}

/**
 * Lumix card directory from the last sync, browsable with no link. Thumbnails come only from the
 * disk cache filled while online; tapping toggles the pick for import (the viewer needs the link).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LumixOfflineGrid(
    body: OfflineBodyUi,
    selected: SnapshotStateMap<String, Boolean>,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val loader = remember(body.bodyKey) { ThumbLoader(context, LumixHub.activeCamera?.id ?: body.bodyKey) }
    val queued = remember(body.queued) { body.queued.toHashSet() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (selected.isEmpty()) {
            Text(stringResource(R.string.optic_offline_hint), style = MaterialTheme.typography.labelSmall, color = OpticColors.TextMuted)
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(bottom = 104.dp),
            modifier = Modifier.weight(1f),
        ) {
            items(body.entries, key = { it.key }) { entry ->
                val item = remember(entry) { OfflineImportEngine.lumixItem(entry) }
                var bmp by remember(entry.key, loader) { mutableStateOf(item?.let(loader::cached)) }
                LaunchedEffect(entry.key, loader) {
                    if (bmp == null && item != null) bmp = loader.tile(item, OfflineImportEngine.offlineOpener)
                }
                val isSelected = selected[entry.key] == true
                val toggle = { if (isSelected) selected.remove(entry.key) else selected[entry.key] = true }
                Box(
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(OpticColors.SurfaceElevated)
                        .combinedClickable(onLongClick = { toggle() }, onClick = {
                            if (selected.isNotEmpty() || item == null) toggle()
                            else {
                                val pages = body.entries.mapNotNull(OfflineImportEngine::lumixItem)
                                GalleryStore.items = pages
                                context.startActivity(LumixPhotoViewerActivity.intent(context, pages.indexOf(item)))
                            }
                        }),
                ) {
                    bmp?.let {
                        Image(it.asImageBitmap(), entry.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } ?: Text(
                        entry.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = OpticColors.TextMuted,
                        modifier = Modifier.align(Alignment.Center).padding(4.dp),
                    )
                    if (entry.isVideo) BadgePill("MP4", Modifier.align(Alignment.BottomStart).padding(5.dp))
                    else if (entry.isRaw) BadgePill("RW2", Modifier.align(Alignment.BottomEnd).padding(5.dp))
                    OfflineTileOverlay(queued = entry.key in queued, imported = entry.key in body.imported, selected = isSelected)
                    if (isSelected) {
                        Icon(OpticIcons.StarFilled, null, tint = Color.White, modifier = Modifier.align(Alignment.TopStart).padding(5.dp).size(14.dp))
                    }
                }
            }
        }
    }
}
