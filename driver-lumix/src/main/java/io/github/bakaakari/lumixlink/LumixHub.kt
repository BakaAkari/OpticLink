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
import io.github.bakaakari.lumixlink.service.ActiveCameraWifiHint
import io.github.bakaakari.lumixlink.service.BatchDownloader
import io.github.bakaakari.lumixlink.service.BoundCameraNetwork
import io.github.bakaakari.lumixlink.service.CameraWifiConnector
import io.github.bakaakari.lumixlink.service.GpsTrackStore
import io.github.bakaakari.lumixlink.service.LumixBleManager
import io.github.bakaakari.lumixlink.service.SdCardImporter
import io.github.bakaakari.lumixlink.service.WakeWifiResult
import io.github.bakaakari.lumixlink.service.WifiCredentials
import kotlinx.coroutines.CancellationException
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
    val step: String? = null,
    val ssid: String? = null,
    val host: String? = null,
    val modelNumber: String? = null,
    val firmVersion: String? = null,
    val battery: String? = null,
    val remain: Int? = null,
    val camMode: String? = null,
    val recording: Boolean = false,
    val focalMm: Int? = null,
)

/** Process-wide owner of multi-camera profiles, decoupled BLE & Wi-Fi tracks, culling & GPS track. */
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

    private val _activeCameraWifiHint = MutableStateFlow<ActiveCameraWifiHint?>(null)
    val activeCameraWifiHint: StateFlow<ActiveCameraWifiHint?> = _activeCameraWifiHint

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
    private var bleJob: Job? = null
    private var wifiHintJob: Job? = null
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

    /**
     * Merges a BLE or Wi-Fi handshake into the saved garage without wiping existing BLE serials
     * or previously decrypted Wi-Fi passwords when a later Wi-Fi session passes an empty password.
     */
    fun recordCameraHandshake(creds: WifiCredentials, host: String, paired: Boolean) {
        val prevList = _cameras.value
        val existingMatch = prevList.firstOrNull { cur ->
            val normSer = MultiCameraPolicy.normalizeSerial(creds.serial)
            (normSer != null && MultiCameraPolicy.normalizeSerial(cur.serial) == normSer) ||
                cur.ssid?.equals(creds.ssid, ignoreCase = true) == true
        }
        val prevPassword = existingMatch?.let { prefs.getCameraPassword(it.id) }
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
        val (updated, merged) = MultiCameraPolicy.upsert(prevList, incoming)
        prefs.saveCameras(updated)
        val passwordToStore = creds.password.ifBlank { prevPassword.orEmpty() }
        if (passwordToStore.isNotEmpty()) {
            prefs.setCameraPassword(merged.id, passwordToStore)
            prefs.lastPassword = passwordToStore
        }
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

    // ---- Foreground Active Camera Wi-Fi Detection ------------------------------------------

    /**
     * Checks whether the phone is currently joined to a LUMIX camera SoftAP in system Wi-Fi
     * settings (<10ms when on home/office Wi-Fi). Updates [activeCameraWifiHint] for the Hub UI.
     */
    fun refreshDetectedCameraWifi() {
        if (!::appContext.isInitialized) return
        if (_wifi.value.link in setOf(WifiLink.JOINING, WifiLink.PAIRING, WifiLink.CONNECTED)) {
            _activeCameraWifiHint.value = null
            return
        }
        wifiHintJob?.cancel()
        wifiHintJob = scope.launch {
            val host = activeCamera?.host?.ifBlank { Prefs.DEFAULT_HOST }
                ?: prefs.lastHost.ifBlank { Prefs.DEFAULT_HOST }
            val expectedSsid = activeCamera?.ssid ?: prefs.lastSsid
            val hint = runCatching {
                CameraWifiConnector(appContext, log::add).detectActiveCameraWifiHint(host, expectedSsid)
            }.getOrNull()
            _activeCameraWifiHint.value = hint
        }
    }

    fun clearWifiError() {
        if (_wifi.value.link == WifiLink.ERROR) {
            _wifi.update { it.copy(link = WifiLink.OFF, detail = null, step = null) }
        }
    }

    fun cancelConnect() {
        connectJob?.cancel()
        connectJob = null
        bleJob?.cancel()
        bleJob = null
        if (_wifi.value.link in setOf(WifiLink.JOINING, WifiLink.PAIRING)) {
            closeSession()
        }
        if (ble.isBusy) {
            ble.disconnect()
        }
    }

    // ---- Decoupled Connections (Wi-Fi Track vs BLE Track) ----------------------------------

    private fun setWifi(link: WifiLink, detail: String? = null, step: String? = null) =
        _wifi.update { it.copy(link = link, detail = detail, step = step) }

    private fun launchConnect(block: suspend () -> Unit) {
        connectJob?.cancel()
        connectJob = scope.launch {
            connectLock.withLock {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.add("Connect failed: ${e.message}")
                    setWifi(WifiLink.ERROR, e.message, step = null)
                }
            }
        }
    }

    /**
     * Completes Panasonic's mandatory 2-stage initial Bluetooth registration over Wi-Fi:
     * 1. Writes `0d6f1880=0x01` + `e182ec40=0x05` to raise the temporary pairing SoftAP.
     * 2. Joins the SoftAP with the decrypted password and sends `req_acc` with the same MEI0 UDN.
     * 3. On `req_acc == GRANTED`, immediately marks BLE pairing completed (`advertState = NORMAL`,
     *    `paired = true`). On DC-TX3 the temporary pairing SoftAP closes right after `req_acc`
     *    (`getstate` returns `err_reject`), so we cleanly release the temporary Wi-Fi without
     *    showing an error — leaving the freshly paired BLE link ready for zero-touch Wi-Fi wake!
     */
    private fun completeBlePairingOverWifi(creds: WifiCredentials) = launchConnect {
        closeSession()
        val defaultHost = activeCamera?.host?.ifBlank { Prefs.DEFAULT_HOST } ?: prefs.lastHost.ifBlank { Prefs.DEFAULT_HOST }
        val connector = CameraWifiConnector(appContext, log::add)
        setWifi(WifiLink.JOINING, creds.ssid, step = "首次蓝牙配对：正在通知相机开启配对 Wi-Fi…")
        val ip = ble.triggerPairingSoftAp()
        val host = ip ?: defaultHost
        setWifi(
            WifiLink.JOINING,
            creds.ssid,
            step = "相机正在启动配对热点 ${creds.ssid}，请在系统弹窗点「连接」完成配对…",
        )
        delay(2000)
        val net = try {
            connector.connect(creds.ssid, creds.password, host)
        } catch (e: Exception) {
            throw IllegalStateException(
                "首次蓝牙配对需连一次相机热点「${creds.ssid}」以完成注册（密码已自动读取）。请点「Wi-Fi 联机」重试，或在系统 Wi-Fi 连上 ${creds.ssid} 后返回。",
                e,
            )
        }
        val info = openSession(
            host = host,
            httpPort = 80,
            upnpPort = LumixUpnpBrowser.DEFAULT_PORT,
            net = net,
            ssid = creds.ssid,
            allowRegistrationOnlyClose = true,
        )
        ble.markPairingCompleted()
        prefs.paired = true
        recordCameraHandshake(
            creds.copy(deviceName = info.cameraName ?: creds.deviceName),
            host = host,
            paired = true,
        )
        log.add("BLE initial pairing completed via Wi-Fi req_acc (${info.cameraName ?: creds.ssid})")
    }

    /**
     * Primary Wi-Fi Track ("Wi-Fi 联机"):
     * 1. Already on camera Wi-Fi in system settings → bind & `openSession()` immediately.
     * 2. BLE is ALREADY ready (or camera is paired & phone Bluetooth is on) → wake the camera's
     *    SoftAP over BLE (`0d6f1880=0x01` + `e182ec40=0x03`, zero buttons pressed on camera!),
     *    then auto-join SoftAP with the decrypted password and open the `cam.cgi` session!
     *    If BLE scan finds no ad (e.g. camera is already in `Fn4` Wi-Fi menu), falls through
     *    gracefully to Step 3 direct SoftAP join.
     * 3. Saved camera SSID → join SoftAP directly.
     * 4. No saved camera yet → open QR / Manual Wi-Fi entry.
     */
    fun connectWifi(onNeedManualOrQr: () -> Unit) = launchConnect {
        closeSession()
        val host = activeCamera?.host?.ifBlank { Prefs.DEFAULT_HOST } ?: prefs.lastHost.ifBlank { Prefs.DEFAULT_HOST }
        val connector = CameraWifiConnector(appContext, log::add)
        setWifi(WifiLink.JOINING, null, step = "正在检测已连接的相机 Wi-Fi…")

        // Step 1: Already on camera Wi-Fi?
        val existing = connector.probeExistingCameraWifi(host = host, expectedSsid = activeCamera?.ssid ?: prefs.lastSsid)
        if (existing != null) {
            log.add("Active camera Wi-Fi detected: ssid=${existing.ssid} model=${existing.modelNumber ?: existing.modelName} host=$host")
            _activeCameraWifiHint.value = null
            val info = openSession(
                host = host,
                httpPort = 80,
                upnpPort = LumixUpnpBrowser.DEFAULT_PORT,
                net = existing.bound,
                ssid = existing.ssid ?: existing.modelName,
                prefetchedModel = existing.modelNumber,
                prefetchedFirmware = existing.firmVersion,
            )
            persistWifiProfile(
                ssid = existing.ssid ?: info.cameraName ?: activeCamera?.ssid ?: prefs.lastSsid,
                password = activeCamera?.let { prefs.getCameraPassword(it.id) } ?: prefs.lastPassword.orEmpty(),
                displayName = info.cameraName ?: existing.ssid ?: existing.modelNumber ?: existing.modelName,
                host = host,
            )
            return@launchConnect
        }

        // Step 2: Zero-touch BLE SoftAP wake (reuse live BLE, or opportunistically connect paired camera)
        val cam = activeCamera
        var bleCreds = ble.currentCredentials
        if ((!ble.isReady || bleCreds == null) && cam != null && cam.paired && cam.serial != null && ble.isBluetoothReady()) {
            setWifi(WifiLink.JOINING, cam.ssid, step = "正在通过蓝牙唤醒相机 Wi-Fi（无需操作相机）…")
            bleCreds = runCatching { ble.link(targetSerial = cam.serial, timeoutMs = 6_000) }.getOrNull()
            if (bleCreds == null) {
                log.add("Opportunistic BLE wake scan missed (camera may already be in Wi-Fi menu); trying direct SoftAP")
                ble.clearError()
            }
        }

        if (ble.isReady && bleCreds != null) {
            val wasPairing = ble.isInPairingMode
            setWifi(
                WifiLink.JOINING,
                bleCreds.ssid,
                step = if (wasPairing) "正在完成蓝牙配对的 Wi-Fi 注册…" else "正在通过蓝牙唤醒相机 Wi-Fi（${bleCreds.ssid}）…",
            )
            when (val wake = ble.wakeWifi(pairing = wasPairing)) {
                is WakeWifiResult.Ready -> {
                    val wakeHost = wake.ip ?: host
                    setWifi(
                        WifiLink.JOINING,
                        bleCreds.ssid,
                        step = "已唤醒相机热点 ${bleCreds.ssid}，等待启动并接入…",
                    )
                    delay(2200)
                    val net = connector.connect(bleCreds.ssid, bleCreds.password, wakeHost)
                    val info = openSession(
                        host = wakeHost,
                        httpPort = 80,
                        upnpPort = LumixUpnpBrowser.DEFAULT_PORT,
                        net = net,
                        ssid = bleCreds.ssid,
                        allowRegistrationOnlyClose = wasPairing,
                    )
                    if (wasPairing) ble.markPairingCompleted()
                    prefs.paired = true
                    recordCameraHandshake(
                        bleCreds.copy(deviceName = info.cameraName ?: bleCreds.deviceName),
                        host = wakeHost,
                        paired = true,
                    )
                    return@launchConnect
                }
                WakeWifiResult.RemoteWakeDisabled -> {
                    throw IllegalStateException(
                        "相机拒绝远程拉起 Wi-Fi（可能处于菜单/回放界面，或关机状态下未开启「设置 → 蓝牙 → 远程唤醒」）。请返回相机拍摄画面后重试，或按 Fn4 开启 Wi-Fi。",
                    )
                }
                WakeWifiResult.Timeout -> {
                    log.add("BLE wakeWifi timed out; trying direct SoftAP connect for ${bleCreds.ssid}")
                    setWifi(WifiLink.JOINING, bleCreds.ssid, step = "正在加入相机热点 ${bleCreds.ssid}…")
                    val net = connector.connect(bleCreds.ssid, bleCreds.password, host)
                    val info = openSession(host, 80, LumixUpnpBrowser.DEFAULT_PORT, net, bleCreds.ssid)
                    persistWifiProfile(bleCreds.ssid, bleCreds.password, info.cameraName ?: bleCreds.deviceName ?: bleCreds.ssid, host)
                    return@launchConnect
                }
            }
        }

        // Step 3: Saved camera SSID (works when camera Wi-Fi is already on via Fn4)
        val savedSsid = cam?.ssid?.takeIf { it.isNotBlank() } ?: prefs.lastSsid?.takeIf { it.isNotBlank() }
        if (savedSsid != null) {
            val camHost = cam?.host?.ifBlank { host } ?: host
            val savedPass = cam?.let { prefs.getCameraPassword(it.id) } ?: prefs.lastPassword.orEmpty()
            setWifi(WifiLink.JOINING, savedSsid, step = "正在加入相机热点 $savedSsid…")
            val net = connector.connect(savedSsid, savedPass, camHost)
            val info = openSession(camHost, 80, LumixUpnpBrowser.DEFAULT_PORT, net, savedSsid)
            persistWifiProfile(savedSsid, savedPass, info.cameraName ?: cam?.name ?: savedSsid, camHost)
            return@launchConnect
        }

        // Step 4: No saved camera Wi-Fi yet → open QR / Manual Wi-Fi entry
        setWifi(WifiLink.OFF, null, step = null)
        withContext(Dispatchers.Main) {
            onNeedManualOrQr()
        }
    }

    /** Backwards-compatible alias delegating to [connectWifi]. */
    fun smartWifiConnect(onFallbackBle: () -> Unit) = connectWifi(onFallbackBle)

    /** Dedicated BLE-to-Wi-Fi wake flow (explicitly requested by user). */
    fun bleWakeConnect(
        pairing: Boolean,
        targetSerial: String? = if (pairing) null else activeCamera?.serial,
        targetName: String? = null,
    ) = launchConnect {
        closeSession()
        setWifi(WifiLink.JOINING, null, step = "正在通过蓝牙连接相机…")
        val creds = ble.link(targetSerial = targetSerial, targetName = targetName)
        val isPairing = pairing || ble.isInPairingMode || (activeCamera?.paired != true && !prefs.paired)
        setWifi(WifiLink.JOINING, creds.ssid, step = if (isPairing) "正在通知相机启动配对 Wi-Fi…" else "正在唤醒相机 Wi-Fi…")
        val wake = ble.wakeWifi(isPairing)
        when (wake) {
            is WakeWifiResult.RemoteWakeDisabled -> {
                recordCameraHandshake(creds, host = prefs.lastHost, paired = true)
                throw IllegalStateException(
                    "蓝牙已连接（快门/时钟已就绪），但相机当前界面拒绝远程拉起 Wi-Fi。请退出相机菜单回到拍摄画面，或按 Fn4 后点「Wi-Fi 联机」。",
                )
            }
            is WakeWifiResult.Timeout -> {
                recordCameraHandshake(creds, host = prefs.lastHost, paired = true)
                throw IllegalStateException("蓝牙已连接，但等待相机拉起 Wi-Fi 超时。请打开相机「Fn4 → 遥控拍摄与查看」后点「Wi-Fi 联机」。")
            }
            is WakeWifiResult.Ready -> {
                val host = wake.ip ?: Prefs.DEFAULT_HOST
                setWifi(WifiLink.JOINING, creds.ssid, step = "正在加入相机热点 ${creds.ssid}，请在系统弹窗点「连接」…")
                delay(2200)
                val net = CameraWifiConnector(appContext, log::add).connect(creds.ssid, creds.password, host)
                val info = openSession(
                    host = host,
                    httpPort = 80,
                    upnpPort = LumixUpnpBrowser.DEFAULT_PORT,
                    net = net,
                    ssid = creds.ssid,
                    allowRegistrationOnlyClose = isPairing,
                )
                if (isPairing) ble.markPairingCompleted()
                prefs.paired = true
                recordCameraHandshake(
                    creds.copy(deviceName = info.cameraName ?: creds.deviceName),
                    host = host,
                    paired = true,
                )
            }
        }
    }

    /**
     * Dedicated BLE Track (remote shutter / clock sync / GPS / initial pairing):
     * - When the camera is ALREADY paired (`NORMAL`/`SLEEP`), stays purely on BLE without touching Wi-Fi.
     * - When the camera is in `设置 → 蓝牙 → 配对` (`AdvertState.PAIRING`), automatically completes
     *   Panasonic's mandatory 2-stage SoftAP + `req_acc` registration so the camera shows "配对完成"
     *   and permanently registers the phone (breaking the Remote Wakeup deadlock).
     */
    fun bleOnly(
        targetSerial: String? = activeCamera?.serial,
        targetName: String? = null,
    ) {
        if (ble.isBusy) {
            log.add("BLE link already in progress, ignoring duplicate tap")
            return
        }
        val st = ble.status.value
        if (LumixBleManager.shouldReuseActiveLink(ble.isReady, st.serial, st.deviceName, targetSerial, targetName)) {
            val creds = ble.currentCredentials
            if (ble.isInPairingMode && creds != null && _wifi.value.link !in setOf(WifiLink.JOINING, WifiLink.PAIRING, WifiLink.CONNECTED)) {
                log.add("BLE ready in PAIRING mode; completing Wi-Fi registration leg")
                completeBlePairingOverWifi(creds)
                return
            }
            log.add("BLE already connected (${st.deviceName ?: st.serial}), keeping active link")
            return
        }
        bleJob?.cancel()
        bleJob = scope.launch {
            runCatching { ble.link(targetSerial = targetSerial, targetName = targetName) }
                .onSuccess { creds ->
                    if (ble.isInPairingMode) {
                        log.add("Camera advertised PAIRING (0x03); auto-completing Wi-Fi registration leg")
                        completeBlePairingOverWifi(creds)
                    }
                }
                .onFailure { if (it !is CancellationException) log.add("BLE link failed: ${it.message}") }
        }
    }

    fun disconnectBleOnly() {
        bleJob?.cancel()
        bleJob = null
        ble.disconnect()
        log.add("BLE disconnected")
    }

    /** Manual Wi-Fi / QR Scan: blank SSID means "use the Wi-Fi the phone is already on". */
    fun manualWifi(ssid: String, password: String, host: String) = launchConnect {
        closeSession()
        val cleanHost = host.trim().ifBlank { Prefs.DEFAULT_HOST }
        val cleanSsid = ssid.trim()
        prefs.lastHost = cleanHost
        setWifi(
            WifiLink.JOINING,
            cleanSsid.ifBlank { null },
            step = if (cleanSsid.isBlank()) "正在检测当前系统 Wi-Fi…" else "正在加入相机热点 $cleanSsid…",
        )
        val connector = CameraWifiConnector(appContext, log::add)
        val net = if (cleanSsid.isBlank()) {
            connector.probeExistingCameraWifi(cleanHost)?.bound
                ?: connector.currentWifi(cleanHost)
                ?: throw IllegalStateException("手机当前未连接任何 Wi-Fi，请扫码或先在系统 Wi-Fi 中连接相机热点")
        } else {
            prefs.lastSsid = cleanSsid
            if (password.isNotEmpty()) prefs.lastPassword = password
            connector.connect(cleanSsid, password, cleanHost)
        }
        val info = openSession(cleanHost, 80, LumixUpnpBrowser.DEFAULT_PORT, net, cleanSsid.ifBlank { prefs.lastSsid })
        val resolvedSsid = cleanSsid.ifBlank { info.cameraName ?: prefs.lastSsid }
        persistWifiProfile(
            ssid = resolvedSsid,
            password = password,
            displayName = info.cameraName ?: resolvedSsid,
            host = cleanHost,
        )
    }

    private fun persistWifiProfile(ssid: String?, password: String, displayName: String?, host: String) {
        val cleanSsid = ssid?.trim()?.takeIf { it.isNotEmpty() } ?: "LUMIX Wi-Fi"
        val cleanName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: cleanSsid
        prefs.lastHost = host
        if (cleanSsid != "LUMIX Wi-Fi") prefs.lastSsid = cleanSsid
        recordCameraHandshake(
            WifiCredentials(ssid = cleanSsid, password = password, deviceName = cleanName, serial = null),
            host = host,
            paired = true,
        )
    }

    private data class SessionInfo(
        val cameraName: String?,
        val modelNumber: String?,
        val firmVersion: String?,
    )

    /**
     * Opens a verified `cam.cgi` session:
     * 1. Polls `req_acc` and rejects `upload`-only transfer mode immediately.
     * 2. Fetches UPnP `/Lumix/Server0/ddd`, sends `device_name`, subscribes `CMS_event`, enables RAW.
     * 3. Requires a real `<state>` XML response from `mode=getstate` BEFORE transitioning to
     *    `WifiLink.CONNECTED` (prevents false green states when port 80 closes).
     *    When [allowRegistrationOnlyClose] is true (initial BLE pairing), a `req_acc == GRANTED`
     *    followed by `err_reject` on `getstate` means the camera finished pairing and closed its
     *    temporary pairing SoftAP — return cleanly without error!
     */
    private suspend fun openSession(
        host: String,
        httpPort: Int,
        upnpPort: Int,
        net: BoundCameraNetwork?,
        ssid: String?,
        prefetchedModel: String? = null,
        prefetchedFirmware: String? = null,
        allowRegistrationOnlyClose: Boolean = false,
    ): SessionInfo {
        bound = net
        val s = CameraSession(host, httpPort, upnpPort, net?.network, log::add)
        _wifi.update {
            it.copy(
                link = WifiLink.PAIRING,
                ssid = ssid,
                host = "$host:$httpPort",
                detail = null,
                step = "正在请求相机授权 (req_acc)…",
            )
        }
        val udn = LumixBleProtocol.clientUdn(prefs.clientSeed)
        when (s.client.requestAccess(udn, prefs.deviceName, pollMs = 700)) {
            AccessResult.GRANTED -> log.add("req_acc granted (${s.client.lastGrantedCameraName ?: "ok"}, mode=${s.client.lastGrantedMode ?: "default"})")
            AccessResult.WRONG_MODE -> {
                net?.release(); bound = null
                throw IllegalStateException("相机当前处于上传/传输模式，请在相机打开「Fn4 / Wi-Fi → 遥控拍摄与查看」后重试")
            }
            AccessResult.DENIED -> {
                net?.release(); bound = null
                throw IllegalStateException("相机拒绝了连接请求，请在相机屏幕上点击确认允许")
            }
            AccessResult.TIMEOUT -> {
                net?.release(); bound = null
                throw IllegalStateException("相机未响应授权，请确认相机停留在「遥控拍摄与查看」或蓝牙配对界面")
            }
        }

        _wifi.update { it.copy(step = "正在读取机身信息与校验会话…") }
        val ddd = if (prefetchedModel == null) runCatching { s.upnp.fetchDeviceDescription() }.getOrNull() else null
        runCatching { s.client.setDeviceName(prefs.deviceName) }
        runCatching { s.upnp.subscribeEvent("/Server0/CMS_event") }
        val capModel = runCatching { LumixWifiClient.parseCapabilityModel(s.client.capability().body) }.getOrNull()
        runCatching { s.client.enableRawSend() }

        // Gate CONNECTED strictly on a real <state> XML response so closed-port failures are never masked.
        val initialState = runCatching { s.client.getState() }.getOrNull()
            ?: run {
                delay(350)
                runCatching { s.client.getState() }.getOrNull()
            }
        val modelNumber = prefetchedModel ?: ddd?.modelNumber ?: capModel
        val firmVersion = prefetchedFirmware ?: ddd?.firmVersion
        val resolvedName = s.client.lastGrantedCameraName ?: ddd?.friendlyName ?: ssid ?: modelNumber

        if (initialState == null) {
            net?.release(); bound = null
            if (allowRegistrationOnlyClose) {
                log.add("Pairing registration completed; camera closed temporary pairing SoftAP cleanly")
                _wifi.update { WifiStatus(link = WifiLink.OFF, ssid = resolvedName) }
                return SessionInfo(cameraName = resolvedName, modelNumber = modelNumber, firmVersion = firmVersion)
            }
            throw IllegalStateException("相机未返回有效状态，请确认相机处于「遥控拍摄与查看」模式且未断开 Wi-Fi")
        }

        _activeCameraWifiHint.value = null
        _wifi.update {
            it.copy(
                link = WifiLink.CONNECTED,
                detail = null,
                step = null,
                ssid = resolvedName ?: it.ssid,
                modelNumber = modelNumber,
                firmVersion = firmVersion,
                battery = initialState.battery,
                remain = initialState.remainCapacity,
                camMode = initialState.camMode,
                recording = initialState.recording,
                focalMm = initialState.focalMm ?: it.focalMm,
            )
        }
        _session.value = s

        runCatching { s.ensureMode("play") }
        s.startKeepAlive(scope, onState = { st ->
            _wifi.update {
                it.copy(
                    link = WifiLink.CONNECTED,
                    step = null,
                    battery = st.battery,
                    remain = st.remainCapacity,
                    camMode = st.camMode,
                    recording = st.recording,
                    focalMm = st.focalMm ?: it.focalMm,
                )
            }
        }, onLost = {
            scope.launch {
                closeSession()
                setWifi(WifiLink.ERROR, "与相机 Wi-Fi 心跳中断，请检查相机是否退出联机界面", step = null)
            }
        })
        return SessionInfo(cameraName = resolvedName, modelNumber = modelNumber, firmVersion = firmVersion)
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
        bleJob?.cancel()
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
