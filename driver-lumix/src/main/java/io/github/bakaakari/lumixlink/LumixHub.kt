package io.github.bakaakari.lumixlink

import android.annotation.SuppressLint
import android.content.Context
import io.github.bakaakari.lumixlink.protocol.AccessResult
import io.github.bakaakari.lumixlink.protocol.CameraProfile
import io.github.bakaakari.lumixlink.protocol.CullFlag
import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol
import io.github.bakaakari.lumixlink.protocol.LumixUpnpBrowser
import io.github.bakaakari.lumixlink.protocol.LumixWifiClient
import io.github.bakaakari.lumixlink.protocol.MultiCameraPolicy
import io.github.bakaakari.lumixlink.protocol.PhotoCulling
import io.github.bakaakari.lumixlink.service.BatchDownloader
import io.github.bakaakari.lumixlink.service.BoundCameraNetwork
import io.github.bakaakari.lumixlink.service.CameraWifiConnector
import io.github.bakaakari.lumixlink.service.GpsTrackStore
import io.github.bakaakari.lumixlink.service.LumixBleManager
import io.github.bakaakari.lumixlink.service.SdCardImporter
import io.github.bakaakari.lumixlink.service.WifiCredentials
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class WifiLink { OFF, JOINING, PAIRING, CONNECTED, ERROR }

data class WifiStatus(
    val link: WifiLink = WifiLink.OFF,
    val detail: String? = null,
    val ssid: String? = null,
    val host: String? = null,
    val battery: String? = null,
    val remain: Int? = null,
    val camMode: String? = null,
    val recording: Boolean = false,
    val focalMm: Int? = null,
)

/** Process-wide owner of multi-camera profiles, BLE link, Wi-Fi session, culling & GPS track. */
@SuppressLint("StaticFieldLeak")
object LumixHub {
    lateinit var appContext: Context; private set
    lateinit var prefs: Prefs; private set
    lateinit var ble: LumixBleManager; private set
    lateinit var downloads: BatchDownloader; private set
    lateinit var gpsTrack: GpsTrackStore; private set
    val log = WireLog()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _wifi = MutableStateFlow(WifiStatus())
    val wifi: StateFlow<WifiStatus> = _wifi
    private val _session = MutableStateFlow<CameraSession?>(null)
    val session: StateFlow<CameraSession?> = _session

    private val _cameras = MutableStateFlow<List<CameraProfile>>(emptyList())
    val cameras: StateFlow<List<CameraProfile>> = _cameras

    private val _activeCameraId = MutableStateFlow<String?>(null)
    val activeCameraId: StateFlow<String?> = _activeCameraId

    private val _autoSwitchCamera = MutableStateFlow(true)
    val autoSwitchCamera: StateFlow<Boolean> = _autoSwitchCamera

    private val _offlineGpsTrack = MutableStateFlow(false)
    val offlineGpsTrack: StateFlow<Boolean> = _offlineGpsTrack

    private val _cullFlags = MutableStateFlow<Map<String, CullFlag>>(emptyMap())
    val cullFlags: StateFlow<Map<String, CullFlag>> = _cullFlags

    @Volatile var shutterRunning: Boolean = false

    private var bound: BoundCameraNetwork? = null
    private val connectLock = Mutex()
    private var connectJob: Job? = null
    private var lastAutoSwitchMs = 0L
    @Volatile private var activeImporter: SdCardImporter? = null

    val activeCamera: CameraProfile?
        get() {
            val list = _cameras.value
            val id = _activeCameraId.value
            return list.firstOrNull { it.id == id } ?: list.firstOrNull()
        }

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = Prefs(appContext)
        gpsTrack = GpsTrackStore(appContext)
        ble = LumixBleManager(appContext, prefs, log::add)
        downloads = BatchDownloader(appContext, log::add).also { it.syncPersisted(prefs.downloadedIds) }
        val loaded = prefs.loadCameras()
        val activeId = prefs.activeCameraId?.takeIf { id -> loaded.any { it.id == id } } ?: loaded.firstOrNull()?.id
        _cameras.value = MultiCameraPolicy.sortForSwitcher(loaded, activeId)
        _activeCameraId.value = activeId
        _autoSwitchCamera.value = prefs.autoSwitchCamera
        _offlineGpsTrack.value = prefs.offlineGpsTrack
        _cullFlags.value = prefs.cullFlags
        log.add("Lumix Link ${OpticLumixRoutes.versionName} ready, client ${LumixBleProtocol.clientUdn(prefs.clientSeed)}")
    }

    // ---- Multi-camera profile management ---------------------------------------------------

    fun selectCamera(cameraId: String) {
        if (_cameras.value.none { it.id == cameraId }) return
        if (_activeCameraId.value == cameraId) return
        _activeCameraId.value = cameraId
        prefs.activeCameraId = cameraId
        _cameras.value = MultiCameraPolicy.sortForSwitcher(_cameras.value, cameraId)
        val cam = activeCamera
        if (cam != null) {
            prefs.lastSsid = cam.ssid
            prefs.lastHost = cam.host
            prefs.getCameraPassword(cam.id)?.let { prefs.lastPassword = it }
        }
        // Cleanly release current session when user switches to a different body
        if (_session.value != null || ble.isReady) {
            disconnectAll()
        }
    }

    fun forgetCamera(cameraId: String) {
        val (remaining, nextActive) = MultiCameraPolicy.remove(_cameras.value, cameraId, _activeCameraId.value)
        prefs.removeCameraPassword(cameraId)
        prefs.saveCameras(remaining)
        prefs.activeCameraId = nextActive
        _activeCameraId.value = nextActive
        _cameras.value = MultiCameraPolicy.sortForSwitcher(remaining, nextActive)
        if (nextActive == null) {
            prefs.paired = false
            prefs.lastSsid = null
            prefs.lastPassword = null
        }
    }

    fun setAutoSwitch(enabled: Boolean) {
        prefs.autoSwitchCamera = enabled
        _autoSwitchCamera.value = enabled
    }

    fun setOfflineGpsTrack(enabled: Boolean) {
        prefs.offlineGpsTrack = enabled
        _offlineGpsTrack.value = enabled
    }

    fun recordCameraHandshake(creds: WifiCredentials, host: String, paired: Boolean) {
        val id = MultiCameraPolicy.cameraKey(creds.serial, creds.ssid, creds.deviceName)
        val incoming = CameraProfile(
            id = id,
            name = creds.deviceName?.takeIf { it.isNotBlank() } ?: creds.ssid,
            serial = creds.serial,
            ssid = creds.ssid,
            host = host.ifBlank { Prefs.DEFAULT_HOST },
            paired = paired,
            lastSeenMs = System.currentTimeMillis(),
        )
        val (updated, merged) = MultiCameraPolicy.upsert(_cameras.value, incoming)
        prefs.saveCameras(updated)
        prefs.setCameraPassword(merged.id, creds.password)
        prefs.activeCameraId = merged.id
        _activeCameraId.value = merged.id
        _cameras.value = MultiCameraPolicy.sortForSwitcher(updated, merged.id)
    }

    fun onNearbyCameraObserved(name: String?, serial: String?, state: LumixBleProtocol.AdvertState?) {
        val detectedId = MultiCameraPolicy.cameraKey(serial, null, name)
        val pairedIds = _cameras.value.filter { it.paired }.mapTo(HashSet()) { it.id }
        val now = System.currentTimeMillis()
        val canSwitch = MultiCameraPolicy.shouldAutoSwitch(
            autoSwitchEnabled = _autoSwitchCamera.value,
            activeCameraId = _activeCameraId.value,
            detectedCameraId = detectedId,
            pairedCameraIds = pairedIds,
            bleActiveOrBusy = ble.isReady || ble.isBusy,
            wifiActiveOrBusy = _wifi.value.link in setOf(WifiLink.JOINING, WifiLink.PAIRING, WifiLink.CONNECTED),
            transferActive = downloads.isActive || activeImporter != null,
            shutterActive = shutterRunning,
            lastSwitchMs = lastAutoSwitchMs,
            nowMs = now,
        )
        if (canSwitch) {
            lastAutoSwitchMs = now
            _activeCameraId.value = detectedId
            prefs.activeCameraId = detectedId
            _cameras.value = MultiCameraPolicy.sortForSwitcher(_cameras.value, detectedId)
            log.add("Auto-switched active camera → ${name ?: detectedId} ($state)")
        }
    }

    // ---- Photo Culling (Pick / Reject) -----------------------------------------------------

    fun togglePick(id: String): CullFlag {
        val next = PhotoCulling.togglePick(_cullFlags.value, id)
        _cullFlags.value = next
        prefs.cullFlags = next
        return PhotoCulling.flagOf(next, id)
    }

    fun toggleReject(id: String): CullFlag {
        val next = PhotoCulling.toggleReject(_cullFlags.value, id)
        _cullFlags.value = next
        prefs.cullFlags = next
        return PhotoCulling.flagOf(next, id)
    }

    // ---- Transfer Cancel & Cache Housekeeping ----------------------------------------------

    fun registerActiveImporter(importer: SdCardImporter) {
        activeImporter = importer
    }

    fun unregisterActiveImporter(importer: SdCardImporter) {
        if (activeImporter === importer) activeImporter = null
    }

    fun cancelActiveTransfer() {
        downloads.cancel()
        activeImporter?.cancel()
    }

    fun cacheSizeBytes(): Long {
        fun dirBytes(dir: File): Long =
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return runCatching { dirBytes(appContext.cacheDir) }.getOrDefault(0L)
    }

    fun clearCaches() {
        runCatching {
            appContext.cacheDir.listFiles()?.forEach { child ->
                child.deleteRecursively()
            }
        }
    }

    // ---- Connections -----------------------------------------------------------------------

    private fun setWifi(link: WifiLink, detail: String? = null) = _wifi.update { it.copy(link = link, detail = detail) }

    private fun launchConnect(block: suspend () -> Unit) {
        connectJob?.cancel()
        connectJob = scope.launch {
            connectLock.withLock {
                try {
                    block()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.add("Connect failed: ${e.message}")
                    setWifi(WifiLink.ERROR, e.message)
                }
            }
        }
    }

    /**
     * Smart Wi-Fi connect for the primary "Wi-Fi Link" button:
     * 1. If the phone is ALREADY connected to a live LUMIX camera Wi-Fi (e.g. TX3-9894E1 joined
     *    in system Wi-Fi settings, `192.168.54.x`), bind that exact Wi-Fi `Network` and pair
     *    directly — zero BLE scan and zero conflicting `WifiNetworkSpecifier` popup.
     * 2. Else if the active saved profile is a Wi-Fi-only body (no BLE serial), reconnect directly
     *    with its saved SSID & password.
     * 3. Else fall back to BLE wake-up via [onFallbackBle] (invoked on Main thread for permissions).
     */
    fun smartWifiConnect(onFallbackBle: () -> Unit) = launchConnect {
        closeSession()
        val host = activeCamera?.host?.ifBlank { Prefs.DEFAULT_HOST } ?: prefs.lastHost.ifBlank { Prefs.DEFAULT_HOST }
        val connector = CameraWifiConnector(appContext, log::add)
        setWifi(WifiLink.JOINING, "Wi-Fi")

        // Step 1: Already on camera Wi-Fi?
        val existing = connector.probeExistingCameraWifi(host = host, expectedSsid = activeCamera?.ssid ?: prefs.lastSsid)
        if (existing != null) {
            log.add("Active camera Wi-Fi detected: ssid=${existing.ssid} model=${existing.modelName} host=$host")
            val detectedName = openSession(
                host = host,
                httpPort = 80,
                upnpPort = LumixUpnpBrowser.DEFAULT_PORT,
                net = existing.bound,
                ssid = existing.ssid ?: existing.modelName,
            )
            val savedSsid = existing.ssid
                ?: detectedName
                ?: activeCamera?.ssid
                ?: prefs.lastSsid
                ?: "LUMIX Wi-Fi"
            val displayName = detectedName ?: existing.ssid ?: existing.modelName ?: savedSsid
            val savedPass = activeCamera?.let { prefs.getCameraPassword(it.id) } ?: prefs.lastPassword.orEmpty()
            prefs.lastHost = host
            if (savedSsid != "LUMIX Wi-Fi") prefs.lastSsid = savedSsid
            recordCameraHandshake(
                WifiCredentials(ssid = savedSsid, password = savedPass, deviceName = displayName, serial = null),
                host = host,
                paired = true,
            )
            return@launchConnect
        }

        // Step 2: Saved Wi-Fi-only camera (e.g. TX3-9894E1)
        val cam = activeCamera
        if (cam != null && cam.serial == null && !cam.ssid.isNullOrBlank()) {
            val camSsid = cam.ssid
            val savedPass = prefs.getCameraPassword(cam.id) ?: prefs.lastPassword.orEmpty()
            setWifi(WifiLink.JOINING, camSsid)
            val net = connector.connect(camSsid, savedPass, cam.host)
            val detectedName = openSession(cam.host, 80, LumixUpnpBrowser.DEFAULT_PORT, net, camSsid)
            recordCameraHandshake(
                WifiCredentials(camSsid, savedPass, detectedName ?: cam.name, null),
                host = cam.host,
                paired = true,
            )
            return@launchConnect
        }

        // Step 3: Fall back to BLE wake-up
        setWifi(WifiLink.OFF, null)
        withContext(Dispatchers.Main) {
            onFallbackBle()
        }
    }

    /** One-tap: BLE scan + handshake → SoftAP wake → join camera Wi-Fi → req_acc. */
    fun bleWakeConnect(
        pairing: Boolean,
        targetSerial: String? = if (pairing) null else activeCamera?.serial,
        targetName: String? = null,
    ) = launchConnect {
        closeSession()
        setWifi(WifiLink.OFF, "BLE")
        val creds = ble.link(targetSerial = targetSerial, targetName = targetName)
        val existingPaired = activeCamera?.paired == true || prefs.paired
        val ip = ble.wakeWifi(pairing || !existingPaired)
        prefs.paired = true
        val host = ip ?: Prefs.DEFAULT_HOST
        recordCameraHandshake(creds, host = host, paired = true)
        setWifi(WifiLink.JOINING, creds.ssid)
        // The SoftAP needs a moment to come up after the wake command.
        delay(1500)
        val net = CameraWifiConnector(appContext, log::add).connect(creds.ssid, creds.password, host)
        openSession(host, 80, LumixUpnpBrowser.DEFAULT_PORT, net, creds.ssid)
    }

    /** BLE only (remote shutter / GPS / clock) without bringing up Wi-Fi. */
    fun bleOnly(targetSerial: String? = activeCamera?.serial) = scope.launch {
        runCatching { ble.link(targetSerial = targetSerial) }.onFailure { log.add("BLE link failed: ${it.message}") }
    }

    /** Manual Wi-Fi: blank SSID means "use the Wi-Fi the phone is already on". */
    fun manualWifi(ssid: String, password: String, host: String) = launchConnect {
        closeSession()
        val cleanHost = host.trim().ifBlank { Prefs.DEFAULT_HOST }
        val cleanSsid = ssid.trim()
        prefs.lastHost = cleanHost
        setWifi(WifiLink.JOINING, cleanSsid.ifBlank { "Wi-Fi" })
        val connector = CameraWifiConnector(appContext, log::add)
        val net = if (cleanSsid.isBlank()) {
            connector.currentWifi(cleanHost)
                ?: throw IllegalStateException("No active Wi-Fi — enter camera SSID & password or join camera Wi-Fi in system settings first")
        } else {
            prefs.lastSsid = cleanSsid
            prefs.lastPassword = password
            connector.connect(cleanSsid, password, cleanHost)
        }
        val detectedName = openSession(cleanHost, 80, LumixUpnpBrowser.DEFAULT_PORT, net, cleanSsid.ifBlank { prefs.lastSsid })
        val savedSsid = cleanSsid.ifBlank { detectedName ?: prefs.lastSsid.orEmpty().ifBlank { "LUMIX Wi-Fi" } }
        val displayName = detectedName ?: savedSsid
        if (savedSsid != "LUMIX Wi-Fi") prefs.lastSsid = savedSsid
        recordCameraHandshake(WifiCredentials(savedSsid, password, displayName, null), host = cleanHost, paired = true)
    }

    /** Opens `cam.cgi` session, returns the camera-reported name/model if discovered. */
    private suspend fun openSession(
        host: String,
        httpPort: Int,
        upnpPort: Int,
        net: BoundCameraNetwork?,
        ssid: String?,
    ): String? {
        bound = net
        val s = CameraSession(host, httpPort, upnpPort, net?.network, log::add)
        _wifi.update { it.copy(link = WifiLink.PAIRING, ssid = ssid, host = "$host:$httpPort", detail = null) }
        val udn = LumixBleProtocol.clientUdn(prefs.clientSeed)
        when (s.client.requestAccess(udn, prefs.deviceName, pollMs = 700)) {
            AccessResult.GRANTED -> log.add("req_acc granted (${s.client.lastGrantedCameraName ?: "ok"})")
            AccessResult.DENIED -> { net?.release(); bound = null; throw IllegalStateException("Camera rejected access") }
            AccessResult.TIMEOUT -> { net?.release(); bound = null; throw IllegalStateException("Camera did not answer req_acc (confirm on camera)") }
        }
        val capModel = runCatching { LumixWifiClient.parseCapabilityModel(s.client.capability().body) }.getOrNull()
        runCatching { s.client.enableRawSend() }
        val resolvedName = s.client.lastGrantedCameraName ?: ssid ?: capModel
        if (!resolvedName.isNullOrBlank()) {
            _wifi.update { it.copy(ssid = resolvedName) }
        }
        runCatching { s.ensureMode("play") }
        s.startKeepAlive(scope, onState = { st ->
            _wifi.update {
                it.copy(
                    link = WifiLink.CONNECTED, battery = st.battery, remain = st.remainCapacity, camMode = st.camMode,
                    recording = st.recording, focalMm = st.focalMm ?: it.focalMm,
                )
            }
        }, onLost = {
            scope.launch { closeSession(); setWifi(WifiLink.ERROR, "keep-alive lost") }
        })
        _wifi.update { it.copy(link = WifiLink.CONNECTED) }
        _session.value = s
        return resolvedName
    }

    private fun closeSession() {
        val s = _session.value
        _session.value = null
        if (s != null) {
            s.close()
            runCatching { s.client.stopStream() }
        }
        bound?.release()
        bound = null
        _wifi.update { WifiStatus() }
    }

    fun releaseWifiOnly() = scope.launch {
        connectJob?.cancel()
        connectLock.withLock {
            closeSession()
        }
    }

    fun disconnectAll() = scope.launch {
        connectJob?.cancel()
        connectLock.withLock {
            closeSession()
            ble.disconnect()
            log.add("Disconnected")
        }
    }

    fun powerOffCamera() = scope.launch {
        val s = _session.value ?: return@launch
        runCatching { s.client.powerOff() }
        closeSession()
    }
}
