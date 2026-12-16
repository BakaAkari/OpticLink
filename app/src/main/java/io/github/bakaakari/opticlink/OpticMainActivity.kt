package io.github.bakaakari.opticlink

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.WifiLink
import io.github.bakaakari.lumixlink.protocol.LumixQrParser
import io.github.bakaakari.lumixlink.service.BleLink
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.api.CameraLinkPhase
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.StatusPill
import io.github.bakaakari.opticlink.design.shader.rememberDeviceTilt
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import io.github.bakaakari.opticlink.design.theme.OpticLinkTheme
import io.github.bakaakari.opticlink.ui.GarageSwitcherSheet
import io.github.bakaakari.opticlink.ui.OpticGalleryScreen
import io.github.bakaakari.opticlink.ui.ImportedPhotoEditorPicker
import io.github.bakaakari.opticlink.ui.ManualLumixWifiDialog
import io.github.bakaakari.opticlink.ui.BodyChoice
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.activity.compose.BackHandler
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import pl.mwgo.ffsync.FujifilmCamera
import pl.mwgo.ffsync.scanAwake
import io.github.bakaakari.opticlink.ui.OpticLiveViewScreen
import io.github.bakaakari.opticlink.ui.OpticSettingsScreen
import io.github.bakaakari.opticlink.ui.OpticShutterScreen
import io.github.bakaakari.opticlink.ui.QrScannerActivity
import pl.mwgo.ffsync.CameraLinkService
import pl.mwgo.ffsync.CameraPhotos
import pl.mwgo.ffsync.CameraStatus
import pl.mwgo.ffsync.OpticFujiRoutes
import pl.mwgo.ffsync.Prefs as FujiPrefs
import pl.mwgo.ffsync.ui.SettingsController

class OpticMainActivity : ComponentActivity() {

    private lateinit var fujiController: SettingsController
    private val foreground = mutableStateOf(false)
    private val fujiTickState = mutableIntStateOf(0)
    private val pendingRouteTab = mutableStateOf<String?>(null)
    private var pendingBleAction: (() -> Unit)? = null

    private val blePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        fujiController.onResume(autoScanNearby = false)
        fujiTickState.intValue++
        val action = pendingBleAction
        pendingBleAction = null
        val granted = results.values.all { it } || LumixHub.ble.hasPermissions()
        if (!granted) {
            Toast.makeText(this, R.string.optic_bt_permission_required, Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        if (!isBluetoothEnabled()) {
            Toast.makeText(this, R.string.optic_bt_turn_on, Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        action?.invoke()
    }

    private val qrScannerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode != RESULT_OK) return@registerForActivityResult
        val raw = res.data?.getStringExtra(QrScannerActivity.EXTRA_QR_RAW)?.trim().orEmpty()
        if (raw.isEmpty()) return@registerForActivityResult

        val creds = LumixQrParser.parse(raw)
        if (creds == null) {
            Toast.makeText(
                this,
                getString(R.string.optic_qr_unrecognized, "—"),
                Toast.LENGTH_LONG,
            ).show()
            return@registerForActivityResult
        }

        lifecycleScope.launch {
            if (!OpticCoordinator.prepareSwitch(CameraBrand.LUMIX, null)) {
                Toast.makeText(this@OpticMainActivity, getString(R.string.optic_viewer_busy), Toast.LENGTH_SHORT).show()
                return@launch
            }
            OpticCoordinator.selectBrand(CameraBrand.LUMIX)
            OpticCoordinator.prepareWifiFor(CameraBrand.LUMIX)
            val host = creds.host ?: LumixHub.prefs.lastHost
            LumixHub.manualWifi(creds.ssid, creds.password, host)
            pendingRouteTab.value = "live"
            Toast.makeText(
                this@OpticMainActivity,
                getString(R.string.optic_qr_connecting, creds.ssid),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun isBluetoothEnabled(): Boolean {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        return adapter != null && adapter.isEnabled
    }

    private fun runWithBlePermission(action: () -> Unit) {
        if (!LumixHub.ble.hasPermissions()) {
            pendingBleAction = action
            val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            blePermissionLauncher.launch(perms)
            return
        }
        if (!isBluetoothEnabled()) {
            Toast.makeText(this, R.string.optic_bt_turn_on, Toast.LENGTH_SHORT).show()
            return
        }
        action()
    }

    private fun launchLumixQrScanner() {
        qrScannerLauncher.launch(Intent(this, QrScannerActivity::class.java))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        fujiController = SettingsController(this) {
            fujiTickState.intValue++
        }
        consumeRouteIntent(intent)

        setContent {
            val activeBrand by OpticCoordinator.activeBrand.collectAsState()
            val fujiTick by fujiTickState
            val routeTab by pendingRouteTab

            OpticLinkTheme(brand = activeBrand) {
                OpticStudioShell(
                    foreground = foreground.value,
                    activeBrand = activeBrand,
                    fujiTick = fujiTick,
                    fujiController = fujiController,
                    routeTab = routeTab,
                    onRouteConsumed = { pendingRouteTab.value = null },
                    onRunWithBle = { action -> runWithBlePermission(action) },
                    onScanLumixQr = { launchLumixQrScanner() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeRouteIntent(intent)
    }

    private fun consumeRouteIntent(intent: Intent?) {
        val tab = intent?.getStringExtra(OpticFujiRoutes.EXTRA_TAB)
        if (!tab.isNullOrBlank()) {
            pendingRouteTab.value = tab
        }
    }

    override fun onResume() {
        super.onResume()
        foreground.value = true
        fujiController.onResume(autoScanNearby = false)
        CameraLinkService.onChange = { fujiTickState.intValue++ }
        CameraLinkService.onSequenceChange = { fujiTickState.intValue++ }
        CameraPhotos.held = true
        CameraPhotos.onChange = { fujiTickState.intValue++ }
        fujiTickState.intValue++
    }

    override fun onPause() {
        foreground.value = false
        super.onPause()
        fujiController.onPause()
        CameraLinkService.onChange = null
        CameraLinkService.onSequenceChange = null
        CameraPhotos.held = false
        CameraPhotos.onChange = null
    }

    override fun onDestroy() {
        super.onDestroy()
        fujiController.onDestroy()
    }
}

private enum class OpticTab(val routeKey: String) {
    GALLERY("gallery"),
    LIVE("live"),
    SHUTTER("shutter"),
    SETTINGS("settings"),
}

@Composable
private fun OpticStudioShell(
    foreground: Boolean,
    activeBrand: CameraBrand,
    fujiTick: Int,
    fujiController: SettingsController,
    routeTab: String?,
    onRouteConsumed: () -> Unit,
    onRunWithBle: (() -> Unit) -> Unit,
    onScanLumixQr: () -> Unit,
) {
    val context = LocalContext.current

    val palette = LocalBrandPalette.current
    val tilt = rememberDeviceTilt()


    val lumixBle by LumixHub.ble.status.collectAsState()
    val lumixWifi by LumixHub.wifi.collectAsState()
    val fujiPrefs = remember(fujiTick) { FujiPrefs(context) }
    val fujiStatus = remember(fujiTick) { CameraStatus.current(context, fujiPrefs) }

    val linkPhase = when (activeBrand) {
        CameraBrand.FUJIFILM -> when (fujiStatus) {
            CameraStatus.WIFI -> CameraLinkPhase.WIFI_CONNECTED
            CameraStatus.BLUETOOTH -> CameraLinkPhase.BLE_READY
            CameraStatus.CONNECTING -> CameraLinkPhase.WIFI_JOINING
            CameraStatus.SEARCHING -> CameraLinkPhase.SEARCHING
            CameraStatus.FAILED -> CameraLinkPhase.ERROR
            else -> CameraLinkPhase.OFFLINE
        }
        CameraBrand.LUMIX -> when {
            lumixWifi.link == WifiLink.CONNECTED -> CameraLinkPhase.WIFI_CONNECTED
            lumixWifi.link in setOf(WifiLink.JOINING, WifiLink.PAIRING) -> CameraLinkPhase.WIFI_JOINING
            lumixBle.link == BleLink.READY -> CameraLinkPhase.BLE_READY
            lumixBle.link in setOf(BleLink.SCANNING, BleLink.CONNECTING, BleLink.HANDSHAKE) -> CameraLinkPhase.SEARCHING
            lumixBle.link == BleLink.ERROR || lumixWifi.link == WifiLink.ERROR -> CameraLinkPhase.ERROR
            else -> CameraLinkPhase.OFFLINE
        }
    }

    val statusText = when {
        linkPhase == CameraLinkPhase.WIFI_CONNECTED -> stringResource(R.string.optic_state_wifi)
        linkPhase == CameraLinkPhase.BLE_READY -> stringResource(R.string.optic_state_ble)
        linkPhase.isBusy -> stringResource(R.string.optic_state_connecting)
        linkPhase == CameraLinkPhase.ERROR -> stringResource(R.string.optic_state_error)
        else -> stringResource(R.string.optic_state_offline)
    }

    val statusDot = when {
        linkPhase == CameraLinkPhase.WIFI_CONNECTED -> palette.primary
        linkPhase == CameraLinkPhase.BLE_READY -> OpticColors.Emerald
        linkPhase.isBusy -> OpticColors.Amber
        linkPhase == CameraLinkPhase.ERROR -> OpticColors.CrimsonBright
        else -> OpticColors.TextMuted
    }

    val activeBodyShort = when (activeBrand) {
        CameraBrand.FUJIFILM -> fujiPrefs.cameraName.ifBlank { "FUJIFILM" }
        CameraBrand.LUMIX -> LumixHub.activeCamera?.name?.ifBlank { "LUMIX" } ?: "LUMIX"
    }

    val zh = context.resources.configuration.locales[0].language == "zh"
    fun t(c: String, e: String) = if (zh) c else e
    val scope = rememberCoroutineScope()
    val lumix = activeBrand == CameraBrand.LUMIX
    val profiles by LumixHub.cameras.collectAsState()
    val activeId by LumixHub.activeCameraId.collectAsState()
    val current = if (lumix) "lumix:" + activeId.orEmpty() else "fuji:" + fujiPrefs.cameraAddress
    val known = if (lumix) profiles.isNotEmpty() else fujiPrefs.cameraAddress.isNotBlank()
    val canShoot = if (lumix) lumixBle.link == BleLink.READY && !LumixHub.ble.isInPairingMode
        else CameraLinkService.instance?.ready == true
    val hasAny = profiles.isNotEmpty() || fujiPrefs.cameraAddress.isNotBlank() || remember(fujiTick) { FujifilmCamera.pairedCameras(context).isNotEmpty() }
    var tab by rememberSaveable { mutableStateOf(OpticTab.SHUTTER) }
    var previous by rememberSaveable { mutableStateOf(OpticTab.SHUTTER) }
    var garage by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    var switchJob by remember { mutableStateOf<Job?>(null) }
    var targetName by remember { mutableStateOf("") }
    var issue by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var proceed by remember { mutableStateOf<(() -> Unit)?>(null) }
    var editingImports by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val dl by LumixHub.downloads.state.collectAsState()
    val busyText = t("请先结束当前拍摄或传输","Finish the current capture or transfer first")
    fun openPicker(scan: Boolean = !hasAny) { search = scan; garage = true }
    fun ask(message: String, action: () -> Unit) {
        prompt = message
        proceed = action
    }
    var capturing by remember { mutableStateOf(false) }
    DisposableEffect(capturing) {
        CameraIdleGuard.capturing = capturing
        onDispose { CameraIdleGuard.capturing = false }
    }
    fun guarded(action: () -> Unit) {
        if (capturing) return
        when {
            lumixWifi.recording -> issue = busyText
            LumixHub.shutterRunning -> issue = t("请先在遥控页停止拍摄序列","Stop the shutter sequence first")
            OpticCoordinator.busy() -> ask(t("切换将停止正在进行的传输或拍摄。已完成的文件会保留。","Switching will stop the current transfer or capture. Completed files will be kept.")) {
                scope.launch {
                    switching = true
                    val ok = try { OpticCoordinator.stopAndWait() } finally { switching = false }
                    if (ok) action() else issue = busyText
                }
            }
            tab == OpticTab.LIVE -> ask(t("切换将结束实时取景。","Switching will end live view."), action)
            else -> action()
        }
    }
    var pendingFujiAlbum by remember(activeBrand, fujiPrefs.cameraAddress) { mutableStateOf(false) }
    LaunchedEffect(pendingFujiAlbum) {
        if (!pendingFujiAlbum) return@LaunchedEffect
        val ready = withTimeoutOrNull(20_000L) {
            while (CameraLinkService.instance?.ready != true) delay(100)
            true
        }
        pendingFujiAlbum = false
        if (ready == true && activeBrand == CameraBrand.FUJIFILM && !switching) {
            CameraPhotos.connect(context)
        } else {
            CameraIdleGuard.release()
            issue = t("未连接相册，请打开相机后重试","Could not connect. Turn on the camera and try again.")
        }
    }
    var discovery by remember { mutableStateOf<Job?>(null) }
    var wifiTarget by remember(current, foreground) { mutableStateOf<OpticTab?>(null) }
    LaunchedEffect(current, foreground, switching) {
        if (!foreground || switching || !known || tab != OpticTab.SHUTTER || garage || manual ||
            CameraIdleGuard.paused(current) || linkPhase.isBusy || canShoot || CameraPhotos.active ||
            LumixHub.session.value != null || OpticCoordinator.busy()) return@LaunchedEffect
        val job = currentCoroutineContext()[Job]
        discovery = job
        fun allowed() = job?.isActive == true && !garage && !manual && !switching &&
            !CameraIdleGuard.paused(current) && proceed == null && !OpticCoordinator.busy() &&
            (context as? android.app.Activity)?.hasWindowFocus() == true &&
            OpticCoordinator.activeBrand.value == activeBrand
        try {
            val host = context as? android.app.Activity ?: return@LaunchedEffect
            withTimeoutOrNull(1500L) { while (!host.hasWindowFocus()) delay(40) }
            if (!allowed()) return@LaunchedEffect
            if (lumix) {
                val camera = LumixHub.activeCamera ?: return@LaunchedEffect
                val serial = camera.serial ?: return@LaunchedEffect
                if (!camera.paired || !LumixHub.ble.isBluetoothReady()) return@LaunchedEffect
                LumixHub.ble.linkIfAwake(serial) {
                    allowed() && LumixHub.activeCamera?.id == camera.id && LumixHub.session.value == null &&
                        LumixHub.wifi.value.link !in setOf(WifiLink.JOINING, WifiLink.PAIRING)
                }
            } else {
                val address = fujiPrefs.cameraAddress
                if (FujifilmCamera.scanAwake(context, address) && allowed() &&
                    address == fujiPrefs.cameraAddress && !CameraLinkService.running && !CameraPhotos.active) {
                    fujiPrefs.cameraEnabled = true
                    CameraLinkService.start(context, scannedBody = address)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Discovery is optional. Manual connection stays available. */ }
        finally { if (discovery === job) discovery = null }
    }
    fun requestWifi(once: String?) {
        if (switching || linkPhase.isBusy || OpticCoordinator.busy()) { issue = busyText; return }
        val detail = if (once == null)
            t("连接可能唤醒相机。请先打开机身，确认本次连接 Wi-Fi。","Connecting may wake the camera. Turn it on before joining Wi-Fi.")
        else t("连接可能唤醒相机。请先打开机身，待导入文件同步完成后自动断开。","Connecting may wake the camera. Turn it on first. Disconnect after sync.")
        val ready = canShoot
        fun join() {
            CameraIdleGuard.resumeBody(current)
            CameraIdleGuard.syncOnce(once)
            OpticCoordinator.prepareWifiFor(activeBrand)
            if (lumix) LumixHub.connectWifi(onNeedManualOrQr = { manual = true }, requireReady = ready)
            else if (CameraLinkService.instance?.ready == true) CameraPhotos.connect(context)
            else onRunWithBle {
                fujiPrefs.cameraEnabled = true
                if (CameraLinkService.start(context)) pendingFujiAlbum = true
                else issue = t("蓝牙连接失败","Bluetooth connection failed")
            }
        }
        if (ready) { wifiTarget = null; join() } else {
            discovery?.cancel()
            wifiTarget = null
            ask(detail, ::join)
        }
    }
    LaunchedEffect(wifiTarget, tab, canShoot, foreground, switching) {
        val target = wifiTarget ?: return@LaunchedEffect
        if (target != tab || switching || !foreground || CameraIdleGuard.paused(current)) {
            wifiTarget = null
        } else if (canShoot) {
            wifiTarget = null
            if (!CameraPhotos.active && LumixHub.session.value == null) requestWifi(null)
        }
    }
    fun navigate(next: OpticTab, userEntry: Boolean = false) {
        if (capturing) return
        if (switching || tab == next) return
        val change = {
            if (next == OpticTab.SETTINGS) previous = if (tab == OpticTab.LIVE) OpticTab.SHUTTER else tab
            if (next != OpticTab.GALLERY) editingImports = false
            tab = next
            wifiTarget = next.takeIf { userEntry && (it == OpticTab.LIVE || it == OpticTab.GALLERY) &&
                (canShoot || discovery?.isActive == true || linkPhase.isBusy) }
        }
        when {
            LumixHub.shutterRunning -> issue = busyText
            tab == OpticTab.LIVE && lumixWifi.link == WifiLink.CONNECTED -> ask(t("停止实时取景并继续？","Stop live view and continue?"), change)
            next == OpticTab.LIVE && OpticCoordinator.busy() -> issue = busyText
            next == OpticTab.GALLERY && CameraLinkService.currentSequenceState() is pl.mwgo.ffsync.ShutterSequence.State.Running -> issue = busyText
            else -> change()
        }
    }
    fun choose(d: BodyChoice) {
        if (switching) return
        if (d.id == current && !d.newDevice) { garage = false; return }
        garage = false
        guarded {
            pendingFujiAlbum = false
            discovery?.cancel()
            switchJob = scope.launch {
                switching = true
                targetName = d.name
                val prior = FujiPrefs(context)
                val priorFuji = prior.cameraAddress
                val priorName = prior.cameraName
                val priorEnabled = prior.cameraEnabled
                val priorLumix = LumixHub.activeCamera?.id
                var started = false
                var completed = false
                try {
                    if (tab == OpticTab.LIVE || tab == OpticTab.SETTINGS) tab = OpticTab.SHUTTER
                    if (!OpticCoordinator.prepareSwitch(d.brand, d.key)) { issue = busyText; return@launch }
                    started = true
                    CameraIdleGuard.syncOnce(null)
                    // Selecting a saved body never authorizes a radio connection.
                    val ready = if (!d.newDevice) {
                        if (d.brand == CameraBrand.LUMIX) {
                            LumixHub.selectCamera(d.key)
                            LumixHub.activeCamera?.id == d.key
                        } else {
                            FujifilmCamera.switchCamera(context, d.key, d.name)
                            fujiController.refresh()
                            prior.cameraAddress.equals(d.key, true)
                        }
                    } else withTimeoutOrNull(60000L) {
                        if (d.brand == CameraBrand.FUJIFILM) {
                            val hit = d.nearbyFuji ?: return@withTimeoutOrNull false
                            fujiController.pairNearby(hit)
                            snapshotFlow { fujiController.state.bondingAddress }.first { it == null }
                            fujiController.refresh()
                            prior.cameraAddress.equals(hit.address, true)
                        } else {
                            LumixHub.ble.clearError()
                            LumixHub.connectSelected(d.serial, d.name, d.key.takeIf { it.startsWith("ble:") }?.removePrefix("ble:"), newDevice = true)
                        }
                    }
                    if (ready != true) {
                        issue = t("未能确认相机连接，请检查机身电源和配对状态。","Check camera power and pairing, then retry.")
                        return@launch
                    }
                    OpticCoordinator.selectBrand(d.brand)
                    completed = true
                    editingImports = false
                    revision++
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    issue = t("未能连接所选相机，请重试。","Unable to connect to this camera. Try again.")
                } finally {
                    if (started && !completed) {
                        if (d.brand == CameraBrand.LUMIX) {
                            LumixHub.cancelConnect()
                            if (priorLumix != null && priorLumix != LumixHub.activeCamera?.id) LumixHub.selectCamera(priorLumix)
                        } else if (prior.cameraAddress != priorFuji && priorFuji.isNotBlank()) {
                            prior.cameraEnabled = priorEnabled
                            FujifilmCamera.switchCamera(context, priorFuji, priorName, enable = priorEnabled)
                            fujiController.refresh()
                        }
                    }
                    targetName = ""
                    switching = false
                }
            }
        }
    }
    // Only an explicit switch to the BLE remote should release an album session.
    val wifiSession by LumixHub.session.collectAsState()
    LaunchedEffect(routeTab) {
        if (routeTab != null) {
            val next = OpticTab.entries.firstOrNull { it.routeKey == routeTab } ?: OpticTab.SHUTTER
            navigate(if (next == OpticTab.LIVE && !lumix) OpticTab.SHUTTER else next)
            onRouteConsumed()
        }
    }
    LaunchedEffect(activeBrand) {
        if (!lumix && tab == OpticTab.LIVE) tab = OpticTab.SHUTTER
    }
    BackHandler(enabled = tab != OpticTab.SHUTTER || switching) {
        if (!switching && editingImports) editingImports = false
        else if (!switching) navigate(if (tab == OpticTab.SETTINGS) previous else OpticTab.SHUTTER)
    }
    val onAlbum = tab == OpticTab.GALLERY
    val settings = tab == OpticTab.SETTINGS
    val title = if (switching) targetName else if (settings) t("设置","Settings") else if (!known) t("选择相机","Choose camera")
        else OpticCoordinator.label(current, activeBodyShort)
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 760
    Row(Modifier.fillMaxSize().background(OpticColors.Bg).safeDrawingPadding()) {
        if (wide && !settings) {
            Column(Modifier.width(238.dp).fillMaxHeight().background(OpticColors.Surface).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("OpticLink", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(t("我的相机","My cameras"), color = OpticColors.TextSecondary)
                val saved = remember(fujiTick, profiles, activeId, garage) { OpticCoordinator.allPairedDevices() }
                saved.filter { it.id == current || !OpticCoordinator.hidden(it.id) }.sortedByDescending { it.id == current }.take(3).forEach { device ->
                    val isCurrent = device.id == current
                    TextButton(enabled = !switching, onClick = {
                        choose(BodyChoice(device.brand, device.addressOrSsid, device.displayName,
                            profiles.find { it.id == device.addressOrSsid }?.serial))
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (isCurrent) "✓  " else "") + OpticCoordinator.label(device.id, device.displayName),
                            color = if (isCurrent) palette.primaryBright else OpticColors.TextPrimary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                OutlinedButton(enabled = !switching, onClick = { openPicker(true) }) { Text(t("＋ 添加相机","Add camera")) }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(enabled = !switching, onClick = { if (settings) navigate(previous) else openPicker() }, modifier = Modifier.weight(1f)) {
                    Text(if (settings) "‹  $title" else title, Modifier.weight(1f), color = OpticColors.TextPrimary,
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!settings) Icon(OpticIcons.ChevronDown, null, Modifier.size(18.dp))

                }
                StatusPill(if (switching) t("连接中","Connecting") else statusText, if (switching) OpticColors.Amber else statusDot, pulsing = linkPhase.isBusy)
                if (!settings) IconButton(enabled = !switching, onClick = { navigate(OpticTab.SETTINGS) }) {
                    Icon(OpticIcons.Sliders, t("设置","Settings"), tint = OpticColors.TextPrimary)
                }
            }
            if (!switching && lumix && !settings && !onAlbum && (known || canShoot)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.Center) {
                    listOf(OpticTab.SHUTTER to t("遥控","Remote"), OpticTab.LIVE to t("取景","Live view")).forEach { (item, label) ->
                        TextButton(onClick = { navigate(item, userEntry = true) }) {
                            Text(label, color = if (tab == item) palette.primaryBright else OpticColors.TextSecondary,
                                fontWeight = if (tab == item) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
            }
            val idleSeconds by CameraIdleGuard.warning.collectAsState()
            if (idleSeconds > 0) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    TextButton(onClick = { CameraIdleGuard.touch() }) {
                        Text(t("${idleSeconds} 秒后断开 · 继续使用","Disconnecting in ${idleSeconds}s · Keep using"))
                    }
                    TextButton(onClick = { guarded { pendingFujiAlbum = false; CameraIdleGuard.release() } }) { Text(t("断开","Disconnect")) }
                }
            }
            if ((dl.active || CameraPhotos.hasActiveTransfer) && !onAlbum)
                TextButton(onClick = { navigate(OpticTab.GALLERY) }, modifier = Modifier.fillMaxWidth()) {
                    Text(t("正在导入 · 查看进度","Importing · View progress"))
                }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                key(current, revision) {
                    val albumState = rememberSaveableStateHolder()
                    when {
                        switching -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Text(t("正在准备连接…","Preparing connection…"))
                            if (switchJob?.isActive == true && fujiController.state.bondingAddress == null) {
                                TextButton(onClick = { switchJob?.cancel() }) { Text(t("取消切换","Cancel")) }
                            }
                        }
                        settings -> OpticSettingsScreen(activeBrand, fujiTick, fujiController)
                        onAlbum && editingImports -> Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                            TextButton(onClick = { editingImports = false }) { Text(t("‹  返回相机相册", "‹  Camera album")) }
                            ImportedPhotoEditorPicker(fujiTick, Modifier.weight(1f))
                        }
                        onAlbum -> albumState.SaveableStateProvider("album") {
                            OpticGalleryScreen(activeBrand, fujiTick,
                                requestWifi = ::requestWifi,
                                onEditImports = { editingImports = true },
                                onChooseCamera = if (known) null else ({ openPicker() }))
                        }
                        tab == OpticTab.LIVE && lumix -> OpticLiveViewScreen(requestWifi = { requestWifi(null) })
                        lumix && wifiSession != null -> Column(
                            Modifier.align(Alignment.Center).fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Text(t("Wi-Fi 单拍", "Wi-Fi single shot"), color = OpticColors.TextSecondary)
                            FilledIconButton(
                                modifier = Modifier.size(96.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = OpticColors.TextPrimary, contentColor = OpticColors.Void),
                                enabled = !capturing && !dl.active,
                                onClick = {
                                    val active = wifiSession ?: return@FilledIconButton
                                    if (capturing || OpticCoordinator.busy()) {
                                        issue = busyText
                                        return@FilledIconButton
                                    }
                                    capturing = true
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) {
                                                active.ensureMode("rec")
                                                check(LumixHub.session.value === active && active.client.capture().ok)
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            issue = t("相机未确认拍摄，请检查机身状态","Capture unconfirmed. Check the camera.")
                                        } finally {
                                            capturing = false
                                        }
                                    }
                                }
                            ) {
                                if (capturing) CircularProgressIndicator(Modifier.size(28.dp))
                                else Icon(OpticIcons.Shutter, t("拍摄","Capture"), Modifier.size(44.dp))
                            }
                            TextButton(enabled = !capturing && !dl.active, onClick = {
                                guarded {
                                    scope.launch {
                                        switching = true
                                        try {
                                            LumixHub.releaseWifiOnly().join()
                                            OpticCoordinator.connection.releaseWifi(activeBrand)
                                            LumixHub.bleOnly()
                                        } finally { switching = false }
                                    }
                                }
                            }) { Text(t("断开 Wi-Fi，使用蓝牙快门线","Disconnect Wi-Fi for BLE remote")) }
                        }
                        canShoot && (lumix || !CameraPhotos.active) -> OpticShutterScreen(activeBrand = activeBrand, fujiTick = fujiTick, tilt = tilt)
                        else -> Column(Modifier.align(Alignment.Center).widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 26.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Icon(OpticIcons.Camera, null, Modifier.size(62.dp), tint = palette.primaryBright)
                            Text(if (!hasAny) t("找到你的相机","Find your camera") else title, style = MaterialTheme.typography.headlineSmall)
                            Text(when {
                                linkPhase.isBusy -> t("正在连接，保持相机开机","Connecting · Keep the camera on")
                                lumix && lumixWifi.link == WifiLink.ERROR -> lumixWifi.detail ?: statusText
                                lumix && lumixBle.link == BleLink.ERROR -> lumixBle.detail ?: statusText
                                !lumix && CameraPhotos.active -> t("相册正在使用相机连接","Camera album is active")
                                !hasAny -> t("打开相机配对模式，查找附近的富士和松下相机。","Enable pairing on your FUJIFILM or LUMIX camera.")
                                else -> t("请先打开机身，再连接蓝牙快门线。","Turn on the camera to start shooting.")
                            }, color = OpticColors.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Button(onClick = {
                                if (!known) openPicker()
                                else if (!lumix && CameraPhotos.active) guarded { CameraPhotos.close(); OpticCoordinator.connection.releaseWifi(activeBrand); CameraLinkService.start(context) }
                                else ask(t("蓝牙连接可能唤醒相机。请先打开机身，允许本次连接？","Bluetooth may wake the camera. Turn it on first. Connect now?")) {
                                    discovery?.cancel()
                                    CameraIdleGuard.resumeBody(current)
                                    onRunWithBle {
                                    if (lumix && LumixHub.activeCamera?.serial == null) openPicker(true)
                                    else if (lumix && LumixHub.ble.isInPairingMode) openPicker(true)
                                    else if (lumix) LumixHub.bleOnly(targetName = LumixHub.activeCamera?.name)
                                    else { fujiPrefs.cameraEnabled = true; CameraLinkService.start(context) }
                                    }
                                }
                            }, modifier = Modifier.fillMaxWidth().height(52.dp), enabled = !linkPhase.isBusy) {
                                Text(when {
                                    !known -> t("查找相机","Find cameras")
                                    !lumix && CameraPhotos.active -> t("断开 Wi-Fi，使用蓝牙快门线","Disconnect Wi-Fi for BLE remote")
                                    else -> t("连接遥控","Connect remote")
                                })
                            }
                            TextButton(onClick = { if (linkPhase.isBusy && lumix) { discovery?.cancel(); LumixHub.cancelConnect() } else openPicker() }) {
                                Text(if (linkPhase.isBusy && lumix) t("取消连接","Cancel connection") else t("切换或添加相机","Switch or add camera"))
                            }
                        }
                    }
                }
            }
            if (!settings) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
                listOf(OpticTab.SHUTTER to t("拍摄","Shoot"), OpticTab.GALLERY to t("相册","Album")).forEach { (item,label) ->
                    val active = (item == OpticTab.GALLERY) == onAlbum
                    TextButton(onClick = {
                        if (!switching) {
                            if (item == OpticTab.GALLERY) editingImports = false
                            navigate(item, userEntry = true)
                        }
                    }, modifier = Modifier.weight(1f).height(52.dp).background(if (active) OpticColors.SurfaceElevated else OpticColors.Bg,
                        androidx.compose.foundation.shape.CircleShape)) {
                        val color = if (active) OpticColors.TextPrimary else OpticColors.TextSecondary
                        Icon(if (item == OpticTab.GALLERY) OpticIcons.Gallery else OpticIcons.Shutter, null, tint = color)
                        Spacer(Modifier.width(10.dp))
                        Text(label, color = color, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
    if (garage) GarageSwitcherSheet(current, fujiController, fujiTick, search, onRunWithBle,
        dismiss = { garage = false },
        select = { device ->
            if (!device.newDevice) choose(device) else onRunWithBle { choose(device) }
        },
        manual = { garage = false; manual = true },
        qr = { garage = false; guarded(onScanLumixQr) },
        settings = { garage = false; navigate(OpticTab.SETTINGS) },
        disconnect = {
            garage = false
            guarded {
                if (tab != OpticTab.GALLERY) tab = OpticTab.SHUTTER
                pendingFujiAlbum = false
                discovery?.cancel()
                wifiTarget = null
                CameraIdleGuard.release()
            }
        },
        power = {
            garage = false
            if (OpticCoordinator.busy()) issue = busyText
            else ask(t("关闭当前相机？","Power off the current camera?")) { LumixHub.powerOffCamera() }
        })
    if (manual) ManualLumixWifiDialog(onDismiss = { manual = false }, onScanQr = { manual = false; guarded(onScanLumixQr) },
        onConnect = { ssid, pass, host ->
            manual = false
            guarded {
                scope.launch {
                    if (OpticCoordinator.prepareSwitch(CameraBrand.LUMIX, null)) {
                        OpticCoordinator.prepareWifiFor(CameraBrand.LUMIX)
                        if (tab != OpticTab.GALLERY || editingImports) tab = OpticTab.LIVE
                        LumixHub.manualWifi(ssid, pass, host)
                    } else issue = busyText
                }
            }
        })
    if (issue.isNotEmpty() || proceed != null) AlertDialog(onDismissRequest = { issue = ""; proceed = null },
        text = { Text(issue.ifEmpty { prompt }) },
        confirmButton = { TextButton(onClick = {
            val action = proceed
            proceed = null
            issue = ""
            action?.invoke()
        }) { Text(if (proceed == null) t("知道了","OK") else t("继续","Continue")) } },
        dismissButton = { if (proceed != null) TextButton(onClick = { proceed = null }) { Text(t("取消","Cancel")) } })
}
