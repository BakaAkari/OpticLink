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
import io.github.bakaakari.lumixlink.WifiLink
import io.github.bakaakari.lumixlink.protocol.SettingResult
import io.github.bakaakari.lumixlink.protocol.LatestFrameSlot
import io.github.bakaakari.lumixlink.protocol.LumixLiveViewReceiver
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Outlives the composable so `stopstream` still reaches the camera after the screen leaves. */
private val liveViewIo = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private data class QSetting(val type: String, val label: String, val values: List<String>)

private val Q_SETTINGS = listOf(
    QSetting("iso", "ISO", listOf("auto", "100", "400", "1600", "3200")),
    QSetting("whitebalance", "WB", listOf("auto", "daylight", "cloudy", "shade", "halogen")),
    QSetting("exposure", "EV", listOf("-6/3", "-3/3", "0", "3/3", "6/3")),
)

/**
 * Zero-scroll Lumix UDP MJPEG Live View viewfinder with Touch AF, live StudioHistogram,
 * Q-Menu exposure bottom sheet, 15x FocalDialWheel, and Shutter/Rec deck.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpticLiveViewScreen(
    requestWifi: () -> Unit,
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
    var streamJob by remember { mutableStateOf<Job?>(null) }
    var streamSession by remember { mutableStateOf<CameraSession?>(null) }
    var userStopped by remember { mutableStateOf(false) }
    val qValues = remember { mutableStateOf<Map<String, SettingResult>>(emptyMap()) }
    var qBusy by remember { mutableStateOf(false) }
    var qMessage by remember { mutableStateOf<String?>(null) }
    val connecting = session == null && (wifi.link == WifiLink.JOINING || wifi.link == WifiLink.PAIRING)

    LaunchedEffect(wifi.focalMm) {
        wifi.focalMm?.let { focalMm = it }
    }

    fun sendCmd(block: suspend (CameraSession) -> Unit) {
        val active = session ?: return
        scope.launch(Dispatchers.IO) { runCatching { block(active) } }
    }

    fun stopStream() {
        streaming = false
        streamJob?.cancel()
        streamJob = null
        receiver?.stop()
        receiver = null
        val target = streamSession ?: session
        streamSession = null
        // Detached: the composition scope may already be cancelled (tab switch / dispose).
        if (target != null) liveViewIo.launch { runCatching { target.client.stopStream() } }
    }

    fun startStream() {
        val active = session ?: return
        if (streaming) return
        streaming = true
        streamSession = active
        streamJob = scope.launch(Dispatchers.IO) {
            var rx: LumixLiveViewReceiver? = null
            try {
                active.ensureMode("rec")
                val slot = LatestFrameSlot()
                rx = LumixLiveViewReceiver(requestedPort = 0, bindSocket = active.bindSocket, onFrame = slot::offer)
                val port = rx.start()
                withContext(Dispatchers.Main) { receiver = rx }
                val r = active.client.startStream(port)
                if (!r.ok) error("startstream ${r.result}")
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
            } catch (e: Exception) {
                rx?.stop()
                if (e !is kotlinx.coroutines.CancellationException) {
                    runCatching { active.client.stopStream() }
                    withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
                        streaming = false
                        receiver = null
                        streamSession = null
                    }
                }
            }
        }
    }

    LaunchedEffect(session) {
        val s = session
        if (s == null) {
            if (streaming) stopStream()
            frame = null
        } else {
            if (streamSession != null && streamSession !== s) stopStream()
            if (!userStopped) startStream()
        }
    }

    fun readQ() {
        val active = session ?: return
        qBusy = true
        qMessage = null
        scope.launch(Dispatchers.IO) {
            val read = Q_SETTINGS.associate { q ->
                q.type to (runCatching { active.client.readSetting(q.type) }.getOrNull() ?: SettingResult(q.type, "err_io", null))
            }
            withContext(Dispatchers.Main) {
                qValues.value = read
                qBusy = false
            }
        }
    }

    DisposableEffect(streaming) {
        io.github.bakaakari.opticlink.CameraIdleGuard.viewing = streaming
        onDispose { io.github.bakaakari.opticlink.CameraIdleGuard.viewing = false }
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
                        text = when {
                            connecting -> stringResource(R.string.optic_live_connecting)
                            session == null -> stringResource(R.string.optic_live_no_wifi)
                            streaming -> stringResource(R.string.optic_live_connecting)
                            else -> "${focalMm}mm"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = OpticColors.TextSecondary,
                    )
                    if (session == null && !connecting) {
                        OpticActionButton(
                            text = stringResource(if (wifi.link == WifiLink.ERROR) R.string.optic_live_retry else R.string.optic_action_connect_wifi),
                            onClick = {
                                requestWifi()
                            },
                            height = 44.dp,
                            modifier = Modifier.fillMaxWidth(0.6f),
                        )
                    } else if (session != null && !streaming) {
                        OpticActionButton(
                            text = stringResource(R.string.optic_live_start),
                            onClick = { userStopped = false; startStream() },
                            height = 44.dp,
                            modifier = Modifier.fillMaxWidth(0.55f),
                        )
                    }
                }
            }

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
                        onClick = {
                            if (streaming) { userStopped = true; stopStream() } else { userStopped = false; startStream() }
                        },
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
                    onClick = { if (session != null) { showQMenu = true; readQ() } },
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TactileSurface(
                onClick = {
                    if (streaming) { userStopped = true; stopStream() } else { userStopped = false; startStream() }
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

            TactileSurface(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    sendCmd { it.ensureMode("rec"); it.client.capture() }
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

            TactileSurface(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    val recording = wifi.recording
                    sendCmd {
                        if (recording) it.client.videoRecStop() else { it.ensureMode("rec"); it.client.videoRecStart() }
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Q-MENU", style = MaterialTheme.typography.titleMedium, color = OpticColors.TextPrimary)
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = qMessage ?: if (qBusy) stringResource(R.string.optic_live_reading) else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = OpticColors.TextSecondary,
                        maxLines = 1,
                    )
                }
                val unconfirmed = stringResource(R.string.optic_live_unconfirmed)
                val appliedFmt = stringResource(R.string.optic_live_applied)
                val rejectedFmt = stringResource(R.string.optic_live_rejected)
                Q_SETTINGS.forEach { q ->
                    val current = qValues.value[q.type]
                    QMenuRow(
                        label = q.label,
                        values = q.values,
                        current = current?.value,
                        supported = current?.supported ?: true,
                        enabled = !qBusy && session != null,
                    ) { v ->
                        val active = session ?: return@QMenuRow
                        qBusy = true
                        scope.launch(Dispatchers.IO) {
                            val res = runCatching { active.client.applySetting(q.type, v) }
                                .getOrElse { SettingResult(q.type, it.message ?: "err_io", null) }
                            withContext(Dispatchers.Main) {
                                qValues.value = qValues.value + (q.type to res)
                                qBusy = false
                                qMessage = when {
                                    !res.ok -> rejectedFmt.format(q.label, res.result)
                                    res.value == null -> unconfirmed.format(q.label)
                                    else -> appliedFmt.format(q.label, res.value)
                                }
                            }
                        }
                    }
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
    current: String?,
    supported: Boolean,
    enabled: Boolean,
    onPick: (String) -> Unit,
) {
    val palette = LocalBrandPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
            Text(label, style = MaterialTheme.typography.labelSmall, color = OpticColors.TextMuted)
            Spacer(Modifier.weight(1f))
            Text(
                text = if (!supported) stringResource(R.string.optic_live_unsupported) else current?.uppercase() ?: "—",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (supported) palette.primary else OpticColors.TextMuted,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            values.forEach { v ->
                val active = supported && current != null && current.equals(v, ignoreCase = true)
                TactileSurface(
                    onClick = { onPick(v) },
                    enabled = enabled && supported,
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
                        color = when {
                            !supported -> OpticColors.TextMuted
                            active -> palette.primary
                            else -> OpticColors.TextPrimary
                        },
                    )
                }
            }
        }
    }
}
