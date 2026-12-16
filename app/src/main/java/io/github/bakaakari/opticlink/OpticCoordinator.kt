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
import kotlinx.coroutines.*
import pl.mwgo.ffsync.CameraPhotos
import pl.mwgo.ffsync.ShutterSequence
import io.github.bakaakari.lumixlink.ui.GalleryStore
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

    val activeBrand: StateFlow<CameraBrand> = connection.activeBrand

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        fujiDriver = FujifilmDriver(appContext)
        lumixDriver = LumixDriver(appContext)
        connection.register(fujiDriver)
        connection.register(lumixDriver)

        val saved = prefs.getString(KEY_ACTIVE_BRAND, null)
        val initial = CameraBrand.fromId(saved) ?: run {
            // Default to whichever brand already has a paired camera, else Fujifilm
            val fujiPaired = FujiPrefs(appContext).cameraAddress.isNotEmpty()
            val lumixPaired = LumixHub.cameras.value.isNotEmpty()
            when {
                fujiPaired -> CameraBrand.FUJIFILM
                lumixPaired -> CameraBrand.LUMIX
                else -> CameraBrand.FUJIFILM
            }
        }
        connection.selectBrand(initial)
        io.github.bakaakari.opticlink.offline.OfflineImportEngine.init(appContext)
    }

    fun selectBrand(brand: CameraBrand) {
        if (connection.activeBrand.value == brand) return
        connection.selectBrand(brand)
        prefs.edit().putString(KEY_ACTIVE_BRAND, brand.id).apply()
    }

    /** Ensures exclusive SoftAP ownership before bringing up a brand's Wi-Fi link. */
    fun prepareWifiFor(brand: CameraBrand) {
        selectBrand(brand)
        connection.claimWifi(brand)
    }

    fun label(id: String, fallback: String): String =
        prefs.getString("name:$id", null)?.takeIf { it.isNotBlank() } ?: fallback

    fun hidden(id: String) = prefs.getBoolean("hidden:$id", false)
    fun hide(id: String, hidden: Boolean) {
        prefs.edit().putBoolean("hidden:$id", hidden).apply()
    }

    fun rename(id: String, name: String) {
        prefs.edit().putString("name:$id", name.trim()).apply()
    }

    fun busy() = CameraPhotos.hasActiveTransfer || LumixHub.downloads.isActive ||
        LumixHub.shutterRunning || CameraLinkService.currentSequenceState() is ShutterSequence.State.Running

    suspend fun stopAndWait(): Boolean {
        if (CameraPhotos.downloading) CameraPhotos.stopImport()
        CameraPhotos.cancelActiveFetch()
        LumixHub.cancelActiveTransfer()
        CameraLinkService.instance?.stopSequence()
        return withTimeoutOrNull(5000) {
            while (busy()) delay(80)
            true
        } == true
    }

    // The Lumix driver releases its network asynchronously. Await it before the next Wi-Fi request.
    suspend fun prepareSwitch(target: CameraBrand, id: String?): Boolean {
        if (busy()) return false
        val replaceLumix = target == CameraBrand.LUMIX && id != LumixHub.activeCamera?.id
        val released = withTimeoutOrNull(6000) {
            if (replaceLumix) LumixHub.disconnectAll().join()
            else if (target != CameraBrand.LUMIX) LumixHub.disconnectAll().join()
            true
        } ?: false
        if (!released || busy()) return false
        if (target != CameraBrand.FUJIFILM || id != FujiPrefs(appContext).cameraAddress) fujiDriver.disconnectAll()
        GalleryStore.items = emptyList()
        connection.releaseWifi(activeBrand.value)
        return true
    }

    fun currentBodyId(): String = when (activeBrand.value) {
        CameraBrand.LUMIX -> "lumix:" + LumixHub.activeCameraId.value.orEmpty()
        CameraBrand.FUJIFILM -> "fuji:" + FujiPrefs(appContext).cameraAddress
    }

    fun activeSnapshot(): CameraStatusSnapshot {
        val brand = connection.activeBrand.value
        return when (brand) {
            CameraBrand.FUJIFILM -> fujiDriver.snapshot()
            CameraBrand.LUMIX -> lumixDriver.snapshot()
        }
    }

    fun allPairedDevices(): List<UnifiedCameraDevice> {
        val out = mutableListOf<UnifiedCameraDevice>()
        val fujiPrefs = FujiPrefs(appContext)
        val fujiActiveAddr = fujiPrefs.cameraAddress
        val fujiReady = CameraLinkService.instance?.ready == true
        for (cam in FujifilmCamera.pairedCameras(appContext)) {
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
