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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.WifiLink
import io.github.bakaakari.lumixlink.protocol.LumixQrParser
import io.github.bakaakari.lumixlink.service.BleLink
import io.github.bakaakari.lumixlink.service.SdCardImporter as LumixSdImporter
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.api.CameraLinkPhase
import io.github.bakaakari.opticlink.design.components.FloatingGlassNavBar
import io.github.bakaakari.opticlink.design.components.NavItemSpec
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.StatusPill
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.shader.obsidianShaderBackground
import io.github.bakaakari.opticlink.design.shader.rememberDeviceTilt
import io.github.bakaakari.opticlink.design.shader.rememberShaderTime
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import io.github.bakaakari.opticlink.design.theme.OpticLinkTheme
import io.github.bakaakari.opticlink.design.theme.OpticMotion
import io.github.bakaakari.opticlink.ui.GarageSwitcherSheet
import io.github.bakaakari.opticlink.ui.OpticGalleryScreen
import io.github.bakaakari.opticlink.ui.OpticHubScreen
import io.github.bakaakari.opticlink.ui.OpticLiveViewScreen
import io.github.bakaakari.opticlink.ui.OpticSettingsScreen
import io.github.bakaakari.opticlink.ui.OpticShutterScreen
import io.github.bakaakari.opticlink.ui.QrScannerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.mwgo.ffsync.CameraLinkService
import pl.mwgo.ffsync.CameraPhotos
import pl.mwgo.ffsync.CameraStatus
import pl.mwgo.ffsync.OpticFujiRoutes
import pl.mwgo.ffsync.Prefs as FujiPrefs
import pl.mwgo.ffsync.SdCardImporter as FujiSdImporter
import pl.mwgo.ffsync.ui.SettingsController

class OpticMainActivity : ComponentActivity() {

    private lateinit var fujiController: SettingsController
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
        LumixHub.log.add("QR scanned: ${raw.take(80)}")

        val creds = LumixQrParser.parse(raw)
        if (creds == null) {
            Toast.makeText(
                this,
                getString(R.string.optic_qr_unrecognized, raw.take(40)),
                Toast.LENGTH_LONG,
            ).show()
            return@registerForActivityResult
        }

        OpticCoordinator.selectBrand(CameraBrand.LUMIX)
        OpticCoordinator.prepareWifiFor(CameraBrand.LUMIX)
        val host = creds.host ?: LumixHub.prefs.lastHost
        LumixHub.manualWifi(creds.ssid, creds.password, host)
        pendingRouteTab.value = "hub"
        Toast.makeText(
            this,
            getString(R.string.optic_qr_connecting, creds.ssid),
            Toast.LENGTH_SHORT,
        ).show()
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

    private val sdTreePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val activeBrand = OpticCoordinator.activeBrand.value
        if (activeBrand == CameraBrand.LUMIX) {
            Toast.makeText(this, R.string.optic_sd_scanning, Toast.LENGTH_SHORT).show()
            lifecycleScope.launch(Dispatchers.IO) {
                val importer = LumixSdImporter(applicationContext, LumixHub.prefs) { LumixHub.log.add(it) }
                val res = runCatching {
                    val entries = importer.scan(uri)
                    importer.import(entries) { _, _, _ -> }
                }.getOrNull()
                withContext(Dispatchers.Main) {
                    fujiTickState.intValue++
                    if (res != null) {
                        Toast.makeText(
                            this@OpticMainActivity,
                            getString(R.string.optic_sd_done, res.first, res.second),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        } else {
            FujiSdImporter.importTree(this, uri) { res ->
                fujiTickState.intValue++
                Toast.makeText(
                    this,
                    getString(R.string.optic_sd_done, res.imported, res.skipped),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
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
                    activeBrand = activeBrand,
                    fujiTick = fujiTick,
                    fujiController = fujiController,
                    routeTab = routeTab,
                    onRouteConsumed = { pendingRouteTab.value = null },
                    onSelectBrand = { OpticCoordinator.selectBrand(it) },
                    onImportSdCard = { sdTreePicker.launch(null) },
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
        fujiController.onResume(autoScanNearby = false)
        CameraLinkService.onChange = { fujiTickState.intValue++ }
        CameraLinkService.onSequenceChange = { fujiTickState.intValue++ }
        CameraPhotos.onChange = { fujiTickState.intValue++ }
        FujiSdImporter.onChange = { fujiTickState.intValue++ }
        FujiSdImporter.onProgress = { fujiTickState.intValue++ }
        fujiTickState.intValue++
        // Immediately detect if user just joined a LUMIX camera Wi-Fi in Android system settings
        LumixHub.refreshDetectedCameraWifi()
        if (OpticCoordinator.activeBrand.value == CameraBrand.LUMIX) {
            LumixHub.prewarmBleIfPaired()
        }
    }

    override fun onPause() {
        super.onPause()
        fujiController.onPause()
        CameraLinkService.onChange = null
        CameraLinkService.onSequenceChange = null
        CameraPhotos.onChange = null
        FujiSdImporter.onChange = null
        FujiSdImporter.onProgress = null
    }

    override fun onDestroy() {
        super.onDestroy()
        fujiController.onDestroy()
    }
}

private enum class OpticTab(val routeKey: String) {
    HUB("hub"),
    GALLERY("gallery"),
    LIVE("live"),
    SHUTTER("shutter"),
    SETTINGS("settings"),
}

@Composable
private fun OpticStudioShell(
    activeBrand: CameraBrand,
    fujiTick: Int,
    fujiController: SettingsController,
    routeTab: String?,
    onRouteConsumed: () -> Unit,
    onSelectBrand: (CameraBrand) -> Unit,
    onImportSdCard: () -> Unit,
    onRunWithBle: (() -> Unit) -> Unit,
    onScanLumixQr: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val palette = LocalBrandPalette.current
    val tilt = rememberDeviceTilt()
    val time by rememberShaderTime()

    val lumixBle by LumixHub.ble.status.collectAsState()
    val lumixWifi by LumixHub.wifi.collectAsState()
    val fujiPrefs = remember(fujiTick) { FujiPrefs(context) }
    val fujiStatus = remember(fujiTick) { CameraStatus.current(context, fujiPrefs) }

    var prevBleLink by remember { mutableStateOf(BleLink.OFF) }
    LaunchedEffect(lumixBle.link) {
        if (lumixBle.link == BleLink.READY && prevBleLink != BleLink.READY) {
            val name = lumixBle.deviceName ?: lumixBle.ssid ?: "LUMIX"
            Toast.makeText(
                context,
                resources.getString(R.string.optic_lumix_ble_connected_toast, name),
                Toast.LENGTH_SHORT,
            ).show()
        }
        prevBleLink = lumixBle.link
    }

    val tabs = remember(activeBrand) {
        when (activeBrand) {
            CameraBrand.FUJIFILM -> listOf(OpticTab.HUB, OpticTab.GALLERY, OpticTab.SHUTTER, OpticTab.SETTINGS)
            CameraBrand.LUMIX -> listOf(OpticTab.HUB, OpticTab.GALLERY, OpticTab.LIVE, OpticTab.SHUTTER, OpticTab.SETTINGS)
            CameraBrand.USB_CARD -> listOf(OpticTab.HUB, OpticTab.GALLERY, OpticTab.SETTINGS)
        }
    }

    var currentTab by remember { mutableStateOf(OpticTab.HUB) }
    var showGarage by remember { mutableStateOf(false) }
    var manualLumixWifiSignal by remember { mutableIntStateOf(0) }

    LaunchedEffect(lumixWifi.link, lumixWifi.detail) {
        if (lumixWifi.link == WifiLink.ERROR && !lumixWifi.detail.isNullOrBlank() && currentTab != OpticTab.HUB) {
            Toast.makeText(
                context,
                resources.getString(R.string.optic_lumix_link_failed, lumixWifi.detail),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    LaunchedEffect(lumixBle.link, lumixBle.detail) {
        if (lumixBle.link == BleLink.ERROR && !lumixBle.detail.isNullOrBlank() && currentTab != OpticTab.HUB) {
            val detail = lumixBle.detail
            val msg = if (detail.equals("not found", ignoreCase = true)) {
                resources.getString(R.string.optic_lumix_not_found)
            } else {
                resources.getString(R.string.optic_lumix_link_failed, detail)
            }
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(activeBrand) {
        if (currentTab !in tabs) currentTab = OpticTab.HUB
    }

    LaunchedEffect(routeTab) {
        if (routeTab != null) {
            val match = tabs.firstOrNull { it.routeKey == routeTab }
            if (match != null) currentTab = match
            onRouteConsumed()
        }
    }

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
        CameraBrand.USB_CARD -> CameraLinkPhase.BLE_READY
    }

    val statusText = when {
        activeBrand == CameraBrand.USB_CARD -> stringResource(R.string.optic_state_usb_ready)
        linkPhase == CameraLinkPhase.WIFI_CONNECTED -> stringResource(R.string.optic_state_wifi)
        linkPhase == CameraLinkPhase.BLE_READY -> stringResource(R.string.optic_state_ble)
        linkPhase.isBusy -> stringResource(R.string.optic_state_connecting)
        linkPhase == CameraLinkPhase.ERROR -> stringResource(R.string.optic_state_error)
        else -> stringResource(R.string.optic_state_offline)
    }

    val statusDot = when {
        activeBrand == CameraBrand.USB_CARD -> OpticColors.Amber
        linkPhase == CameraLinkPhase.WIFI_CONNECTED -> palette.primary
        linkPhase == CameraLinkPhase.BLE_READY -> OpticColors.Emerald
        linkPhase.isBusy -> OpticColors.Amber
        linkPhase == CameraLinkPhase.ERROR -> OpticColors.CrimsonBright
        else -> OpticColors.TextMuted
    }

    val activeBodyShort = when (activeBrand) {
        CameraBrand.FUJIFILM -> fujiPrefs.cameraName.ifBlank { "FUJIFILM" }
        CameraBrand.LUMIX -> LumixHub.activeCamera?.name?.ifBlank { "LUMIX" } ?: "LUMIX"
        CameraBrand.USB_CARD -> "USB-C SD"
    }

    val navSpecs = tabs.map { tab ->
        when (tab) {
            OpticTab.HUB -> NavItemSpec(
                id = tab.routeKey,
                label = stringResource(if (activeBrand == CameraBrand.USB_CARD) R.string.optic_tab_reader else R.string.optic_tab_hub),
                icon = if (activeBrand == CameraBrand.USB_CARD) OpticIcons.SdCard else OpticIcons.Camera,
            )
            OpticTab.GALLERY -> NavItemSpec(tab.routeKey, stringResource(R.string.optic_tab_gallery), OpticIcons.Gallery)
            OpticTab.LIVE -> NavItemSpec(tab.routeKey, stringResource(R.string.optic_tab_live), OpticIcons.Viewfinder)
            OpticTab.SHUTTER -> NavItemSpec(tab.routeKey, stringResource(R.string.optic_tab_shutter), OpticIcons.Shutter)
            OpticTab.SETTINGS -> NavItemSpec(tab.routeKey, stringResource(R.string.optic_tab_settings), OpticIcons.Sliders)
        }
    }

    val selectedIndex = tabs.indexOf(currentTab).coerceAtLeast(0)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .obsidianShaderBackground(
                accent = if (linkPhase.isLinked) palette.primary else palette.secondary,
                intensity = if (linkPhase.isLinked) 0.92f else 0.55f,
                tilt = tilt,
                time = time,
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // Minimal Industrial Top Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TactileSurface(
                    onClick = { showGarage = true },
                    cornerRadius = 16.dp,
                    backgroundColor = OpticColors.Glass,
                    borderColor = palette.primary.copy(alpha = 0.35f),
                    modifier = Modifier.height(38.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(palette.primary),
                        )
                        Text(
                            text = activeBodyShort,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = OpticColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            imageVector = OpticIcons.ChevronDown,
                            contentDescription = null,
                            tint = OpticColors.TextMuted,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }

                Spacer(Modifier.weight(1f))

                StatusPill(
                    text = statusText,
                    dotColor = statusDot,
                    pulsing = linkPhase.isBusy || linkPhase == CameraLinkPhase.WIFI_CONNECTED,
                )
            }

            // Main Viewport Content (zero vertical scroll on Hub / Live / Shutter / Settings)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(bottom = if (currentTab == OpticTab.GALLERY) 0.dp else 92.dp),
            ) {
                AnimatedContent(
                    targetState = currentTab,
                    transitionSpec = {
                        fadeIn(OpticMotion.effectsFast()) togetherWith fadeOut(OpticMotion.effectsFast())
                    },
                    label = "opticTabContent",
                ) { tab ->
                    when (tab) {
                        OpticTab.HUB -> OpticHubScreen(
                            activeBrand = activeBrand,
                            fujiTick = fujiTick,
                            tilt = tilt,
                            time = time,
                            openLumixManualWifiSignal = manualLumixWifiSignal,
                            onOpenGarage = { showGarage = true },
                            onOpenGallery = { currentTab = OpticTab.GALLERY },
                            onOpenLiveView = { if (OpticTab.LIVE in tabs) currentTab = OpticTab.LIVE },
                            onImportSdCard = onImportSdCard,
                            onPairFujifilm = {
                                currentTab = OpticTab.SETTINGS
                                fujiController.toggleNearbyScan()
                            },
                            onRunWithBle = onRunWithBle,
                            onScanLumixQr = onScanLumixQr,
                        )

                        OpticTab.GALLERY -> OpticGalleryScreen(
                            activeBrand = activeBrand,
                            fujiTick = fujiTick,
                            onImportSdCard = onImportSdCard,
                            onOpenLumixManualWifi = {
                                currentTab = OpticTab.HUB
                                manualLumixWifiSignal++
                            },
                        )

                        OpticTab.LIVE -> OpticLiveViewScreen(
                            onOpenLumixManualWifi = {
                                currentTab = OpticTab.HUB
                                manualLumixWifiSignal++
                            },
                        )

                        OpticTab.SHUTTER -> OpticShutterScreen(
                            activeBrand = activeBrand,
                            fujiTick = fujiTick,
                            tilt = tilt,
                        )

                        OpticTab.SETTINGS -> OpticSettingsScreen(
                            activeBrand = activeBrand,
                            fujiTick = fujiTick,
                            fujiController = fujiController,
                            onSelectBrand = onSelectBrand,
                            onRunWithBle = onRunWithBle,
                        )
                    }
                }
            }
        }

        // Floating Liquid Glass Navigation Bar
        FloatingGlassNavBar(
            items = navSpecs,
            selectedIndex = selectedIndex,
            onSelect = { idx -> currentTab = tabs[idx] },
            tilt = tilt,
            time = time,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    if (showGarage) {
        GarageSwitcherSheet(
            activeBrand = activeBrand,
            onDismiss = { showGarage = false },
            onSelectBrand = onSelectBrand,
            onPairFujifilm = {
                currentTab = OpticTab.SETTINGS
                fujiController.toggleNearbyScan()
            },
            onPairLumix = { serial, name ->
                onRunWithBle {
                    LumixHub.ble.clearError()
                    LumixHub.bleOnly(targetSerial = serial, targetName = name)
                }
            },
            onOpenLumixManualWifi = {
                currentTab = OpticTab.HUB
                manualLumixWifiSignal++
            },
            onScanLumixQr = onScanLumixQr,
            onRunWithBle = onRunWithBle,
        )
    }
}
