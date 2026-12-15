package io.github.bakaakari.opticlink.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.protocol.LumixCameraModel
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.ExpressiveSegmentedControl
import io.github.bakaakari.opticlink.design.components.InlinePagerControl
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.theme.OpticColors
import pl.mwgo.ffsync.CameraModel
import pl.mwgo.ffsync.CameraPhotos
import pl.mwgo.ffsync.FujifilmCamera
import pl.mwgo.ffsync.Prefs as FujiPrefs

/**
 * Multi-brand Camera Garage switcher sheet.
 * Switches seamlessly between Fujifilm bodies, Panasonic Lumix bodies, and USB-C SD Card Reader,
 * delegating SoftAP arbitration to [io.github.bakaakari.opticlink.OpticCoordinator].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GarageSwitcherSheet(
    activeBrand: CameraBrand,
    onDismiss: () -> Unit,
    onSelectBrand: (CameraBrand) -> Unit,
    onPairFujifilm: () -> Unit,
    onPairLumix: (serial: String?, name: String?) -> Unit,
    onOpenLumixManualWifi: () -> Unit,
    onScanLumixQr: () -> Unit,
    onRunWithBle: (() -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val fujiPrefs = remember { FujiPrefs(context) }
    val fujiCameras = remember(activeBrand) { FujifilmCamera.pairedDevices(context) }
    val lumixCameras by LumixHub.cameras.collectAsState()
    val lumixActiveId by LumixHub.activeCameraId.collectAsState()
    val nearbyLumix by LumixHub.ble.nearby.collectAsState()
    val scanningLumix by LumixHub.ble.scanningNearby.collectAsState()

    var sectionIndex by remember(activeBrand) {
        mutableIntStateOf(
            when (activeBrand) {
                CameraBrand.FUJIFILM -> 0
                CameraBrand.LUMIX -> 1
                CameraBrand.USB_CARD -> 2
            },
        )
    }
    var page by remember(sectionIndex) { mutableIntStateOf(0) }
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

    ModalBottomSheet(
        onDismissRequest = {
            LumixHub.ble.stopNearbyScan()
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = OpticColors.SurfaceElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.optic_garage_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = OpticColors.TextPrimary,
                )
                TactileSurface(
                    onClick = {
                        LumixHub.ble.stopNearbyScan()
                        onDismiss()
                    },
                    cornerRadius = 12.dp,
                    backgroundColor = OpticColors.Surface,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(OpticIcons.Close, null, tint = OpticColors.TextSecondary, modifier = Modifier.size(16.dp))
                }
            }

            ExpressiveSegmentedControl(
                options = listOf(
                    stringResource(R.string.optic_brand_fuji),
                    stringResource(R.string.optic_brand_lumix),
                    stringResource(R.string.optic_brand_usb),
                ),
                selectedIndex = sectionIndex,
                onSelect = { idx ->
                    sectionIndex = idx
                    page = 0
                    if (idx == 2) {
                        onSelectBrand(CameraBrand.USB_CARD)
                        onDismiss()
                    }
                },
            )

            when (sectionIndex) {
                0 -> {
                    val pageSize = 3
                    val totalPages = ((fujiCameras.size - 1).coerceAtLeast(0) / pageSize) + 1
                    val slice = fujiCameras.drop(page * pageSize).take(pageSize)
                    if (slice.isEmpty()) {
                        EmptyGarageRow(text = stringResource(R.string.optic_garage_empty_fuji))
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            slice.forEach { cam ->
                                val isCurrent = activeBrand == CameraBrand.FUJIFILM &&
                                    cam.address == fujiPrefs.cameraAddress
                                val camName = FujifilmCamera.name(cam) ?: "FUJIFILM"
                                val model = CameraModel.identify(camName)
                                GarageDeviceCard(
                                    name = camName,
                                    badge = model.family.name,
                                    accent = OpticColors.Emerald,
                                    active = isCurrent,
                                    onSelect = {
                                        if (fujiPrefs.cameraAddress != cam.address) {
                                            CameraPhotos.close()
                                            FujifilmCamera.switchCamera(context, cam.address, camName, enable = false, auto = false)
                                        }
                                        onSelectBrand(CameraBrand.FUJIFILM)
                                        onDismiss()
                                    },
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TactileSurface(
                            onClick = {
                                onSelectBrand(CameraBrand.FUJIFILM)
                                onDismiss()
                                onPairFujifilm()
                            },
                            cornerRadius = 14.dp,
                            backgroundColor = OpticColors.Emerald.copy(alpha = 0.16f),
                            borderColor = OpticColors.Emerald.copy(alpha = 0.5f),
                            modifier = Modifier.height(42.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(OpticIcons.Bluetooth, null, tint = OpticColors.Emerald, modifier = Modifier.size(16.dp))
                                Text(
                                    text = stringResource(R.string.optic_garage_add_fuji),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = OpticColors.Emerald,
                                )
                            }
                        }
                        if (totalPages > 1) {
                            InlinePagerControl(
                                page = page,
                                totalPages = totalPages,
                                onPrev = { if (page > 0) page-- },
                                onNext = { if (page < totalPages - 1) page++ },
                            )
                        }
                    }
                }

                1 -> {
                    val pageSize = 3
                    val totalPages = ((lumixCameras.size - 1).coerceAtLeast(0) / pageSize) + 1
                    val slice = lumixCameras.drop(page * pageSize).take(pageSize)
                    if (slice.isEmpty() && nearbyLumix.isEmpty()) {
                        EmptyGarageRow(text = stringResource(R.string.optic_garage_empty_lumix))
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            slice.forEach { cam ->
                                val isCurrent = activeBrand == CameraBrand.LUMIX && cam.id == lumixActiveId
                                val spec = LumixCameraModel.identify(cam.name)
                                GarageDeviceCard(
                                    name = cam.name.ifBlank { "LUMIX" },
                                    badge = spec?.shortCode ?: "LUMIX",
                                    accent = OpticColors.CrimsonBright,
                                    active = isCurrent,
                                    onSelect = {
                                        LumixHub.selectCamera(cam.id)
                                        onSelectBrand(CameraBrand.LUMIX)
                                        onDismiss()
                                    },
                                )
                            }
                            nearbyLumix.take(2).forEach { hit ->
                                if (lumixCameras.none { it.id == hit.id }) {
                                    GarageDeviceCard(
                                        name = hit.name,
                                        badge = "${hit.rssi}dBm",
                                        accent = OpticColors.Amber,
                                        active = false,
                                        onSelect = {
                                            LumixHub.ble.stopNearbyScan()
                                            onSelectBrand(CameraBrand.LUMIX)
                                            onDismiss()
                                            onPairLumix(hit.serial, hit.name)
                                        },
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.optic_lumix_garage_ble_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = OpticColors.TextMuted,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TactileSurface(
                                onClick = {
                                    LumixHub.ble.stopNearbyScan()
                                    onSelectBrand(CameraBrand.LUMIX)
                                    onDismiss()
                                    onScanLumixQr()
                                },
                                cornerRadius = 14.dp,
                                backgroundColor = OpticColors.Crimson.copy(alpha = 0.24f),
                                borderColor = OpticColors.CrimsonBright.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(OpticIcons.QrCode, null, tint = OpticColors.CrimsonBright, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = stringResource(R.string.optic_action_scan_qr),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = OpticColors.CrimsonBright,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            TactileSurface(
                                onClick = {
                                    LumixHub.ble.stopNearbyScan()
                                    onSelectBrand(CameraBrand.LUMIX)
                                    onDismiss()
                                    onOpenLumixManualWifi()
                                },
                                cornerRadius = 14.dp,
                                backgroundColor = OpticColors.Surface,
                                borderColor = OpticColors.BorderBright,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(OpticIcons.Wifi, null, tint = OpticColors.TextPrimary, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = stringResource(R.string.optic_action_manual_wifi),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = OpticColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TactileSurface(
                                onClick = {
                                    if (scanningLumix) {
                                        wasScanningLumix = false
                                        LumixHub.ble.stopNearbyScan()
                                    } else {
                                        onRunWithBle { LumixHub.ble.startNearbyScan() }
                                    }
                                },
                                cornerRadius = 14.dp,
                                backgroundColor = OpticColors.Surface,
                                borderColor = OpticColors.Border,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(OpticIcons.Bluetooth, null, tint = OpticColors.TextSecondary, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = if (scanningLumix) stringResource(R.string.optic_state_connecting) else stringResource(R.string.optic_garage_scan_lumix),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = OpticColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (totalPages > 1) {
                                Spacer(Modifier.size(8.dp))
                                InlinePagerControl(
                                    page = page,
                                    totalPages = totalPages,
                                    onPrev = { if (page > 0) page-- },
                                    onNext = { if (page < totalPages - 1) page++ },
                                )
                            }
                        }
                    }
                }

                else -> Unit
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun GarageDeviceCard(
    name: String,
    badge: String,
    accent: Color,
    active: Boolean,
    onSelect: () -> Unit,
) {
    TactileSurface(
        onClick = onSelect,
        cornerRadius = 16.dp,
        backgroundColor = if (active) accent.copy(alpha = 0.12f) else OpticColors.Surface,
        borderColor = if (active) accent.copy(alpha = 0.55f) else OpticColors.Border,
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp),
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
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (active) accent else OpticColors.TextMuted),
            )
            Text(
                text = name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = OpticColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TelemetryChip(
                text = if (active) stringResource(R.string.optic_garage_active) else badge,
                color = if (active) accent else OpticColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun EmptyGarageRow(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(OpticColors.Surface)
            .border(0.8.dp, OpticColors.Border, RoundedCornerShape(16.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = OpticColors.TextMuted,
        )
    }
}
