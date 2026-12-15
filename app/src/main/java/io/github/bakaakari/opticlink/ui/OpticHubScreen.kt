package io.github.bakaakari.opticlink.ui

import androidx.compose.foundation.Image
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.WifiLink
import io.github.bakaakari.lumixlink.protocol.LumixCameraModel
import io.github.bakaakari.lumixlink.service.BleLink
import io.github.bakaakari.opticlink.OpticCoordinator
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.OpticActionButton
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.shader.DeviceTilt
import io.github.bakaakari.opticlink.design.shader.lensCoatingOverlay
import io.github.bakaakari.opticlink.design.shader.metallicRimBorder
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import pl.mwgo.ffsync.CameraLinkService
import pl.mwgo.ffsync.CameraModel
import pl.mwgo.ffsync.CameraPhotos
import pl.mwgo.ffsync.CameraStatus
import pl.mwgo.ffsync.CameraTransfer
import pl.mwgo.ffsync.PhotoCacheManager
import pl.mwgo.ffsync.Prefs as FujiPrefs
import pl.mwgo.ffsync.SdCardImporter as FujiSdImporter

/**
 * Brand-adaptive zero-scroll Hero Showcase Hub.
 * Renders Fujifilm, Panasonic Lumix, or USB-C SD Card Reader workbench cleanly in a single viewport.
 */
@Composable
fun OpticHubScreen(
    activeBrand: CameraBrand,
    fujiTick: Int,
    tilt: DeviceTilt,
    time: Float,
    openLumixManualWifiSignal: Int,
    onOpenGarage: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenLiveView: () -> Unit,
    onImportSdCard: () -> Unit,
    onPairFujifilm: () -> Unit,
    onRunWithBle: (() -> Unit) -> Unit,
    onScanLumixQr: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (activeBrand) {
        CameraBrand.FUJIFILM -> FujiHubBody(
            fujiTick = fujiTick,
            tilt = tilt,
            time = time,
            onOpenGarage = onOpenGarage,
            onOpenGallery = onOpenGallery,
            onImportSdCard = onImportSdCard,
            onPairFujifilm = onPairFujifilm,
            modifier = modifier,
        )

        CameraBrand.LUMIX -> LumixHubBody(
            tilt = tilt,
            time = time,
            openManualWifiSignal = openLumixManualWifiSignal,
            onOpenGarage = onOpenGarage,
            onOpenGallery = onOpenGallery,
            onOpenLiveView = onOpenLiveView,
            onImportSdCard = onImportSdCard,
            onRunWithBle = onRunWithBle,
            onScanQr = onScanLumixQr,
            modifier = modifier,
        )

        CameraBrand.USB_CARD -> UsbReaderHubBody(
            fujiTick = fujiTick,
            tilt = tilt,
            time = time,
            onOpenGallery = onOpenGallery,
            onImportSdCard = onImportSdCard,
            modifier = modifier,
        )
    }
}

@Composable
private fun FujiHubBody(
    fujiTick: Int,
    tilt: DeviceTilt,
    time: Float,
    onOpenGarage: () -> Unit,
    onOpenGallery: () -> Unit,
    onImportSdCard: () -> Unit,
    onPairFujifilm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalBrandPalette.current
    val prefs = remember(fujiTick) { FujiPrefs(context) }
    val status = remember(fujiTick) { CameraStatus.current(context, prefs) }
    val profile = remember(prefs.cameraName) { CameraModel.identify(prefs.cameraName) }
    val telemetry = remember(fujiTick) { CameraLinkService.instance?.telemetry() }
    val sdState = remember(fujiTick) { FujiSdImporter.state }
    val wifiActive = status == CameraStatus.WIFI
    val bleReady = status == CameraStatus.BLUETOOTH || wifiActive
    val hasCamera = prefs.cameraAddress.isNotEmpty()

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Hero Camera Showcase Card (weight 1f keeps strictly single-screen, zero vertical scroll)
        HeroCameraCard(
            title = prefs.cameraName.ifBlank { "FUJIFILM" },
            specLine = profile.specLabel,
            heroDrawable = profile.heroRes,
            linked = bleReady,
            tilt = tilt,
            time = time,
            onTapHeader = onOpenGarage,
            telemetryChips = buildList {
                add(if (wifiActive) "5 GHz PTP" else if (bleReady) "BLE READY" else "OFFLINE")
                if (telemetry?.geoEnabled == true) add("GPS")
                if (prefs.cameraRaw) add("RAW+JPG")
                val cached = CameraPhotos.photos(context).size
                if (cached > 0) add("$cached SHOTS")
            },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )

        if (sdState is FujiSdImporter.State.Importing) {
            SdImportInlineBar(
                filename = sdState.filename,
                index = sdState.index + 1,
                total = sdState.total,
                progress = if (sdState.totalBytes > 0) (sdState.bytesDone.toFloat() / sdState.totalBytes).coerceIn(0f, 1f) else 0f,
                speedLabel = "${CameraTransfer.megabytes(sdState.bytesPerSecond)}/s",
                onCancel = { FujiSdImporter.cancel() },
            )
        }

        // Primary action deck
        OpticActionButton(
            text = when {
                !hasCamera -> stringResource(R.string.optic_garage_add_fuji)
                wifiActive -> stringResource(R.string.optic_action_open_gallery)
                else -> stringResource(R.string.optic_action_connect_wifi)
            },
            icon = if (!hasCamera) OpticIcons.Bluetooth else if (wifiActive) OpticIcons.Gallery else OpticIcons.Wifi,
            onClick = {
                when {
                    !hasCamera -> onPairFujifilm()
                    wifiActive -> onOpenGallery()
                    else -> {
                        OpticCoordinator.prepareWifiFor(CameraBrand.FUJIFILM)
                        CameraPhotos.connect(context)
                    }
                }
            },
            tilt = tilt,
            time = time,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SecondaryTile(
                icon = OpticIcons.Bluetooth,
                label = if (bleReady) stringResource(R.string.optic_action_disconnect) else stringResource(R.string.optic_action_ble_link),
                accent = if (bleReady) palette.primary else OpticColors.TextSecondary,
                onClick = {
                    if (wifiActive || bleReady) {
                        OpticCoordinator.fujiDriver.disconnectAll()
                    } else if (hasCamera) {
                        CameraLinkService.start(context)
                    } else {
                        onPairFujifilm()
                    }
                },
                modifier = Modifier.weight(1f),
            )
            SecondaryTile(
                icon = OpticIcons.SdCard,
                label = stringResource(R.string.optic_action_import_sd),
                accent = OpticColors.Amber,
                onClick = onImportSdCard,
                modifier = Modifier.weight(1f),
            )
            SecondaryTile(
                icon = OpticIcons.Gallery,
                label = stringResource(R.string.optic_action_open_gallery),
                accent = OpticColors.TextPrimary,
                onClick = onOpenGallery,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun LumixHubBody(
    tilt: DeviceTilt,
    time: Float,
    openManualWifiSignal: Int,
    onOpenGarage: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenLiveView: () -> Unit,
    onImportSdCard: () -> Unit,
    onRunWithBle: (() -> Unit) -> Unit,
    onScanQr: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBrandPalette.current
    val ble by LumixHub.ble.status.collectAsState()
    val wifi by LumixHub.wifi.collectAsState()
    val cameras by LumixHub.cameras.collectAsState()
    val activeCam = LumixHub.activeCamera
    val dl by LumixHub.downloads.state.collectAsState()

    var showManualWifi by remember { mutableStateOf(false) }

    LaunchedEffect(openManualWifiSignal) {
        if (openManualWifiSignal > 0) showManualWifi = true
    }

    val displayName = ble.deviceName
        ?: activeCam?.name
        ?: wifi.ssid
        ?: "LUMIX"
    val spec = LumixCameraModel.identify(displayName)
    val wifiConnected = wifi.link == WifiLink.CONNECTED
    val bleReady = ble.link == BleLink.READY
    val linking = wifi.link in setOf(WifiLink.JOINING, WifiLink.PAIRING) ||
        ble.link in setOf(BleLink.SCANNING, BleLink.CONNECTING, BleLink.HANDSHAKE)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        HeroCameraCard(
            title = displayName,
            specLine = spec?.let { "${it.sensorLabel} · ${it.mountOrLens}" } ?: "PANASONIC · LUMIX",
            heroDrawable = io.github.bakaakari.lumixlink.R.drawable.art_tx3_hero,
            linked = wifiConnected || bleReady,
            tilt = tilt,
            time = time,
            onTapHeader = onOpenGarage,
            telemetryChips = buildList {
                add(if (wifiConnected) "WIFI CGI" else if (bleReady) "BLE READY" else "STANDBY")
                wifi.battery?.let { add("BAT $it") }
                wifi.remain?.let { add("$it REM") }
                wifi.focalMm?.let { add("${it}mm") }
                if (ble.gpsPushing) add("GPS")
            },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )

        if (dl.active) {
            SdImportInlineBar(
                filename = dl.name ?: "Transferring",
                index = (dl.index + 1).coerceAtMost(dl.count.coerceAtLeast(1)),
                total = dl.count.coerceAtLeast(1),
                progress = dl.fraction.coerceIn(0f, 1f),
                speedLabel = "${dl.done}/${dl.count}",
                onCancel = { LumixHub.cancelActiveTransfer() },
            )
        }

        OpticActionButton(
            text = when {
                wifiConnected -> stringResource(R.string.optic_action_live_view)
                linking -> stringResource(R.string.optic_state_connecting)
                else -> stringResource(R.string.optic_action_connect_wifi)
            },
            icon = if (wifiConnected) OpticIcons.Viewfinder else OpticIcons.Wifi,
            enabled = !linking,
            onClick = {
                if (wifiConnected) {
                    onOpenLiveView()
                } else if (activeCam != null && activeCam.serial == null && !activeCam.ssid.isNullOrBlank()) {
                    // Wi-Fi-only / manual-Wi-Fi camera (e.g. TX3-9894E1): reconnect directly without BLE
                    val camSsid = activeCam.ssid.orEmpty()
                    val savedPass = LumixHub.prefs.getCameraPassword(activeCam.id)
                        ?: LumixHub.prefs.lastPassword.orEmpty()
                    OpticCoordinator.prepareWifiFor(CameraBrand.LUMIX)
                    LumixHub.manualWifi(camSsid, savedPass, activeCam.host)
                } else {
                    onRunWithBle {
                        OpticCoordinator.prepareWifiFor(CameraBrand.LUMIX)
                        LumixHub.bleWakeConnect(pairing = cameras.isEmpty())
                    }
                }
            },
            tilt = tilt,
            time = time,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SecondaryTile(
                icon = OpticIcons.Bluetooth,
                label = if (wifiConnected || bleReady) stringResource(R.string.optic_action_disconnect) else stringResource(R.string.optic_action_ble_link),
                accent = if (bleReady || wifiConnected) palette.primary else OpticColors.TextSecondary,
                onClick = {
                    if (wifiConnected || bleReady) {
                        LumixHub.disconnectAll()
                    } else {
                        onRunWithBle { LumixHub.bleOnly() }
                    }
                },
                modifier = Modifier.weight(1f),
            )
            SecondaryTile(
                icon = OpticIcons.SdCard,
                label = stringResource(R.string.optic_action_import_sd),
                accent = OpticColors.Amber,
                onClick = onImportSdCard,
                modifier = Modifier.weight(1f),
            )
            SecondaryTile(
                icon = if (wifiConnected) OpticIcons.Power else OpticIcons.Wifi,
                label = if (wifiConnected) stringResource(R.string.optic_action_power_off) else stringResource(R.string.optic_action_manual_wifi),
                accent = if (wifiConnected) OpticColors.CrimsonBright else OpticColors.TextPrimary,
                onClick = {
                    if (wifiConnected) LumixHub.powerOffCamera() else showManualWifi = true
                },
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (showManualWifi) {
        ManualLumixWifiDialog(
            onDismiss = { showManualWifi = false },
            onScanQr = {
                showManualWifi = false
                onScanQr()
            },
            onConnect = { ssid, pass, host ->
                showManualWifi = false
                OpticCoordinator.prepareWifiFor(CameraBrand.LUMIX)
                LumixHub.manualWifi(ssid, pass, host)
            },
        )
    }
}

@Composable
private fun UsbReaderHubBody(
    fujiTick: Int,
    tilt: DeviceTilt,
    time: Float,
    onOpenGallery: () -> Unit,
    onImportSdCard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = LocalBrandPalette.current
    val sdState = remember(fujiTick) { FujiSdImporter.state }
    val cacheBytes = remember(fujiTick) { PhotoCacheManager.measure(context).totalBytes }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(26.dp))
                .background(OpticColors.Surface)
                .metallicRimBorder(26.dp, 1.2.dp, palette.secondary, 0.45f, tilt, time)
                .lensCoatingOverlay(tilt, time, linked = true, coatA = palette.coatingA, coatB = palette.coatingB)
                .padding(24.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TelemetryChip(text = "USB-C UHS-II / CFX", color = palette.primary)
                    TelemetryChip(text = "RAF · RW2 · ARW · DNG", color = OpticColors.TextSecondary)
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .clip(CircleShape)
                            .background(palette.primary.copy(alpha = 0.14f))
                            .border(1.dp, palette.primary.copy(alpha = 0.45f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = OpticIcons.SdCard,
                            contentDescription = null,
                            tint = palette.primary,
                            modifier = Modifier.size(38.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.optic_brand_usb),
                        style = MaterialTheme.typography.headlineMedium,
                        color = OpticColors.TextPrimary,
                    )
                    TelemetryChip(
                        text = "CACHE ${CameraTransfer.formatBytes(cacheBytes)}",
                        color = OpticColors.TextMuted,
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        }

        if (sdState is FujiSdImporter.State.Importing) {
            SdImportInlineBar(
                filename = sdState.filename,
                index = sdState.index + 1,
                total = sdState.total,
                progress = if (sdState.totalBytes > 0) (sdState.bytesDone.toFloat() / sdState.totalBytes).coerceIn(0f, 1f) else 0f,
                speedLabel = "${CameraTransfer.megabytes(sdState.bytesPerSecond)}/s",
                onCancel = { FujiSdImporter.cancel() },
            )
        }

        OpticActionButton(
            text = stringResource(R.string.optic_sd_select_folder),
            icon = OpticIcons.SdCard,
            onClick = onImportSdCard,
            tilt = tilt,
            time = time,
        )

        SecondaryTile(
            icon = OpticIcons.Gallery,
            label = stringResource(R.string.optic_gallery_local),
            accent = OpticColors.TextPrimary,
            onClick = onOpenGallery,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun HeroCameraCard(
    title: String,
    specLine: String,
    heroDrawable: Int,
    linked: Boolean,
    tilt: DeviceTilt,
    time: Float,
    onTapHeader: () -> Unit,
    telemetryChips: List<String>,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBrandPalette.current
    val shape = RoundedCornerShape(26.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(OpticColors.Surface)
            .metallicRimBorder(26.dp, 1.2.dp, if (linked) palette.primary else palette.secondary, if (linked) 0.55f else 0.3f, tilt, time)
            .lensCoatingOverlay(tilt, time, linked = linked, coatA = palette.coatingA, coatB = palette.coatingB)
            .padding(20.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = OpticColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = specLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = OpticColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TactileSurface(
                    onClick = onTapHeader,
                    cornerRadius = 12.dp,
                    backgroundColor = OpticColors.Glass,
                    borderColor = OpticColors.BorderBright,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(OpticIcons.ChevronDown, null, tint = OpticColors.TextSecondary, modifier = Modifier.size(16.dp))
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(heroDrawable),
                    contentDescription = title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                telemetryChips.take(4).forEachIndexed { idx, chip ->
                    TelemetryChip(
                        text = chip,
                        color = if (idx == 0 && linked) palette.primary else OpticColors.TextSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SecondaryTile(
    icon: ImageVector,
    label: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TactileSurface(
        onClick = onClick,
        cornerRadius = 18.dp,
        backgroundColor = OpticColors.SurfaceElevated,
        borderColor = OpticColors.Border,
        modifier = modifier.height(54.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = OpticColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SdImportInlineBar(
    filename: String,
    index: Int,
    total: Int,
    progress: Float,
    speedLabel: String,
    onCancel: () -> Unit,
) {
    val palette = LocalBrandPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(OpticColors.SurfaceElevated)
            .border(0.8.dp, palette.primary.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "$filename · $index/$total",
                style = MaterialTheme.typography.labelMedium,
                color = OpticColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = speedLabel,
                style = MaterialTheme.typography.labelSmall,
                color = palette.primary,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            TactileSurface(
                onClick = onCancel,
                cornerRadius = 10.dp,
                backgroundColor = OpticColors.Crimson.copy(alpha = 0.18f),
                modifier = Modifier.height(26.dp),
            ) {
                Text(
                    text = stringResource(R.string.optic_action_cancel),
                    style = MaterialTheme.typography.labelSmall,
                    color = OpticColors.CrimsonBright,
                    modifier = Modifier.padding(horizontal = 10.dp),
                )
            }
        }
        LinearProgressIndicator(
            progress = { progress },
            color = palette.primary,
            trackColor = OpticColors.Border,
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(CircleShape),
        )
    }
}

@Composable
private fun ManualLumixWifiDialog(
    onDismiss: () -> Unit,
    onScanQr: () -> Unit,
    onConnect: (ssid: String, password: String, host: String) -> Unit,
) {
    var ssid by remember { mutableStateOf(LumixHub.prefs.lastSsid.orEmpty()) }
    var password by remember { mutableStateOf(LumixHub.prefs.lastPassword.orEmpty()) }
    var host by remember { mutableStateOf(LumixHub.prefs.lastHost) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OpticColors.SurfaceElevated,
        title = {
            Text(stringResource(R.string.optic_action_manual_wifi), color = OpticColors.TextPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TactileSurface(
                    onClick = onScanQr,
                    cornerRadius = 14.dp,
                    backgroundColor = OpticColors.Crimson.copy(alpha = 0.22f),
                    borderColor = OpticColors.CrimsonBright.copy(alpha = 0.65f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = OpticIcons.QrCode,
                            contentDescription = null,
                            tint = OpticColors.CrimsonBright,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.optic_qr_scan_camera),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = OpticColors.CrimsonBright,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                OutlinedTextField(
                    value = ssid,
                    onValueChange = { ssid = it },
                    label = { Text("SSID (e.g. TX3-9894E1)") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Host IP") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConnect(ssid.trim(), password, host.trim().ifBlank { "192.168.54.1" }) }) {
                Text(stringResource(R.string.optic_action_confirm), color = LocalBrandPalette.current.primary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.optic_action_cancel), color = OpticColors.TextSecondary)
            }
        },
    )
}
