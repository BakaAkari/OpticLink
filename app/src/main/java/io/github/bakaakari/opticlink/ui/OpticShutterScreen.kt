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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.protocol.LumixShootCaps
import io.github.bakaakari.lumixlink.protocol.ShutterEngine
import io.github.bakaakari.lumixlink.protocol.NdFilterMath
import io.github.bakaakari.lumixlink.protocol.ShutterIo
import io.github.bakaakari.lumixlink.protocol.ShutterPressSequencer
import io.github.bakaakari.lumixlink.protocol.ShutterTransport
import io.github.bakaakari.lumixlink.service.BleLink
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.MachinedShutterDial
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.shader.DeviceTilt
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pl.mwgo.ffsync.CameraLinkService
import pl.mwgo.ffsync.CameraPhotos
import pl.mwgo.ffsync.ShutterSequence
import androidx.compose.runtime.saveable.rememberSaveable

private enum class Advanced { NONE, INTERVAL, BULB, ND }

private const val STOP_HOLD_MS = 600L

/**
 * Minimal dark zero-scroll shutter deck. The dial is the fixed primary action; single + self-timer
 * is the default surface, Interval / Bulb / ND stay collapsed behind one compact row.
 * Lumix presses go through [ShutterPressSequencer] so BLE press/release can never reorder;
 * Only a deliberate shutter gesture arms the camera.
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
    val uiScope = rememberCoroutineScope()

    val lumixBle by LumixHub.ble.status.collectAsState()

    val fujiService = remember(fujiTick) { CameraLinkService.instance }
    val fujiReady = fujiService?.ready == true
    val fujiSeqState = remember(fujiTick) { fujiService?.sequenceState ?: ShutterSequence.State.Idle }

    var fujiBusy by remember { mutableStateOf(CameraPhotos.hasActiveTransfer) }
    LaunchedEffect(activeBrand) {
        while (activeBrand == CameraBrand.FUJIFILM) {
            fujiBusy = CameraPhotos.hasActiveTransfer
            delay(700)
        }
    }

    val lumixCaps = LumixShootCaps.of(
        bleReady = lumixBle.link == BleLink.READY,
        wifiReady = false,
    )
    val linked = when (activeBrand) {
        CameraBrand.FUJIFILM -> fujiReady
        CameraBrand.LUMIX -> lumixCaps.transport != ShutterTransport.NONE
    }
    val bulbSupported = activeBrand == CameraBrand.FUJIFILM || lumixCaps.bulb
    val holdSupported = activeBrand == CameraBrand.FUJIFILM || lumixCaps.holdPress
    val blocked = activeBrand == CameraBrand.FUJIFILM && fujiBusy

    var advanced by remember { mutableStateOf(Advanced.NONE) }
    var timerSec by remember { mutableIntStateOf(0) }
    var bulbSec by remember { mutableIntStateOf(15) }
    var intervalSec by remember { mutableIntStateOf(5) }
    var shotCount by remember { mutableIntStateOf(10) }
    var nd by rememberSaveable { mutableStateOf(NdRecipe()) }
    var editingNd by rememberSaveable { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    val tx3 = activeBrand == CameraBrand.LUMIX &&
        (LumixHub.activeCamera?.spec?.shortCode == "TX3" ||
            io.github.bakaakari.lumixlink.protocol.LumixCameraModel.identify(lumixBle.deviceName)?.shortCode == "TX3")
    val maxSeconds = if (tx3) 120 else ShutterEngine.MAX_EXPOSURE_SEC
    val ndResultSec = nd.seconds?.let { NdFilterMath.timedSeconds(it, maxSeconds) }
    val timed = advanced == Advanced.BULB || advanced == Advanced.ND
    val inRange = advanced != Advanced.ND || ndResultSec != null
    var bodySet by remember(advanced, activeBrand, tx3, linked, nd) { mutableStateOf(false) }
    val canStart = !timed || (bodySet && inRange)
    val setup = stringResource(when {
        tx3 -> R.string.optic_tx3_setup
        activeBrand == CameraBrand.FUJIFILM -> R.string.optic_fuji_setup
        else -> R.string.optic_other_setup
    })

    LaunchedEffect(bulbSupported) {
        if (!bulbSupported && (advanced == Advanced.BULB || advanced == Advanced.ND)) advanced = Advanced.NONE
    }

    val rejectedFmt = stringResource(R.string.optic_shoot_rejected)
    val currentRejectedFmt by rememberUpdatedState(rejectedFmt)

    val armLock = remember { Mutex() }
    var arming by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    suspend fun armRemote() = armLock.withLock {
        val ble = LumixHub.ble
        check(ble.isReady && (ble.status.value.remoteActive || ble.startRemote())) { "BLE" }
    }

    // Shutter I/O must outlive composition so a pending release is always delivered.
    val ioScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    val sequencer = remember {
        ShutterPressSequencer(
            scope = ioScope,
            io = object : ShutterIo {
                private var releaseNeeded = false
                override suspend fun down(): Boolean {
                    armRemote()
                    releaseNeeded = true
                    LumixHub.ble.shutterDown()
                    return true
                }

                override suspend fun up() {
                    if (releaseNeeded) {
                        LumixHub.ble.shutterUp()
                        releaseNeeded = false
                    }
                }
            },
            onError = { t -> uiScope.launch { failure = currentRejectedFmt.format(t.message ?: t.javaClass.simpleName) } },
        )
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
            shutter = { pressed -> if (pressed) sequencer.press() else sequencer.release() },
            gate = {
                if (LumixHub.ble.isReady) null
                else ShutterEngine.FinishReason.DISCONNECTED
            },
            onChange = { st ->
                lumixState = st
                LumixHub.shutterRunning = st is ShutterEngine.State.Running
            },
        )
    }

    LaunchedEffect(failure) {
        failure?.let {
            if (lumixDriver.running) lumixDriver.stop()
            notice = it
            failure = null
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (lumixDriver.running) lumixDriver.stop(ShutterEngine.FinishReason.USER_STOPPED)
            sequencer.release()
            mainHandler.removeCallbacksAndMessages(null)
            LumixHub.shutterRunning = false
            // Let the queued release drain before tearing the worker down.
            sequencer.close()
        }
    }

    val lumixRun = lumixState as? ShutterEngine.State.Running
    val fujiRun = fujiSeqState as? ShutterSequence.State.Running
    val isRunning = when (activeBrand) {
        CameraBrand.FUJIFILM -> fujiRun != null
        CameraBrand.LUMIX -> lumixRun != null
    }

    // Sequence guard: a link drop mid-series ends it cleanly instead of firing into the void.
    LaunchedEffect(linked, activeBrand) {
        if (!linked && activeBrand == CameraBrand.LUMIX && lumixDriver.running) {
            lumixDriver.stop(ShutterEngine.FinishReason.DISCONNECTED)
        }
    }

    // Tick so countdown text/progress move between engine phase callbacks.
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isRunning) {
        while (isRunning) { tick = SystemClock.elapsedRealtime(); delay(200) }
    }
    val liveLumix = if (tick >= 0L && lumixDriver.running) lumixDriver.state as? ShutterEngine.State.Running else null

    val remainingMs = liveLumix?.remainingMs ?: fujiRun?.remainingMs ?: 0L
    val phaseTotal = liveLumix?.phaseTotalMs ?: fujiRun?.phaseTotalMs ?: 0L
    val progress = if (isRunning && phaseTotal > 0) (1f - remainingMs.toFloat() / phaseTotal).coerceIn(0f, 1f) else 0f
    val isExposing = when (activeBrand) {
        CameraBrand.FUJIFILM -> fujiRun?.phase == ShutterSequence.Phase.EXPOSING
        CameraBrand.LUMIX -> lumixRun?.phase == ShutterEngine.Phase.EXPOSING
    }
    val shotsLabel = when (activeBrand) {
        CameraBrand.FUJIFILM -> fujiRun?.let { if (it.plan.mode == ShutterSequence.Mode.INTERVAL) "${it.shotIndex}/${it.plan.shotCount}" else null }
        CameraBrand.LUMIX -> lumixRun?.let { if (it.plan.mode == ShutterEngine.Mode.INTERVAL) "${it.shotIndex}/${it.plan.shotCount}" else null }
    }

    val finishText = when (activeBrand) {
        CameraBrand.LUMIX -> (lumixState as? ShutterEngine.State.Finished)?.let {
            if (it.mode == ShutterEngine.Mode.BULB && it.reason == ShutterEngine.FinishReason.COMPLETED) stringResource(R.string.optic_timer_ended)
            else when (it.reason) {
                ShutterEngine.FinishReason.COMPLETED -> stringResource(R.string.optic_shoot_done, it.shotsCompleted)
                ShutterEngine.FinishReason.USER_STOPPED -> stringResource(R.string.optic_shoot_stopped, it.shotsCompleted)
                ShutterEngine.FinishReason.DISCONNECTED -> stringResource(R.string.optic_shoot_link_lost, it.shotsCompleted)
            }
        }
        CameraBrand.FUJIFILM -> (fujiSeqState as? ShutterSequence.State.Finished)?.let {
            if (it.aborted) stringResource(R.string.optic_shoot_stopped, it.shotsCompleted)
            else if (it.mode == ShutterSequence.Mode.BULB) stringResource(R.string.optic_timer_ended)
            else stringResource(R.string.optic_shoot_done, it.shotsCompleted)
        }
    }

    val centerLabel = when {
        isRunning -> "${(remainingMs + 999L) / 1000L}s"
        advanced == Advanced.INTERVAL -> "${shotCount}×${intervalSec}s"
        advanced == Advanced.BULB -> formatDuration(bulbSec)
        advanced == Advanced.ND -> ndResultSec?.let { formatDuration(it) } ?: "—"
        timerSec > 0 -> "${timerSec}s"
        else -> stringResource(R.string.optic_shutter_fire)
    }
    val subLabel = when {
        !linked -> stringResource(R.string.optic_shutter_need_link)
        blocked -> stringResource(R.string.optic_shoot_fuji_busy)
        isRunning -> shotsLabel?.let { "$it · " }.orEmpty() + stringResource(R.string.optic_shoot_hold_to_stop)
        timed -> stringResource(R.string.optic_timed_release)
        advanced == Advanced.NONE && timerSec == 0 ->
            stringResource(if (holdSupported) R.string.optic_shoot_hold else R.string.optic_shoot_tap)
        else -> activeBrand.shortCode
    }

    fun plannedLumix(): ShutterEngine.Plan? = when (advanced) {
        Advanced.INTERVAL -> ShutterEngine.Plan(ShutterEngine.Mode.INTERVAL, intervalSec = intervalSec, shotCount = shotCount)
        Advanced.BULB -> if (lumixCaps.bulb) ShutterEngine.Plan(ShutterEngine.Mode.BULB, exposureSec = bulbSec) else null
        Advanced.ND -> ndResultSec?.let { ShutterEngine.Plan(ShutterEngine.Mode.BULB, exposureSec = it) }
        Advanced.NONE -> if (timerSec > 0) ShutterEngine.Plan(ShutterEngine.Mode.SELF_TIMER, delaySec = timerSec) else null
    }

    fun plannedFuji(): ShutterSequence.Plan? = when (advanced) {
        Advanced.INTERVAL -> ShutterSequence.Plan(ShutterSequence.Mode.INTERVAL, intervalSec = intervalSec, shotCount = shotCount)
        Advanced.BULB -> ShutterSequence.Plan(ShutterSequence.Mode.BULB, exposureSec = bulbSec)
        Advanced.ND -> ndResultSec?.let { ShutterSequence.Plan(ShutterSequence.Mode.BULB, exposureSec = it) }
        Advanced.NONE -> if (timerSec > 0) ShutterSequence.Plan(ShutterSequence.Mode.SELF_TIMER, delaySec = timerSec) else null
    }

    fun stopRun() {
        when (activeBrand) {
            CameraBrand.FUJIFILM -> CameraLinkService.instance?.stopSequence()
            CameraBrand.LUMIX -> lumixDriver.stop(ShutterEngine.FinishReason.USER_STOPPED)
        }
    }

    var pressAt by remember { mutableLongStateOf(0L) }
    var directPress by remember { mutableStateOf(false) }
    DisposableEffect(directPress, arming) {
        io.github.bakaakari.opticlink.CameraIdleGuard.pressing = directPress || arming
        onDispose { io.github.bakaakari.opticlink.CameraIdleGuard.pressing = false }
    }

    if (editingNd && !isRunning && !arming) {
        NdCalculatorPage(nd, tx3, maxSeconds, onCancel = { editingNd = false }) { recipe ->
            nd = recipe
            bodySet = false
            timerSec = 0
            advanced = Advanced.ND
            editingNd = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Status line
        Row(
            modifier = Modifier.fillMaxWidth().height(28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val dotColor = when {
                !linked -> OpticColors.TextMuted
                blocked -> OpticColors.Amber
                isRunning -> OpticColors.CrimsonBright
                else -> palette.primary
            }
            Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
            Text(
                text = "${activeBrand.shortCode} · BLE",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = OpticColors.TextSecondary,
            )
            Box(Modifier.weight(1f))
            val status = when {
                arming -> stringResource(R.string.optic_shoot_arming)
                blocked -> stringResource(R.string.optic_shoot_fuji_busy)
                notice != null -> notice
                timed && !isRunning && !inRange -> stringResource(R.string.optic_timer_range, maxSeconds)
                timed && !isRunning && !bodySet -> stringResource(R.string.optic_set_body)
                !isRunning && finishText != null -> finishText
                else -> null
            }
            if (status != null) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (blocked) OpticColors.AmberBright else OpticColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        LaunchedEffect(notice) { if (notice != null) { delay(3_500); notice = null } }

        // Primary action — fixed, never moves with panel content.
        Box(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            MachinedShutterDial(
                centerLabel = centerLabel,
                subLabel = subLabel,
                progress = progress,
                activeRun = isRunning,
                exposing = isExposing,
                enabled = linked && !blocked && !arming && (isRunning || canStart),
                tilt = tilt,
                onPressDown = {
                    if (!linked || blocked || (!isRunning && !canStart)) return@MachinedShutterDial
                    pressAt = SystemClock.elapsedRealtime()
                    if (isRunning) return@MachinedShutterDial
                    notice = null
                    val direct = when (activeBrand) {
                        CameraBrand.FUJIFILM -> plannedFuji() == null
                        CameraBrand.LUMIX -> plannedLumix() == null && advanced == Advanced.NONE
                    }
                    if (!direct) return@MachinedShutterDial
                    directPress = true
                    when (activeBrand) {
                        CameraBrand.FUJIFILM -> CameraLinkService.instance?.shutter(true)
                        CameraBrand.LUMIX -> sequencer.press()
                    }
                },
                onPressUp = { cancelled ->
                    if (directPress) {
                        directPress = false
                        when (activeBrand) {
                            CameraBrand.FUJIFILM -> CameraLinkService.instance?.shutter(false)
                            CameraBrand.LUMIX -> sequencer.release()
                        }
                        return@MachinedShutterDial
                    }
                    if (!linked || blocked || cancelled) return@MachinedShutterDial
                    val heldMs = SystemClock.elapsedRealtime() - pressAt
                    if (isRunning) {
                        // Guard: a stray tap must not abort a long series.
                        if (heldMs >= STOP_HOLD_MS) {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            stopRun()
                        }
                        return@MachinedShutterDial
                    }
                    when (activeBrand) {
                        CameraBrand.FUJIFILM -> plannedFuji()?.let {
                            if (CameraLinkService.instance?.startSequence(it) != true) notice = rejectedFmt.format("BLE")
                        }
                        CameraBrand.LUMIX -> plannedLumix()?.let { plan ->
                            if (arming || lumixDriver.running) return@MachinedShutterDial
                            arming = true
                            LumixHub.shutterRunning = true
                            uiScope.launch {
                                try {
                                    armRemote()
                                    coroutineContext.ensureActive()
                                    lumixDriver.start(plan)
                                } catch (e: Exception) {
                                    coroutineContext.ensureActive()
                                    notice = currentRejectedFmt.format(e.message ?: e.javaClass.simpleName)
                                } finally {
                                    arming = false
                                    LumixHub.shutterRunning = lumixDriver.running
                                }
                            }
                        }
                    }
                },
            )
        }

        // Fixed-height context panel keeps the dial anchored.
        Box(
            modifier = Modifier.fillMaxWidth().height(124.dp),
            contentAlignment = Alignment.Center,
        ) {
            val editable = !isRunning && !arming
            @Composable
            fun BodySetting() {
                PresetChip(
                    label = (if (bodySet) "✓  " else "○  ") + setup,
                    active = bodySet,
                    enabled = editable && inRange,
                    onClick = { bodySet = !bodySet },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            when (advanced) {
                Advanced.NONE -> Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        stringResource(R.string.optic_shoot_self_timer),
                        style = MaterialTheme.typography.labelMedium,
                        color = OpticColors.TextSecondary,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0, 2, 5, 10).forEach { s ->
                            PresetChip(
                                label = if (s == 0) stringResource(R.string.optic_shoot_timer_off) else "${s}s",
                                active = timerSec == s,
                                enabled = editable,
                                onClick = { timerSec = s },
                                modifier = Modifier.weight(1f),
                                tall = true,
                            )
                        }
                    }
                }
                Advanced.INTERVAL -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StepperChip("INT", "${intervalSec}s", editable,
                        { intervalSec = ShutterEngine.stepInterval(intervalSec, false).coerceAtMost(300) },
                        { intervalSec = ShutterEngine.stepInterval(intervalSec, true).coerceAtMost(300) },
                        Modifier.weight(1f))
                    StepperChip("SHOTS", "$shotCount", editable,
                        { shotCount = ShutterEngine.stepShots(shotCount, false).coerceAtLeast(2) },
                        { shotCount = ShutterEngine.stepShots(shotCount, true).coerceAtMost(999) },
                        Modifier.weight(1f))
                }
                Advanced.BULB -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(4, 15, 30, 60, 120).forEach { s ->
                            PresetChip(formatDuration(s), bulbSec == s, editable, { bulbSec = s }, Modifier.weight(1f), tall = true)
                        }
                    }
                    BodySetting()
                }
                Advanced.ND -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PresetChip(
                        label = nd.summary() + "   ·   " + stringResource(R.string.optic_nd_edit),
                        active = false, enabled = editable, onClick = { editingNd = true },
                        modifier = Modifier.fillMaxWidth(), tall = true,
                    )
                    BodySetting()
                }
            }
        }

        // Collapsed advanced modes.
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                Advanced.INTERVAL to stringResource(R.string.optic_shutter_interval),
                Advanced.BULB to stringResource(R.string.optic_shutter_bulb),
                Advanced.ND to stringResource(R.string.optic_shutter_nd),
            ).forEach { (mode, label) ->
                val supported = mode == Advanced.INTERVAL || bulbSupported
                val bulbHint = stringResource(R.string.optic_shoot_bulb_needs_ble)
                ModeToggle(
                    label = label,
                    active = advanced == mode,
                    enabled = !isRunning && !arming,
                    supported = supported,
                    onClick = {
                        if (!supported) notice = bulbHint
                        else if (mode == Advanced.ND && advanced != mode) editingNd = true
                        else {
                            timerSec = 0
                            advanced = if (advanced == mode) Advanced.NONE else mode
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ModeToggle(
    label: String,
    active: Boolean,
    enabled: Boolean,
    supported: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBrandPalette.current
    TactileSurface(
        onClick = onClick,
        enabled = enabled,
        cornerRadius = 12.dp,
        backgroundColor = if (active) palette.primary.copy(alpha = 0.16f) else Color.Transparent,
        borderColor = if (active) palette.primary else OpticColors.Border,
        modifier = modifier.height(36.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = when {
                !supported -> OpticColors.TextMuted.copy(alpha = 0.5f)
                active -> palette.primary
                else -> OpticColors.TextSecondary
            },
        )
    }
}

@Composable
private fun PresetChip(
    label: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tall: Boolean = false,
) {
    val palette = LocalBrandPalette.current
    TactileSurface(
        onClick = onClick,
        enabled = enabled,
        cornerRadius = 14.dp,
        backgroundColor = if (active) palette.primary.copy(alpha = 0.2f) else OpticColors.SurfaceElevated,
        borderColor = if (active) palette.primary else OpticColors.Border,
        modifier = modifier.height(if (tall) 52.dp else 32.dp),
    ) {
        Text(
            text = label,
            style = (if (tall) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelSmall)
                .copy(fontWeight = FontWeight.SemiBold),
            color = if (active) palette.primary else OpticColors.TextPrimary,
            maxLines = 1,
        )
    }
}

@Composable
private fun StepperChip(
    label: String,
    value: String,
    enabled: Boolean,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .height(56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(OpticColors.SurfaceElevated)
            .border(0.8.dp, OpticColors.Border, RoundedCornerShape(14.dp))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TactileSurface(onClick = onMinus, enabled = enabled, cornerRadius = 10.dp, backgroundColor = OpticColors.Surface, modifier = Modifier.size(38.dp)) {
            Text("−", style = MaterialTheme.typography.titleMedium, color = OpticColors.TextPrimary)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = OpticColors.TextMuted)
            Text(value, style = MaterialTheme.typography.titleMedium, color = OpticColors.TextPrimary)
        }
        TactileSurface(onClick = onPlus, enabled = enabled, cornerRadius = 10.dp, backgroundColor = OpticColors.Surface, modifier = Modifier.size(38.dp)) {
            Text("+", style = MaterialTheme.typography.titleMedium, color = OpticColors.TextPrimary)
        }
    }
}

private fun formatDuration(sec: Int): String = when {
    sec >= 60 && sec % 60 == 0 -> "${sec / 60}m"
    sec >= 60 -> "${sec / 60}m${sec % 60}s"
    else -> "${sec}s"
}
