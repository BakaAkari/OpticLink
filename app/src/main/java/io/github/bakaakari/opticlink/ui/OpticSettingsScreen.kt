package io.github.bakaakari.opticlink.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.service.ExifGeoBackfill
import io.github.bakaakari.lumixlink.service.LumixBackgroundService
import io.github.bakaakari.opticlink.BuildConfig
import io.github.bakaakari.opticlink.OpticCoordinator
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.CleanToggleRow
import io.github.bakaakari.opticlink.design.components.ExpressiveSegmentedControl
import io.github.bakaakari.opticlink.design.components.InlinePagerControl
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.mwgo.ffsync.CameraTransfer
import pl.mwgo.ffsync.FujifilmCamera
import pl.mwgo.ffsync.NearbyDiscovery
import pl.mwgo.ffsync.PhotoCachePolicy
import pl.mwgo.ffsync.Prefs as FujiPrefs
import pl.mwgo.ffsync.TrashActivity
import pl.mwgo.ffsync.ui.SettingsController

/**
 * Paginated 3-page Studio Settings (STRICT ZERO VERTICAL SCROLL):
 * - Page 0: Multi-Brand Devices & BLE Discovery / Pairing
 * - Page 1: Brand Transfer Preferences & Offline GPS Track / EXIF Backfill / GPX Export
 * - Page 2: Unified 256 MB LRU Cache Gauge, Permissions, Trash, Diagnostics & Version
 */
@Composable
fun OpticSettingsScreen(
    activeBrand: CameraBrand,
    fujiTick: Int,
    fujiController: SettingsController,
    onSelectBrand: (CameraBrand) -> Unit,
    onRunWithBle: (() -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pageIndex by remember { mutableIntStateOf(0) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ExpressiveSegmentedControl(
            options = listOf(
                stringResource(R.string.optic_set_page_devices),
                stringResource(R.string.optic_set_page_transfer),
                stringResource(R.string.optic_set_page_system),
            ),
            selectedIndex = pageIndex,
            onSelect = { pageIndex = it },
        )

        when (pageIndex) {
            0 -> DevicesPage(
                activeBrand = activeBrand,
                fujiController = fujiController,
                onSelectBrand = onSelectBrand,
                onRunWithBle = onRunWithBle,
                modifier = Modifier.weight(1f),
            )
            1 -> TransferAndGpsPage(
                activeBrand = activeBrand,
                fujiTick = fujiTick,
                fujiController = fujiController,
                modifier = Modifier.weight(1f),
            )
            else -> SystemPage(
                fujiController = fujiController,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DevicesPage(
    activeBrand: CameraBrand,
    fujiController: SettingsController,
    onSelectBrand: (CameraBrand) -> Unit,
    onRunWithBle: (() -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val fujiState = fujiController.state
    val fujiPrefs = remember { FujiPrefs(context) }
    val lumixCameras by LumixHub.cameras.collectAsState()
    val lumixActiveId by LumixHub.activeCameraId.collectAsState()
    val nearbyLumix by LumixHub.ble.nearby.collectAsState()
    val scanningLumix by LumixHub.ble.scanningNearby.collectAsState()

    var brandTab by remember(activeBrand) {
        mutableIntStateOf(if (activeBrand == CameraBrand.LUMIX) 1 else 0)
    }
    var listPage by remember(brandTab) { mutableIntStateOf(0) }
    var wasScanningLumix by remember { mutableStateOf(false) }

    LaunchedEffect(scanningLumix) {
        if (scanningLumix) {
            wasScanningLumix = true
        } else if (wasScanningLumix) {
            wasScanningLumix = false
            if (nearbyLumix.isEmpty()) {
                Toast.makeText(context, R.string.optic_lumix_not_found, Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ExpressiveSegmentedControl(
                options = listOf(
                    stringResource(R.string.optic_brand_fuji),
                    stringResource(R.string.optic_brand_lumix),
                ),
                selectedIndex = brandTab,
                onSelect = {
                    brandTab = it
                    listPage = 0
                },
                modifier = Modifier.weight(1f),
            )
            TactileSurface(
                onClick = {
                    if (brandTab == 0) {
                        fujiController.toggleNearbyScan()
                    } else {
                        if (scanningLumix) {
                            wasScanningLumix = false
                            LumixHub.ble.stopNearbyScan()
                        } else {
                            onRunWithBle { LumixHub.ble.startNearbyScan() }
                        }
                    }
                },
                cornerRadius = 14.dp,
                backgroundColor = OpticColors.SurfaceElevated,
                borderColor = LocalBrandPalette.current.primary.copy(alpha = 0.45f),
                modifier = Modifier.height(40.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(OpticIcons.Bluetooth, null, tint = LocalBrandPalette.current.primary, modifier = Modifier.size(15.dp))
                    val scanning = if (brandTab == 0) fujiState.scanningNearby else scanningLumix
                    Text(
                        text = stringResource(if (scanning) R.string.optic_state_connecting else R.string.optic_action_pair_new),
                        style = MaterialTheme.typography.labelMedium,
                        color = OpticColors.TextPrimary,
                    )
                }
            }
        }

        if (brandTab == 0) {
            val paired = fujiState.pairedDevices
            val visibleNearby = NearbyDiscovery.visible(fujiState.nearbyDevices, fujiState.showAllNearby)
            val rows = buildList<@Composable () -> Unit> {
                paired.forEach { dev ->
                    val name = FujifilmCamera.name(dev) ?: dev.address
                    val active = activeBrand == CameraBrand.FUJIFILM && fujiPrefs.cameraAddress == dev.address
                    add {
                        DeviceRow(
                            title = name,
                            badge = if (active) stringResource(R.string.optic_garage_active) else "FUJI",
                            accent = OpticColors.Emerald,
                            active = active,
                            onClick = {
                                fujiController.selectCamera(dev)
                                onSelectBrand(CameraBrand.FUJIFILM)
                            },
                        )
                    }
                }
                visibleNearby.forEach { found ->
                    add {
                        DeviceRow(
                            title = found.name ?: found.address,
                            badge = NearbyDiscovery.formatRssi(found.rssi),
                            accent = OpticColors.Brass,
                            active = false,
                            onClick = { fujiController.pairNearby(found) },
                        )
                    }
                }
            }
            PaginatedRows(
                rows = rows,
                page = listPage,
                pageSize = 4,
                emptyText = stringResource(R.string.optic_garage_empty_fuji),
                onPageChange = { listPage = it },
                modifier = Modifier.weight(1f),
            )
        } else {
            val rows = buildList<@Composable () -> Unit> {
                lumixCameras.forEach { cam ->
                    val active = activeBrand == CameraBrand.LUMIX && cam.id == lumixActiveId
                    add {
                        DeviceRow(
                            title = cam.name.ifBlank { "LUMIX" },
                            badge = if (active) stringResource(R.string.optic_garage_active) else "LUMIX",
                            accent = OpticColors.CrimsonBright,
                            active = active,
                            onClick = {
                                LumixHub.selectCamera(cam.id)
                                onSelectBrand(CameraBrand.LUMIX)
                            },
                            onLongClick = { LumixHub.forgetCamera(cam.id) },
                        )
                    }
                }
                nearbyLumix.forEach { hit ->
                    if (lumixCameras.none { it.id == hit.id }) {
                        add {
                            DeviceRow(
                                title = hit.name,
                                badge = "${hit.rssi} dBm",
                                accent = OpticColors.Amber,
                                active = false,
                                onClick = {
                                    wasScanningLumix = false
                                    LumixHub.ble.stopNearbyScan()
                                    onRunWithBle {
                                        OpticCoordinator.prepareWifiFor(CameraBrand.LUMIX)
                                        LumixHub.bleWakeConnect(pairing = true, targetSerial = hit.serial, targetName = hit.name)
                                        onSelectBrand(CameraBrand.LUMIX)
                                    }
                                },
                            )
                        }
                    }
                }
            }
            PaginatedRows(
                rows = rows,
                page = listPage,
                pageSize = 4,
                emptyText = stringResource(R.string.optic_garage_empty_lumix),
                onPageChange = { listPage = it },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TransferAndGpsPage(
    activeBrand: CameraBrand,
    fujiTick: Int,
    fujiController: SettingsController,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val palette = LocalBrandPalette.current
    val fujiPrefs = remember(fujiTick) { FujiPrefs(context) }
    val fujiState = fujiController.state

    val lumixAutoSwitch by LumixHub.autoSwitchCamera.collectAsState()
    val lumixOfflineTrack by LumixHub.offlineGpsTrack.collectAsState()
    var lumixBg by remember { mutableStateOf(LumixHub.prefs.backgroundSync) }
    val lumixTrackCount by LumixHub.gpsTrack.pointCount.collectAsState()
    var backfillingLumix by remember { mutableStateOf(false) }

    val totalTrackPts = fujiState.trackPointCount + lumixTrackCount

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (activeBrand == CameraBrand.FUJIFILM) {
            CleanToggleRow(
                title = stringResource(R.string.optic_set_raw),
                checked = fujiPrefs.cameraRaw,
                onCheckedChange = { fujiController.setRaw(it) },
                badge = if (fujiPrefs.cameraRaw) "RAF" else "JPG",
            )
            CleanToggleRow(
                title = stringResource(R.string.optic_set_geotag),
                checked = fujiPrefs.cameraGeoEnabled,
                onCheckedChange = { fujiController.setGeoEnabled(it) },
            )
            CleanToggleRow(
                title = stringResource(R.string.optic_set_auto_switch),
                checked = fujiPrefs.autoSwitchCamera,
                onCheckedChange = { fujiController.setAutoSwitch(it) },
            )
        } else if (activeBrand == CameraBrand.LUMIX) {
            CleanToggleRow(
                title = stringResource(R.string.optic_set_bg_service),
                checked = lumixBg,
                onCheckedChange = { on ->
                    lumixBg = on
                    LumixHub.prefs.backgroundSync = on
                    if (on) LumixBackgroundService.start(context) else LumixBackgroundService.stop(context)
                },
            )
            CleanToggleRow(
                title = stringResource(R.string.optic_set_auto_switch),
                checked = lumixAutoSwitch,
                onCheckedChange = { LumixHub.setAutoSwitch(it) },
            )
        }

        // Unified Offline GPS Track toggle & actions (writes both tracks cleanly)
        val offlineOn = fujiPrefs.offlineTrackEnabled || lumixOfflineTrack
        CleanToggleRow(
            title = stringResource(R.string.optic_set_offline_track),
            checked = offlineOn,
            onCheckedChange = { enabled ->
                fujiController.setOfflineTrack(enabled)
                LumixHub.setOfflineGpsTrack(enabled)
            },
            badge = stringResource(R.string.optic_set_track_points, totalTrackPts),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TactileSurface(
                onClick = {
                    if (fujiState.trackPointCount > 0) {
                        fujiController.backfillLocalGps()
                    } else if (!backfillingLumix) {
                        backfillingLumix = true
                        scope.launch(Dispatchers.IO) {
                            val (tagged, _) = ExifGeoBackfill.backfillAlbum(context, LumixHub.gpsTrack)
                            withContext(Dispatchers.Main) {
                                backfillingLumix = false
                                Toast.makeText(
                                    context,
                                    resources.getString(R.string.optic_set_backfill_done, tagged),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    }
                },
                enabled = !fujiState.backfillingGps && !backfillingLumix,
                cornerRadius = 16.dp,
                backgroundColor = OpticColors.SurfaceElevated,
                borderColor = palette.primary.copy(alpha = 0.4f),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text(
                    text = stringResource(R.string.optic_action_backfill_gps),
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.primary,
                )
            }

            TactileSurface(
                onClick = {
                    if (fujiState.trackPointCount > 0) {
                        fujiController.exportGpxTrack()
                    } else {
                        val uri = LumixHub.gpsTrack.exportGpx(context)
                        if (uri != null) {
                            val share = Intent(Intent.ACTION_SEND)
                                .setType("application/gpx+xml")
                                .putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            context.startActivity(Intent.createChooser(share, resources.getString(R.string.optic_action_export_gpx)))
                        } else {
                            Toast.makeText(context, R.string.optic_set_gpx_empty, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                cornerRadius = 16.dp,
                backgroundColor = OpticColors.SurfaceElevated,
                borderColor = OpticColors.Border,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text(
                    text = stringResource(R.string.optic_action_export_gpx),
                    style = MaterialTheme.typography.labelLarge,
                    color = OpticColors.TextPrimary,
                )
            }
        }
    }
}

@Composable
private fun SystemPage(
    fujiController: SettingsController,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalBrandPalette.current
    val fujiState = fujiController.state
    var lumixCacheBytes by remember { mutableLongStateOf(0L) }

    LaunchedEffect(fujiState.clearingCache) {
        lumixCacheBytes = withContext(Dispatchers.IO) { LumixHub.cacheSizeBytes() }
    }

    val totalBytes = (fujiState.cacheStats?.totalBytes ?: 0L).coerceAtLeast(lumixCacheBytes)
    val maxBytes = PhotoCachePolicy.MAX_IMAGE_CACHE_BYTES
    val ratio = (totalBytes.toFloat() / maxBytes.toFloat()).coerceIn(0f, 1f)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Unified 256MB LRU Cache Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(OpticColors.SurfaceElevated)
                .border(0.8.dp, OpticColors.Border, RoundedCornerShape(18.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.optic_set_cache),
                    style = MaterialTheme.typography.titleSmall,
                    color = OpticColors.TextPrimary,
                )
                TelemetryChip(
                    text = "${CameraTransfer.formatBytes(totalBytes)} / 256 MB",
                    color = palette.primary,
                )
            }
            LinearProgressIndicator(
                progress = { ratio },
                color = palette.primary,
                trackColor = OpticColors.Border,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TactileSurface(
                    onClick = {
                        fujiController.clearImageCache()
                        LumixHub.clearCaches()
                        lumixCacheBytes = 0L
                        Toast.makeText(context, R.string.optic_set_cache_cleared, Toast.LENGTH_SHORT).show()
                    },
                    enabled = !fujiState.clearingCache,
                    cornerRadius = 12.dp,
                    backgroundColor = OpticColors.Surface,
                    borderColor = OpticColors.BorderBright,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                ) {
                    Text(stringResource(R.string.optic_action_clear), style = MaterialTheme.typography.labelLarge, color = OpticColors.TextPrimary)
                }
                TactileSurface(
                    onClick = { context.startActivity(Intent(context, TrashActivity::class.java)) },
                    cornerRadius = 12.dp,
                    backgroundColor = OpticColors.Surface,
                    borderColor = OpticColors.Border,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                ) {
                    Text(stringResource(R.string.optic_action_trash), style = MaterialTheme.typography.labelLarge, color = OpticColors.TextSecondary)
                }
            }
        }

        // Permissions strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PermChip("BLE", fujiState.hasBluetoothPerm, { fujiController.requestBluetooth() }, Modifier.weight(1f))
            PermChip("GPS", fujiState.hasLocationPerm, { fujiController.requestLocation() }, Modifier.weight(1f))
            PermChip("NOTIFY", fujiState.hasNotificationsPerm, { fujiController.requestNotifications() }, Modifier.weight(1f))
        }

        // Footer version & diagnostics copy
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(OpticColors.SurfaceElevated)
                .border(0.8.dp, OpticColors.Border, RoundedCornerShape(16.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "OPTIC LINK",
                    style = MaterialTheme.typography.labelLarge,
                    color = OpticColors.TextPrimary,
                )
                Text(
                    text = "v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelSmall,
                    color = OpticColors.TextMuted,
                )
            }
            TactileSurface(
                onClick = { fujiController.copyDiagnostics() },
                cornerRadius = 12.dp,
                backgroundColor = OpticColors.Surface,
                borderColor = OpticColors.Border,
                modifier = Modifier.height(36.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(OpticIcons.Copy, null, tint = OpticColors.TextSecondary, modifier = Modifier.size(14.dp))
                    Text("LOG", style = MaterialTheme.typography.labelSmall, color = OpticColors.TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(
    title: String,
    badge: String,
    accent: Color,
    active: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    TactileSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        cornerRadius = 16.dp,
        backgroundColor = if (active) accent.copy(alpha = 0.12f) else OpticColors.SurfaceElevated,
        borderColor = if (active) accent.copy(alpha = 0.55f) else OpticColors.Border,
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (active) accent else OpticColors.TextMuted),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = OpticColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TelemetryChip(text = badge, color = if (active) accent else OpticColors.TextSecondary)
        }
    }
}

@Composable
private fun PaginatedRows(
    rows: List<@Composable () -> Unit>,
    page: Int,
    pageSize: Int,
    emptyText: String,
    onPageChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val totalPages = ((rows.size - 1).coerceAtLeast(0) / pageSize) + 1
    val safePage = page.coerceIn(0, totalPages - 1)
    val slice = rows.drop(safePage * pageSize).take(pageSize)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        if (slice.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(OpticColors.SurfaceElevated)
                    .border(0.8.dp, OpticColors.Border, RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(emptyText, style = MaterialTheme.typography.labelLarge, color = OpticColors.TextMuted)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                slice.forEach { it() }
            }
        }

        if (totalPages > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                InlinePagerControl(
                    page = safePage,
                    totalPages = totalPages,
                    onPrev = { if (safePage > 0) onPageChange(safePage - 1) },
                    onNext = { if (safePage < totalPages - 1) onPageChange(safePage + 1) },
                )
            }
        } else {
            Spacer(Modifier.height(1.dp))
        }
    }
}

@Composable
private fun PermChip(
    label: String,
    granted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TactileSurface(
        onClick = onClick,
        cornerRadius = 14.dp,
        backgroundColor = if (granted) OpticColors.Emerald.copy(alpha = 0.14f) else OpticColors.SurfaceElevated,
        borderColor = if (granted) OpticColors.Emerald.copy(alpha = 0.5f) else OpticColors.Border,
        modifier = modifier.height(44.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (granted) OpticColors.Emerald else OpticColors.Amber),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (granted) OpticColors.Emerald else OpticColors.TextPrimary,
            )
        }
    }
}
