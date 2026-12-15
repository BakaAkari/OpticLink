package io.github.bakaakari.opticlink.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bakaakari.lumixlink.CameraSession
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.protocol.LumixLiveViewReceiver
import io.github.bakaakari.lumixlink.protocol.LatestFrameSlot
import io.github.bakaakari.lumixlink.protocol.LumixWifiClient
import io.github.bakaakari.lumixlink.ui.ExposureHistogram
import io.github.bakaakari.opticlink.OpticCoordinator
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.FocalDialWheel
import io.github.bakaakari.opticlink.design.components.FocalZoomCommand
import io.github.bakaakari.opticlink.design.components.HistogramData
import io.github.bakaakari.opticlink.design.components.OpticActionButton
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.StudioHistogram
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Zero-scroll Lumix UDP MJPEG Live View viewfinder with Touch AF, live StudioHistogram,
 * Q-Menu exposure bottom sheet, 15x FocalDialWheel, and Shutter/Rec deck.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpticLiveViewScreen(
    modifier: Modifier = Modifier,
) {
    val palette = LocalBrandPalette.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val session by LumixHub.session.collectAsState()
    val wifi by LumixHub.wifi.collectAsState()

    var streaming by remember { mutableStateOf(false) }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var histogram by remember { mutableStateOf<HistogramData?>(null) }
    var showHistogram by remember { mutableStateOf(false) }
    var showQMenu by remember { mutableStateOf(false) }
    var afPoint by remember { mutableStateOf<Offset?>(null) }
    var focalMm by remember { mutableIntStateOf(wifi.focalMm ?: 24) }
    var receiver by remember { mutableStateOf<LumixLiveViewReceiver?>(null) }

    LaunchedEffect(wifi.focalMm) {
        wifi.focalMm?.let { focalMm = it }
    }

    fun sendCmd(block: suspend (CameraSession) -> Unit) {
        val active = session ?: return
        scope.launch(Dispatchers.IO) { runCatching { block(active) } }
    }

    fun stopStream() {
        streaming = false
        receiver?.stop()
        receiver = null
        sendCmd { it.client.stopStream() }
    }

    fun startStream() {
        val active = session ?: return
        if (streaming) return
        streaming = true
        scope.launch(Dispatchers.IO) {
            try {
                active.ensureMode("rec")
                val slot = LatestFrameSlot()
                val rx = LumixLiveViewReceiver(requestedPort = 0, bindSocket = active.bindSocket, onFrame = slot::offer)
                val port = rx.start()
                receiver = rx
                active.client.startStream(port)
                var frameCount = 0
                while (isActive && streaming) {
                    val bytes = slot.take()
                    if (bytes != null) {
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) {
                            frameCount++
                            val nextHist = if (showHistogram && frameCount % 6 == 0) {
                                val h = ExposureHistogram.compute(bmp)
                                HistogramData(h.red, h.green, h.blue, h.luma)
                            } else null
                            withContext(Dispatchers.Main) {
                                frame = bmp
                                if (nextHist != null) histogram = nextHist
                            }
                        }
                    } else {
                        delay(16)
                    }
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { streaming = false }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { stopStream() }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Viewfinder Viewport (weight 1f keeps strict zero vertical scroll)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(22.dp))
                .background(OpticColors.Surface)
                .border(0.8.dp, OpticColors.BorderBright, RoundedCornerShape(22.dp))
                .pointerInput(session, streaming) {
                    detectTapGestures(
                        onTap = { tap ->
                            if (!streaming || session == null) return@detectTapGestures
                            val nx = ((tap.x / size.width.coerceAtLeast(1)) * 1000).toInt().coerceIn(0, 1000)
                            val ny = ((tap.y / size.height.coerceAtLeast(1)) * 1000).toInt().coerceIn(0, 1000)
                            afPoint = Offset(tap.x / size.width.coerceAtLeast(1), tap.y / size.height.coerceAtLeast(1))
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            sendCmd { it.client.touchAf(nx, ny) }
                        },
                        onDoubleTap = {
                            afPoint = null
                            sendCmd { it.client.touchAfRelease() }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            val bmp = frame
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(OpticIcons.Viewfinder, null, tint = OpticColors.TextMuted, modifier = Modifier.size(36.dp))
                    Text(
                        text = if (session == null) stringResource(R.string.optic_live_no_wifi) else "${focalMm}mm",
                        style = MaterialTheme.typography.titleSmall,
                        color = OpticColors.TextSecondary,
                    )
                    if (session == null) {
                        OpticActionButton(
                            text = stringResource(R.string.optic_action_connect_wifi),
                            onClick = {
                                OpticCoordinator.prepareWifiFor(CameraBrand.LUMIX)
                                LumixHub.bleWakeConnect(pairing = LumixHub.cameras.value.isEmpty())
                            },
                            height = 44.dp,
                            modifier = Modifier.fillMaxWidth(0.6f),
                        )
                    } else if (!streaming) {
                        OpticActionButton(
                            text = stringResource(R.string.optic_live_start),
                            onClick = { startStream() },
                            height = 44.dp,
                            modifier = Modifier.fillMaxWidth(0.55f),
                        )
                    }
                }
            }

            // Touch AF reticle
            afPoint?.let { pt ->
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = pt.x * size.width
                    val cy = pt.y * size.height
                    val box = 48.dp.toPx()
                    drawRect(
                        color = OpticColors.Emerald,
                        topLeft = Offset(cx - box / 2f, cy - box / 2f),
                        size = Size(box, box),
                        style = Stroke(width = 1.6.dp.toPx()),
                    )
                }
            }

            // Top HUD bar inside viewfinder
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TelemetryChip(
                        text = if (streaming) "LIVE" else "IDLE",
                        color = if (streaming) palette.primary else OpticColors.TextMuted,
                        onClick = { if (streaming) stopStream() else startStream() },
                    )
                    TelemetryChip(
                        text = stringResource(R.string.optic_live_hist),
                        color = if (showHistogram) palette.primary else OpticColors.TextSecondary,
                        onClick = { showHistogram = !showHistogram },
                    )
                }
                TelemetryChip(
                    text = stringResource(R.string.optic_live_qmenu),
                    color = OpticColors.TextPrimary,
                    onClick = { if (session != null) showQMenu = true },
                )
            }

            if (showHistogram && histogram != null) {
                StudioHistogram(
                    histogram = histogram,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                        .width(136.dp)
                        .height(48.dp),
                )
            }
        }

        // Tactile 15x Focal Zoom Wheel
        FocalDialWheel(
            focalMm = focalMm,
            onDragZoom = { cmd ->
                val z = when (cmd) {
                    FocalZoomCommand.TELE_FAST -> LumixWifiClient.Zoom.TELE_FAST
                    FocalZoomCommand.TELE_NORMAL -> LumixWifiClient.Zoom.TELE_NORMAL
                    FocalZoomCommand.WIDE_NORMAL -> LumixWifiClient.Zoom.WIDE_NORMAL
                    FocalZoomCommand.WIDE_FAST -> LumixWifiClient.Zoom.WIDE_FAST
                    FocalZoomCommand.STOP -> LumixWifiClient.Zoom.STOP
                }
                sendCmd { it.client.zoom(z) }
            },
            onStopZoom = { sendCmd { it.client.zoom(LumixWifiClient.Zoom.STOP) } },
            onEstimateFocal = { focalMm = it },
        )

        // Compact Shutter & Record Control Deck
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TactileSurface(
                onClick = {
                    if (streaming) stopStream() else startStream()
                },
                enabled = session != null,
                cornerRadius = 16.dp,
                backgroundColor = OpticColors.SurfaceElevated,
                borderColor = OpticColors.Border,
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
            ) {
                Text(
                    text = stringResource(if (streaming) R.string.optic_live_stop else R.string.optic_live_start),
                    style = MaterialTheme.typography.labelLarge,
                    color = OpticColors.TextPrimary,
                )
            }

            // Capture Shutter
            TactileSurface(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    sendCmd { it.client.capture() }
                },
                enabled = session != null,
                cornerRadius = 26.dp,
                backgroundColor = Color.White,
                borderColor = palette.primary,
                modifier = Modifier.size(56.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .border(2.dp, OpticColors.Void, CircleShape),
                )
            }

            // Video Rec
            TactileSurface(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    sendCmd {
                        if (wifi.recording) it.client.videoRecStop() else it.client.videoRecStart()
                    }
                },
                enabled = session != null,
                cornerRadius = 16.dp,
                backgroundColor = if (wifi.recording) OpticColors.Crimson else OpticColors.SurfaceElevated,
                borderColor = if (wifi.recording) OpticColors.CrimsonBright else OpticColors.Border,
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(if (wifi.recording) RoundedCornerShape(2.dp) else CircleShape)
                            .background(if (wifi.recording) Color.White else OpticColors.CrimsonBright),
                    )
                    Text(
                        text = stringResource(R.string.optic_live_rec),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (wifi.recording) Color.White else OpticColors.TextPrimary,
                    )
                }
            }
        }
    }

    if (showQMenu) {
        ModalBottomSheet(
            onDismissRequest = { showQMenu = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = OpticColors.SurfaceElevated,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Q-MENU", style = MaterialTheme.typography.titleMedium, color = OpticColors.TextPrimary)
                QMenuRow("ISO", listOf("auto", "100", "400", "1600", "3200")) { v ->
                    sendCmd { it.client.setSetting("iso", v) }
                }
                QMenuRow("WB", listOf("auto", "daylight", "cloudy", "shade", "halogen")) { v ->
                    sendCmd { it.client.setSetting("whitebalance", v) }
                }
                QMenuRow("EV", listOf("-6/3", "-3/3", "0", "3/3", "6/3")) { v ->
                    sendCmd { it.client.setSetting("exposure", v) }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun QMenuRow(
    label: String,
    values: List<String>,
    onPick: (String) -> Unit,
) {
    var selected by remember { mutableStateOf<String?>(null) }
    val palette = LocalBrandPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = OpticColors.TextMuted)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            values.forEach { v ->
                val active = selected == v
                TactileSurface(
                    onClick = {
                        selected = v
                        onPick(v)
                    },
                    cornerRadius = 12.dp,
                    backgroundColor = if (active) palette.primary.copy(alpha = 0.2f) else OpticColors.Surface,
                    borderColor = if (active) palette.primary else OpticColors.Border,
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp),
                ) {
                    Text(
                        text = v.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (active) palette.primary else OpticColors.TextPrimary,
                    )
                }
            }
        }
    }
}
