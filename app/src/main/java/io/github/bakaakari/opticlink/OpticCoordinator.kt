package io.github.bakaakari.opticlink

import android.content.Context
import android.content.SharedPreferences
import io.github.bakaakari.lumixlink.LumixDriver
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.protocol.LumixCameraModel
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.api.CameraStatusSnapshot
import io.github.bakaakari.opticlink.api.ConnectionCoordinator
import io.github.bakaakari.opticlink.api.UnifiedCameraDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import pl.mwgo.ffsync.CameraLinkService
import pl.mwgo.ffsync.CameraModel
import pl.mwgo.ffsync.FujifilmCamera
import pl.mwgo.ffsync.FujifilmDriver
import pl.mwgo.ffsync.Prefs as FujiPrefs

/**
 * Process-wide multi-brand coordinator for Optic Link.
 * Owns active brand selection, cross-brand SoftAP arbitration via [ConnectionCoordinator],
 * and unified paired-camera listing across Fujifilm and Panasonic Lumix ecosystems.
 */
object OpticCoordinator {
    private const val PREF_FILE = "optic_link_prefs"
    private const val KEY_ACTIVE_BRAND = "active_brand"

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    val connection = ConnectionCoordinator()
    lateinit var fujiDriver: FujifilmDriver; private set
    lateinit var lumixDriver: LumixDriver; private set

    private val _activeBrand = MutableStateFlow(CameraBrand.FUJIFILM)
    val activeBrand: StateFlow<CameraBrand> = _activeBrand

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        fujiDriver = FujifilmDriver(appContext)
        lumixDriver = LumixDriver(appContext)
        connection.register(fujiDriver)
        connection.register(lumixDriver)

        val saved = prefs.getString(KEY_ACTIVE_BRAND, null)
        val initial = if (saved != null) {
            CameraBrand.fromId(saved)
        } else {
            // Default to whichever brand already has a paired camera, else Fujifilm
            val fujiPaired = FujiPrefs(appContext).cameraAddress.isNotEmpty()
            val lumixPaired = LumixHub.cameras.value.isNotEmpty()
            when {
                fujiPaired -> CameraBrand.FUJIFILM
                lumixPaired -> CameraBrand.LUMIX
                else -> CameraBrand.FUJIFILM
            }
        }
        _activeBrand.value = initial
        connection.selectBrand(initial)
    }

    fun selectBrand(brand: CameraBrand) {
        if (_activeBrand.value == brand) return
        connection.selectBrand(brand)
        _activeBrand.value = brand
        prefs.edit().putString(KEY_ACTIVE_BRAND, brand.id).apply()
    }

    /** Ensures exclusive SoftAP ownership before bringing up a brand's Wi-Fi link. */
    fun prepareWifiFor(brand: CameraBrand) {
        connection.claimWifi(brand)
        if (_activeBrand.value != brand) {
            _activeBrand.value = brand
            prefs.edit().putString(KEY_ACTIVE_BRAND, brand.id).apply()
        }
    }

    fun activeSnapshot(): CameraStatusSnapshot {
        val brand = _activeBrand.value
        return when (brand) {
            CameraBrand.FUJIFILM -> fujiDriver.snapshot()
            CameraBrand.LUMIX -> lumixDriver.snapshot()
            CameraBrand.USB_CARD -> CameraStatusSnapshot(
                brand = CameraBrand.USB_CARD,
                cameraName = "USB-C SD",
            )
        }
    }

    fun allPairedDevices(): List<UnifiedCameraDevice> {
        val out = mutableListOf<UnifiedCameraDevice>()
        val fujiPrefs = FujiPrefs(appContext)
        val fujiActiveAddr = fujiPrefs.cameraAddress
        val fujiReady = CameraLinkService.instance?.ready == true
        for (cam in FujifilmCamera.pairedDevices(appContext)) {
            val isCurrent = cam.address == fujiActiveAddr
            val camName = FujifilmCamera.name(cam) ?: "FUJIFILM"
            val model = CameraModel.identify(camName)
            out += UnifiedCameraDevice(
                id = "fuji:${cam.address}",
                brand = CameraBrand.FUJIFILM,
                displayName = camName,
                badge = model.family.name,
                subtitle = cam.address,
                addressOrSsid = cam.address,
                connected = isCurrent && fujiReady,
            )
        }
        val lumixActiveId = LumixHub.activeCameraId.value
        val lumixConnected = LumixHub.wifi.value.link == io.github.bakaakari.lumixlink.WifiLink.CONNECTED ||
            LumixHub.ble.isReady
        for (cam in LumixHub.cameras.value) {
            val isCurrent = cam.id == lumixActiveId
            val spec = LumixCameraModel.identify(cam.name)
            out += UnifiedCameraDevice(
                id = "lumix:${cam.id}",
                brand = CameraBrand.LUMIX,
                displayName = cam.name.ifBlank { "LUMIX" },
                badge = spec?.shortCode ?: "LUMIX",
                subtitle = cam.ssid?.takeIf { it.isNotBlank() } ?: cam.host,
                addressOrSsid = cam.id,
                connected = isCurrent && lumixConnected,
                lastSeenMs = cam.lastSeenMs,
            )
        }
        return out
    }
}
