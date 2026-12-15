package io.github.bakaakari.opticlink.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.WifiLink
import io.github.bakaakari.lumixlink.protocol.ShutterEngine
import io.github.bakaakari.lumixlink.service.BleLink
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.ExpressiveSegmentedControl
import io.github.bakaakari.opticlink.design.components.MachinedShutterDial
import io.github.bakaakari.opticlink.design.components.OpticActionButton
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.shader.DeviceTilt
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import pl.mwgo.ffsync.CameraLinkService
import pl.mwgo.ffsync.ShutterSequence
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Unified Brand-Adaptive Precision Shutter Deck (Single / Timer / Bulb / Interval / ND Calc).
 * Drives Fujifilm BLE via [CameraLinkService] or Lumix BLE/Wi-Fi via [ShutterEngine].
 * Strictly zero vertical scroll.
 */
@Composable
fun OpticShutterScreen(
    activeBrand: CameraBrand,
    fujiTick: Int,
    tilt: DeviceTilt,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBrandPalette.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val lumixBle by LumixHub.ble.status.collectAsState()
    val lumixWifi by LumixHub.wifi.collectAsState()
    val lumixSession by LumixHub.session.collectAsState()

    val fujiService = remember(fujiTick) { CameraLinkService.instance }
    val fujiReady = fujiService?.ready == true
    val fujiSeqState = remember(fujiTick) { fujiService?.sequenceState ?: ShutterSequence.State.Idle }

    val lumixBleReady = lumixBle.link == BleLink.READY
    val lumixWifiReady = lumixWifi.link == WifiLink.CONNECTED && lumixSession != null
    val linked = when (activeBrand) {
        CameraBrand.FUJIFILM -> fujiReady
        CameraBrand.LUMIX -> lumixBleReady || lumixWifiReady
        CameraBrand.USB_CARD -> false
    }

    var modeIndex by remember { mutableIntStateOf(0) }
    var timerSec by remember { mutableIntStateOf(2) }
    var bulbSec by remember { mutableIntStateOf(15) }
    var intervalSec by remember { mutableIntStateOf(5) }
    var shotCount by remember { mutableIntStateOf(10) }

    var ndBaseIndex by remember { mutableIntStateOf(3) }
    var ndStops by remember { mutableIntStateOf(10) }
    val baseChoices = remember {
        listOf(
            "1/500" to (1.0 / 500.0),
            "1/250" to (1.0 / 250.0),
            "1/125" to (1.0 / 125.0),
            "1/60" to (1.0 / 60.0),
            "1/15" to (1.0 / 15.0),
            "1/4" to 0.25,
            "1s" to 1.0,
        )
    }
    val ndStopChoices = remember { listOf(3, 6, 10, 15) }
    val ndResultSec = remember(ndBaseIndex, ndStops) {
        (baseChoices[ndBaseIndex].second * 2.0.pow(ndStops)).roundToInt().coerceAtLeast(1)
    }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var lumixState by remember { mutableStateOf<ShutterEngine.State>(ShutterEngine.State.Idle) }
    val lumixDriver = remember {
        ShutterEngine.Driver(
            clock = object : ShutterEngine.Clock {
                override fun now(): Long = SystemClock.elapsedRealtime()
                override fun schedule(delayMs: Long, task: () -> Unit) {
                    mainHandler.postDelayed(task, delayMs)
                }
                override fun cancelAll() = mainHandler.removeCallbacksAndMessages(null)
            },
            shutter = { pressed ->
                scope.launch(Dispatchers.IO) {
                    if (LumixHub.ble.isReady) {
                        if (pressed) {
                            if (!LumixHub.ble.status.value.remoteActive) LumixHub.ble.startRemote()
                            LumixHub.ble.shutterDown()
                        } else {
                            LumixHub.ble.shutterUp()
                        }
                    } else if (pressed) {
                        LumixHub.session.value?.client?.capture()
                    }
                }
            },
            gate = {
                if (LumixHub.ble.isReady || LumixHub.session.value != null) null
                else ShutterEngine.FinishReason.DISCONNECTED
            },
            onChange = { st ->
                lumixState = st
                LumixHub.shutterRunning = st is ShutterEngine.State.Running
            },
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            if (lumixDriver.running) lumixDriver.stop(ShutterEngine.FinishReason.USER_STOPPED)
            mainHandler.removeCallbacksAndMessages(null)
        }
    }

    val isRunning = when (activeBrand) {
        CameraBrand.FUJIFILM -> fujiSeqState is ShutterSequence.State.Running
        CameraBrand.LUMIX -> lumixState is ShutterEngine.State.Running
        CameraBrand.USB_CARD -> false
    }
    val isExposing = when (activeBrand) {
        CameraBrand.FUJIFILM -> (fujiSeqState as? ShutterSequence.State.Running)?.phase == ShutterSequence.Phase.EXPOSING
        CameraBrand.LUMIX -> (lumixState as? ShutterEngine.State.Running)?.phase == ShutterEngine.Phase.EXPOSING
        CameraBrand.USB_CARD -> false
    }
    val progress = when (activeBrand) {
        CameraBrand.FUJIFILM -> {
            val r = fujiSeqState as? ShutterSequence.State.Running
            if (r != null && r.phaseTotalMs > 0) (1f - r.remainingMs.toFloat() / r.phaseTotalMs).coerceIn(0f, 1f) else 0f
        }
        CameraBrand.LUMIX -> {
            val r = lumixState as? ShutterEngine.State.Running
            if (r != null && r.phaseTotalMs > 0) (1f - r.remainingMs.toFloat() / r.phaseTotalMs).coerceIn(0f, 1f) else 0f
        }
        CameraBrand.USB_CARD -> 0f
    }

    val centerLabel = when {
        isRunning && activeBrand == CameraBrand.FUJIFILM -> {
            val r = fujiSeqState as ShutterSequence.State.Running
            "${(r.remainingMs / 1000L) + 1}s"
        }
        isRunning && activeBrand == CameraBrand.LUMIX -> {
            val r = lumixState as ShutterEngine.State.Running
            "${(r.remainingMs / 1000L) + 1}s"
        }
        modeIndex == 0 -> stringResource(R.string.optic_shutter_fire)
        modeIndex == 1 -> "${timerSec}s"
        modeIndex == 2 -> "${bulbSec}s"
        else -> "${shotCount}×${intervalSec}s"
    }
    val subLabel = when {
        !linked -> stringResource(R.string.optic_shutter_need_link)
        isRunning -> stringResource(R.string.optic_shutter_stop)
        modeIndex == 0 -> stringResource(R.string.optic_shutter_ready)
        else -> activeBrand.shortCode
    }

    fun triggerSequenceOrSingle() {
        if (!linked) return
        if (activeBrand == CameraBrand.FUJIFILM) {
            val svc = CameraLinkService.instance ?: return
            if (isRunning) {
                svc.stopSequence()
                return
            }
            val plan = when (modeIndex) {
                1 -> ShutterSequence.Plan(ShutterSequence.Mode.SELF_TIMER, delaySec = timerSec)
                2 -> ShutterSequence.Plan(ShutterSequence.Mode.BULB, exposureSec = bulbSec)
                3 -> ShutterSequence.Plan(ShutterSequence.Mode.INTERVAL, intervalSec = intervalSec, shotCount = shotCount)
                else -> null
            }
            if (plan != null) svc.startSequence(plan)
        } else if (activeBrand == CameraBrand.LUMIX) {
            if (isRunning) {
                lumixDriver.stop(ShutterEngine.FinishReason.USER_STOPPED)
                return
            }
            val plan = when (modeIndex) {
                1 -> ShutterEngine.Plan(ShutterEngine.Mode.SELF_TIMER, delaySec = timerSec)
                2 -> ShutterEngine.Plan(ShutterEngine.Mode.BULB, exposureSec = bulbSec)
                3 -> ShutterEngine.Plan(ShutterEngine.Mode.INTERVAL, intervalSec = intervalSec, shotCount = shotCount)
                else -> null
            }
            if (plan != null) lumixDriver.start(plan)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ExpressiveSegmentedControl(
            options = listOf(
                stringResource(R.string.optic_shutter_single),
                stringResource(R.string.optic_shutter_timer),
                stringResource(R.string.optic_shutter_bulb),
                stringResource(R.string.optic_shutter_interval),
                stringResource(R.string.optic_shutter_nd),
            ),
            selectedIndex = modeIndex,
            onSelect = { if (!isRunning) modeIndex = it },
        )

        if (modeIndex == 4) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 14.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(OpticColors.Surface)
                    .border(0.8.dp, OpticColors.Border, RoundedCornerShape(24.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "ND${2.0.pow(ndStops).roundToInt()}",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.primary,
                    )
                    Text(
                        text = formatDuration(ndResultSec),
                        style = MaterialTheme.typography.displayLarge,
                        color = OpticColors.TextPrimary,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.optic_shutter_nd_base), style = MaterialTheme.typography.labelSmall, color = OpticColors.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        baseChoices.forEachIndexed { idx, (label, _) ->
                            PresetChip(
                                label = label,
                                active = ndBaseIndex == idx,
                                onClick = { ndBaseIndex = idx },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    Text(stringResource(R.string.optic_shutter_nd_stops), style = MaterialTheme.typography.labelSmall, color = OpticColors.TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        ndStopChoices.forEach { s ->
                            PresetChip(
                                label = "${s}EV",
                                active = ndStops == s,
                                onClick = { ndStops = s },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                OpticActionButton(
                    text = "${stringResource(R.string.optic_shutter_nd_apply)} (${formatDuration(ndResultSec)})",
                    onClick = {
                        bulbSec = ndResultSec.coerceIn(1, 3600)
                        modeIndex = 2
                    },
                    height = 50.dp,
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                MachinedShutterDial(
                    centerLabel = centerLabel,
                    subLabel = subLabel,
                    progress = progress,
                    activeRun = isRunning,
                    exposing = isExposing,
                    enabled = linked,
                    tilt = tilt,
                    onPressDown = {
                        if (!linked) return@MachinedShutterDial
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        if (modeIndex == 0 && !isRunning) {
                            if (activeBrand == CameraBrand.FUJIFILM) {
                                CameraLinkService.instance?.shutter(true)
                            } else if (activeBrand == CameraBrand.LUMIX) {
                                scope.launch(Dispatchers.IO) {
                                    if (LumixHub.ble.isReady) {
                                        if (!LumixHub.ble.status.value.remoteActive) LumixHub.ble.startRemote()
                                        LumixHub.ble.shutterDown()
                                    } else {
                                        LumixHub.session.value?.client?.capture()
                                    }
                                }
                            }
                        } else {
                            triggerSequenceOrSingle()
                        }
                    },
                    onPressUp = { _ ->
                        if (modeIndex == 0 && !isRunning && linked) {
                            if (activeBrand == CameraBrand.FUJIFILM) {
                                CameraLinkService.instance?.shutter(false)
                            } else if (activeBrand == CameraBrand.LUMIX && LumixHub.ble.isReady) {
                                scope.launch(Dispatchers.IO) { LumixHub.ble.shutterUp() }
                            }
                        }
                    },
                )
            }

            when (modeIndex) {
                0 -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TelemetryChip(
                            text = if (linked) "${activeBrand.shortCode} READY" else stringResource(R.string.optic_shutter_need_link),
                            color = if (linked) palette.primary else OpticColors.TextMuted,
                        )
                    }
                }
                1 -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(2, 5, 10, 30).forEach { s ->
                            PresetChip("${s}s", timerSec == s, { timerSec = s }, Modifier.weight(1f))
                        }
                    }
                }
                2 -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(4, 15, 30, 60, 120).forEach { s ->
                            PresetChip(formatDuration(s), bulbSec == s, { bulbSec = s }, Modifier.weight(1f))
                        }
                    }
                }
                3 -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StepperChip("INT", "${intervalSec}s", { intervalSec = (intervalSec - 1).coerceAtLeast(2) }, { intervalSec = (intervalSec + 1).coerceAtMost(300) }, Modifier.weight(1f))
                        StepperChip("SHOTS", "$shotCount", { shotCount = (shotCount - 5).coerceAtLeast(2) }, { shotCount = (shotCount + 5).coerceAtMost(999) }, Modifier.weight(1f))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun PresetChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBrandPalette.current
    TactileSurface(
        onClick = onClick,
        cornerRadius = 14.dp,
        backgroundColor = if (active) palette.primary.copy(alpha = 0.2f) else OpticColors.SurfaceElevated,
        borderColor = if (active) palette.primary else OpticColors.Border,
        modifier = modifier.height(44.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (active) palette.primary else OpticColors.TextPrimary,
        )
    }
}

@Composable
private fun StepperChip(
    label: String,
    value: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .height(46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(OpticColors.SurfaceElevated)
            .border(0.8.dp, OpticColors.Border, RoundedCornerShape(14.dp))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TactileSurface(onClick = onMinus, cornerRadius = 10.dp, backgroundColor = OpticColors.Surface, modifier = Modifier.size(32.dp)) {
            Text("−", style = MaterialTheme.typography.titleMedium, color = OpticColors.TextPrimary)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = OpticColors.TextMuted)
            Text(value, style = MaterialTheme.typography.labelLarge, color = OpticColors.TextPrimary)
        }
        TactileSurface(onClick = onPlus, cornerRadius = 10.dp, backgroundColor = OpticColors.Surface, modifier = Modifier.size(32.dp)) {
            Text("+", style = MaterialTheme.typography.titleMedium, color = OpticColors.TextPrimary)
        }
    }
}

private fun formatDuration(sec: Int): String = when {
    sec >= 60 && sec % 60 == 0 -> "${sec / 60}m"
    sec >= 60 -> "${sec / 60}m${sec % 60}s"
    else -> "${sec}s"
}
