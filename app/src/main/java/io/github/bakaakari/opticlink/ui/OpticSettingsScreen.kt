package io.github.bakaakari.opticlink.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.service.ExifGeoBackfill
import io.github.bakaakari.opticlink.BuildConfig
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.CleanToggleRow
import io.github.bakaakari.opticlink.design.components.ExpressiveSegmentedControl
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.mwgo.ffsync.CameraTransfer
import pl.mwgo.ffsync.PhotoCachePolicy
import pl.mwgo.ffsync.Prefs as FujiPrefs
import pl.mwgo.ffsync.TrashActivity
import pl.mwgo.ffsync.ui.SettingsController

@Composable
fun OpticSettingsScreen(
    activeBrand: CameraBrand,
    fujiTick: Int,
    fujiController: SettingsController,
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
                stringResource(R.string.optic_set_page_transfer),
                stringResource(R.string.optic_set_page_system),
            ),
            selectedIndex = pageIndex,
            onSelect = { pageIndex = it },
        )

        when (pageIndex) {
            0 -> TransferAndGpsPage(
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

    val lumixOfflineTrack by LumixHub.offlineGpsTrack.collectAsState()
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
        }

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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PermChip("BLE", fujiState.hasBluetoothPerm, { fujiController.requestBluetooth() }, Modifier.weight(1f))
            PermChip("GPS", fujiState.hasLocationPerm, { fujiController.requestLocation() }, Modifier.weight(1f))
            PermChip("NOTIFY", fujiState.hasNotificationsPerm, { fujiController.requestNotifications() }, Modifier.weight(1f))
        }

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
