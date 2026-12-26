package io.github.bakaakari.lumixlink.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.Prefs
import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol
import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol.RemoteCommand
import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol.toHex
import io.github.bakaakari.lumixlink.protocol.LumixCameraModel
import io.github.bakaakari.lumixlink.protocol.MultiCameraPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.TimeZone
import java.util.UUID
import kotlin.coroutines.resume

enum class BleLink { OFF, SCANNING, CONNECTING, HANDSHAKE, READY, ERROR }

data class BleStatus(
    val link: BleLink = BleLink.OFF,
    val detail: String? = null,
    val deviceName: String? = null,
    val serial: String? = null,
    val advertState: LumixBleProtocol.AdvertState? = null,
    val ssid: String? = null,
    val cameraIp: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val fixAt: Long? = null,
    val gpsPushing: Boolean = false,
    val gpsSentAt: Long? = null,
    val clockSyncedAt: Long? = null,
    val remoteActive: Boolean = false,
    val lastEvent: String? = null,
)

data class NearbyCamera(
    val id: String,
    val name: String,
    val serial: String?,
    val rssi: Int,
    val advertState: LumixBleProtocol.AdvertState?,
    val lastSeenMs: Long,
)

data class WifiCredentials(
    val ssid: String,
    val password: String,
    val deviceName: String? = null,
    val serial: String? = null,
)

sealed class WakeWifiResult {
    data class Ready(val ip: String?, val wakeSentElapsedMs: Long = 0L) : WakeWifiResult()
    data object RemoteWakeDisabled : WakeWifiResult()
    data object Timeout : WakeWifiResult()
}

/**
 * Plain-GATT LUMIX link (no OS bonding): RPA-immune multi-camera scan, serialized operation queue,
 * MEI0 handshake, two-stage initial pairing SoftAP handoff (`0x05`), zero-touch SoftAP wake
 * (`0x03`) for powered-on or standby paired bodies, GPS push, clock sync and BLE shutter.
 */
@SuppressLint("MissingPermission") // every entry point goes through hasPermissions()
class LumixBleManager(context: Context, private val prefs: Prefs, private val log: (String) -> Unit) {
    private val ctx = context.applicationContext
    private val adapter: BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(BleStatus())
    val status: StateFlow<BleStatus> = _status

    private val _nearby = MutableStateFlow<List<NearbyCamera>>(emptyList())
    val nearby: StateFlow<List<NearbyCamera>> = _nearby

    private val _scanningNearby = MutableStateFlow(false)
    val scanningNearby: StateFlow<Boolean> = _scanningNearby

    private val opLock = Mutex()
    private val linkLock = Mutex()
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var cachedCreds: WifiCredentials? = null
    @Volatile var pairingSoftApTriggered: Boolean = false; private set
    @Volatile var isSilentScanning: Boolean = false; private set
    /**
     * Suppresses non-essential background BLE writes (GPS/clock) while Wi-Fi SoftAP is booting
     * and associating on 2.4 GHz to prevent BT/Wi-Fi combo-antenna coexistence contention.
     */
    @Volatile var pauseBackgroundWrites: Boolean = false
    @Volatile private var pending: CompletableDeferred<ByteArray>? = null
    @Volatile private var servicesReady: CompletableDeferred<Unit>? = null
    private val remoteLock = Mutex()
    @Volatile private var remoteAck: Channel<Int>? = null
    @Volatile private var connectStatus: CompletableDeferred<Int>? = null
    @Volatile private var lastLocation: Location? = null
    @Volatile private var lastGpsPushElapsedMs: Long = 0L
    @Volatile private var lastClockSyncElapsedMs: Long = 0L
    private var locationListener: LocationListener? = null
    private var nearbyScanJob: Job? = null

    val isReady: Boolean get() = gatt != null && _status.value.link == BleLink.READY
    val isBusy: Boolean
        get() = _status.value.link in setOf(BleLink.SCANNING, BleLink.CONNECTING, BleLink.HANDSHAKE)
    val isConnectingOrHandshaking: Boolean
        get() = _status.value.link in setOf(BleLink.CONNECTING, BleLink.HANDSHAKE)
    val currentCredentials: WifiCredentials?
        get() = if (isReady) cachedCreds else null
    val isInPairingMode: Boolean
        get() = _status.value.advertState == LumixBleProtocol.AdvertState.PAIRING

    fun isBluetoothReady(): Boolean = hasPermissions() && adapter?.isEnabled == true

    /**
     * Transitions an active BLE session out of `PAIRING` state once Wi-Fi `req_acc` has completed
     * initial registration (on DC-TX3 the camera keeps the same GATT connection open and immediately
     * switches to normal paired operation).
     */
    fun markPairingCompleted() {
        pairingSoftApTriggered = false
        if (_status.value.advertState == LumixBleProtocol.AdvertState.PAIRING) {
            _status.update { it.copy(advertState = LumixBleProtocol.AdvertState.NORMAL) }
        }
        if (isReady) {
            scope.launch { runCatching { syncClock() }; startLocation() }
        }
    }

    fun clearError() {
        if (_status.value.link == BleLink.ERROR) {
            _status.update { it.copy(link = BleLink.OFF, detail = null) }
        }
    }

    fun hasPermissions(): Boolean {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        return needed.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun hasLocation() =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun setLink(link: BleLink, detail: String? = null) = _status.update { it.copy(link = link, detail = detail) }

    private fun fastScanSettings(): ScanSettings = ScanSettings.Builder()
        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
        .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
        .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
        .build()

    // ---- Multi-camera Nearby Discovery -----------------------------------------------------

    fun startNearbyScan(durationMs: Long = 8_000L) {
        if (!hasPermissions()) return
        val bt = adapter ?: return
        if (!bt.isEnabled) return
        val scanner = bt.bluetoothLeScanner ?: return
        nearbyScanJob?.cancel()
        nearbyScanJob = scope.launch {
            _scanningNearby.value = true
            val found = LinkedHashMap<String, NearbyCamera>()
            _nearby.value = emptyList()
            val settings = fastScanSettings()
            val cb = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val rec = result.scanRecord
                    val mfr = rec?.getManufacturerSpecificData(LumixBleProtocol.MANUFACTURER_ID)
                    val hasUuid = rec?.serviceUuids?.any { it.uuid == LumixBleProtocol.SERVICE_SESSION } == true
                    val name = rec?.deviceName ?: runCatching { result.device.name }.getOrNull()
                    val hasName = LumixCameraModel.isLumixName(name)
                    if (mfr == null && !hasUuid && !hasName) return
                    val ad = LumixBleProtocol.parseManufacturerPayload(mfr)
                    val cleanSerial = MultiCameraPolicy.normalizeSerial(ad?.serial)
                    val displayName = name?.trim()?.takeIf { it.isNotEmpty() } ?: "LUMIX"
                    val key = if (cleanSerial == null) "ble:${result.device.address}" else MultiCameraPolicy.cameraKey(cleanSerial, null, displayName)
                    val cam = NearbyCamera(
                        id = key,
                        name = displayName,
                        serial = cleanSerial,
                        rssi = result.rssi,
                        advertState = ad?.state,
                        lastSeenMs = System.currentTimeMillis(),
                    )
                    synchronized(found) {
                        found[key] = cam
                        _nearby.value = found.values.sortedByDescending { it.rssi }
                    }
                }
            }
            try {
                runCatching { scanner.startScan(null, settings, cb) }
                delay(durationMs)
            } finally {
                runCatching { scanner.stopScan(cb) }
                _scanningNearby.value = false
            }
        }
    }

    fun stopNearbyScan() {
        nearbyScanJob?.cancel()
        nearbyScanJob = null
        _scanningNearby.value = false
    }

    // ---- Targeted / RPA-immune Scan --------------------------------------------------------

    data class ScanHit(val device: BluetoothDevice, val name: String?, val advert: LumixBleProtocol.Advert?, val seenNanos: Long = 0L)

    /**
     * Matches by session service UUID, 0x003A manufacturer data, or widened LUMIX name,
     * never by MAC (the camera rotates its RPA).
     *
     * Foreground scans default to [useHardwareFilters] = false (unfiltered software matching with
     * `MATCH_MODE_AGGRESSIVE`), eliminating the 3.0s stall caused by Qualcomm/ColorOS controllers
     * dropping empty `0x003A` manufacturer-data hardware filters. Screen-off background scans pass
     * [useHardwareFilters] = true to satisfy Android 8+ background scan filter requirements.
     */
    suspend fun scan(
        timeoutMs: Long = 16_000,
        targetSerial: String? = null,
        targetName: String? = null,
        useHardwareFilters: Boolean = false,
        silent: Boolean = false,
        targetAddress: String? = null,
        awakeOnly: Boolean = false,
    ): ScanHit {
        if (!hasPermissions()) throw IOException("缺少蓝牙权限")
        val bt = adapter ?: throw IOException("设备无蓝牙适配器")
        if (!bt.isEnabled) throw IOException("请先开启手机蓝牙")
        val scanner = bt.bluetoothLeScanner ?: throw IOException("BLE 扫描器不可用")
        val wantSerial = MultiCameraPolicy.normalizeSerial(targetSerial)
        val wantName = targetName?.trim()?.takeIf { it.isNotEmpty() }
        val startedMs = SystemClock.elapsedRealtime()
        if (!silent) {
            setLink(BleLink.SCANNING, "正在搜索 Lumix 蓝牙广播…")
        } else {
            isSilentScanning = true
        }
        log(
            "BLE scan (${if (useHardwareFilters) "hw-filter" else "fast-sw"}${if (silent) " silent" else ""}" +
                "${wantSerial?.let { " | target=$it" } ?: ""})",
        )
        val filters = if (useHardwareFilters) {
            listOf(
                ScanFilter.Builder().setServiceUuid(ParcelUuid(LumixBleProtocol.SERVICE_SESSION)).build(),
                ScanFilter.Builder().setManufacturerData(LumixBleProtocol.MANUFACTURER_ID, ByteArray(0)).build(),
            )
        } else {
            null
        }
        val settings = fastScanSettings()
        val hit = try {
            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    var fallbackJob: Job? = null
                    var widened = !useHardwareFilters
                    val cb = object : ScanCallback() {
                        override fun onScanResult(callbackType: Int, result: ScanResult) {
                            val rec = result.scanRecord
                            val mfr = rec?.getManufacturerSpecificData(LumixBleProtocol.MANUFACTURER_ID)
                            val hasUuid = rec?.serviceUuids?.any { it.uuid == LumixBleProtocol.SERVICE_SESSION } == true
                            val name = rec?.deviceName ?: runCatching { result.device.name }.getOrNull()
                            val hasName = LumixCameraModel.isLumixName(name)
                            if (mfr == null && !hasUuid && !hasName) return
                            val ad = LumixBleProtocol.parseManufacturerPayload(mfr)
                            val adSerial = MultiCameraPolicy.normalizeSerial(ad?.serial)

                            if (awakeOnly && ad?.state != LumixBleProtocol.AdvertState.NORMAL) return
                            if (targetAddress != null && !targetAddress.equals(result.device.address, true)) return
                            if (wantSerial != null && adSerial == null) return
                            if (wantSerial != null && adSerial != wantSerial) {
                                if (!awakeOnly) LumixHub.onNearbyCameraObserved(name, adSerial, ad?.state)
                                return
                            }
                            if (wantSerial == null && wantName != null && name != null &&
                                !name.equals(wantName, ignoreCase = true) &&
                                !name.contains(wantName, ignoreCase = true) &&
                                !wantName.contains(name, ignoreCase = true)
                            ) {
                                return
                            }

                            if (cont.isActive) {
                                fallbackJob?.cancel()
                                runCatching { scanner.stopScan(this) }
                                cont.resume(ScanHit(result.device, name, ad, result.timestampNanos))
                            }
                        }

                        override fun onScanFailed(errorCode: Int) {
                            log("BLE scan failed: $errorCode")
                            if (widened) return
                            widened = true
                            fallbackJob?.cancel()
                            runCatching { scanner.stopScan(this) }
                            runCatching { scanner.startScan(null, settings, this) }
                        }
                    }
                    cont.invokeOnCancellation {
                        fallbackJob?.cancel()
                        runCatching { scanner.stopScan(cb) }
                    }
                    scanner.startScan(filters, settings, cb)
                    if (useHardwareFilters) {
                        fallbackJob = scope.launch {
                            delay(minOf(2500L, timeoutMs / 2))
                            if (cont.isActive && !widened) {
                                widened = true
                                log("BLE widening scan (software filter)")
                                runCatching { scanner.stopScan(cb) }
                                runCatching { scanner.startScan(null, settings, cb) }
                            }
                        }
                    }
                }
            }
        } finally {
            if (silent) isSilentScanning = false
        }
        if (hit == null) {
            if (!silent) {
                setLink(BleLink.ERROR, "not found")
            }
            throw IOException("未发现附近 Lumix 蓝牙广播，请确认相机蓝牙已开启且未处于 Wi-Fi 菜单")
        }
        val elapsedMs = SystemClock.elapsedRealtime() - startedMs
        val cleanSerial = MultiCameraPolicy.normalizeSerial(hit.advert?.serial)
        log("BLE found ${hit.name ?: "?"} ${hit.device.address} in ${elapsedMs}ms state=${hit.advert?.state} serial=$cleanSerial")
        _status.update { it.copy(deviceName = hit.name, serial = cleanSerial, advertState = hit.advert?.state) }
        return hit
    }

    // ---- GATT plumbing -------------------------------------------------------------------

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return
            log("GATT state=$newState status=$status")
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                pending?.completeExceptionally(IOException("disconnected"))
                servicesReady?.completeExceptionally(IOException("disconnected ($status)"))
                if (gatt == g) {
                    gatt = null
                    cachedCreds = null
                    pairingSoftApTriggered = false
                }
                g.close()
                stopLocation()
                _status.update {
                    it.copy(
                        link = BleLink.OFF,
                        detail = null,
                        remoteActive = false,
                        gpsPushing = false,
                    )
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            log("GATT services=${g.services.size} status=$status")
            if (status == BluetoothGatt.GATT_SUCCESS) servicesReady?.complete(Unit)
            else servicesReady?.completeExceptionally(IOException("discovery failed $status"))
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            if (g === gatt) finish(status, value) else Unit

        @Deprecated("Before Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            if (g === gatt) finish(status, c.value ?: ByteArray(0)) else Unit

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            if (g === gatt) finish(status, ByteArray(0)) else Unit

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
            if (g === gatt) finish(status, ByteArray(0)) else Unit

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) =
            if (g === gatt) finish(BluetoothGatt.GATT_SUCCESS, byteArrayOf()) else Unit

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            if (g === gatt) onNotify(c.uuid, value) else Unit

        @Deprecated("Before Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) =
            if (g === gatt) onNotify(c.uuid, c.value ?: ByteArray(0)) else Unit
    }

    private fun finish(status: Int, value: ByteArray) {
        val p = pending ?: return
        if (status == BluetoothGatt.GATT_SUCCESS) p.complete(value) else p.completeExceptionally(IOException("GATT status $status"))
    }

    private fun char(uuid: UUID): BluetoothGattCharacteristic? =
        gatt?.services?.firstNotNullOfOrNull { s -> s.characteristics.firstOrNull { it.uuid == uuid } }

    fun has(uuid: UUID) = char(uuid) != null

    /** Runs one GATT operation at a time; Android drops overlapping requests silently. */
    private suspend fun op(name: String, timeoutMs: Long = 5000, start: (BluetoothGatt) -> Boolean): ByteArray = opLock.withLock {
        val g = gatt ?: throw IOException("not connected")
        val d = CompletableDeferred<ByteArray>()
        pending = d
        try {
            if (!start(g)) throw IOException("$name not started")
            withTimeout(timeoutMs) { d.await() }
        } finally {
            pending = null
        }
    }

    suspend fun read(uuid: UUID): ByteArray {
        val c = char(uuid) ?: throw IOException("missing ${uuid.short()}")
        val v = op("read ${uuid.short()}") { it.readCharacteristic(c) }
        log("BLE read ${uuid.short()} ← ${v.toHex()}")
        return v
    }

    suspend fun write(uuid: UUID, value: ByteArray) {
        val c = char(uuid) ?: throw IOException("missing ${uuid.short()}")
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        op("write ${uuid.short()}") { g ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run { c.writeType = type; c.value = value; g.writeCharacteristic(c) }
            }
        }
        log("BLE write ${uuid.short()} → ${value.toHex()}")
    }

    /** Subscribes whenever a CCCD exists, even if the NOTIFY bit is missing (some Panasonic firmware). */
    private suspend fun enableNotify(uuid: UUID) {
        val c = char(uuid) ?: return
        val g = gatt ?: return
        g.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(LumixBleProtocol.CCCD) ?: return
        val value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 &&
            c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0
        ) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        runCatching {
            op("cccd ${uuid.short()}") { gg ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gg.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run { d.value = value; gg.writeDescriptor(d) }
                }
            }
        }.onFailure { log("CCCD ${uuid.short()} failed: ${it.message}") }
    }

    private fun refreshGattCache(g: BluetoothGatt) {
        runCatching {
            val method = g.javaClass.getMethod("refresh")
            method.invoke(g)
        }
    }

    // ---- Connect + handshake ---------------------------------------------------------------

    class PowerOff : IllegalStateException("相机电源已关闭，请先打开机身开关 / Turn on the camera first")

    suspend fun connect(device: BluetoothDevice, silent: Boolean = false) {
        disconnect()
        if (!silent) setLink(BleLink.CONNECTING, "正在建立蓝牙 GATT 连接…")
        else setLink(BleLink.CONNECTING, null)
        val ready = CompletableDeferred<Unit>()
        servicesReady = ready
        log("GATT connect ${device.address}")
        val connectedGatt = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
        gatt = connectedGatt
        try {
            withTimeout(20_000) { ready.await() }
            // Android occasionally serves a stale/partial GATT table right after an RPA reconnect.
            if (char(LumixBleProtocol.CHAR_CLIENT_ID) == null && connectedGatt != null) {
                log("GATT missing 8d08a420 after discovery; refreshing cache once")
                refreshGattCache(connectedGatt)
                delay(300)
                val retryReady = CompletableDeferred<Unit>()
                servicesReady = retryReady
                if (connectedGatt.discoverServices()) {
                    withTimeout(10_000) { retryReady.await() }
                }
            }
        } catch (e: Exception) {
            disconnect()
            if (!silent) {
                setLink(BleLink.ERROR, "蓝牙连接失败：${e.message}")
            }
            throw IOException("蓝牙 GATT 连接失败: ${e.message}")
        }
        runCatching { op("mtu") { it.requestMtu(247) } }
    }

    /** CCCDs → MEI0 id → device name → challenge → SSID → password. */
    suspend fun handshake(silent: Boolean = false): WifiCredentials {
        if (!silent) setLink(BleLink.HANDSHAKE, "正在完成 MEI0 握手与密钥同步…")
        else setLink(BleLink.HANDSHAKE, null)
        for (u in LumixBleProtocol.NOTIFY_CHARS) enableNotify(u)
        val seed = prefs.clientSeed
        write(LumixBleProtocol.CHAR_CLIENT_ID, LumixBleProtocol.clientId(seed))
        write(LumixBleProtocol.CHAR_DEVICE_NAME, LumixBleProtocol.deviceName(prefs.deviceName))
        val key = LumixBleProtocol.challengeKey(read(LumixBleProtocol.CHAR_CHALLENGE))
        val ssid = LumixBleProtocol.decodeSsid(read(LumixBleProtocol.CHAR_AP_SSID))
        val password = LumixBleProtocol.decodePassword(read(LumixBleProtocol.CHAR_AP_PASSWORD), key)
        log("BLE handshake ok: ssid=$ssid password=${"•".repeat(password.length)} state=${_status.value.advertState}")
        prefs.lastSsid = ssid
        if (password.isNotEmpty()) prefs.lastPassword = password
        _status.update { it.copy(link = BleLink.READY, detail = null, ssid = ssid) }
        val st = _status.value
        val creds = WifiCredentials(ssid, password, st.deviceName, st.serial)
        cachedCreds = creds
        LumixHub.recordCameraHandshake(creds, host = prefs.lastHost, paired = st.advertState != LumixBleProtocol.AdvertState.PAIRING)
        // During initial PAIRING mode, Panasonic Image App proceeds directly to SoftAP registration
        // (0d6f1880=0x01 → e182ec40=0x05 → Wi-Fi req_acc) without injecting background clock/GPS writes.
        if (st.advertState != LumixBleProtocol.AdvertState.PAIRING) {
            scope.launch { runCatching { syncClock() }; startLocation() }
        }
        return creds
    }

    /**
     * Idempotent scan → connect → handshake, serialized so rapid button taps can never overwrite
     * an active `BleLink.READY` session with a timed-out second scan (verified on DC-TX3).
     */
    suspend fun linkIfAwake(serial: String, allowed: () -> Boolean): Boolean = linkLock.withLock {
        val target = MultiCameraPolicy.normalizeSerial(serial) ?: return@withLock false
        if (!allowed() || isReady || isBusy) return@withLock false
        val started = SystemClock.elapsedRealtimeNanos()
        val hit = scan(timeoutMs = 6000, targetSerial = target, silent = true, awakeOnly = true)
        val ad = hit.advert ?: return@withLock false
        if (!ad.allowsAutoLink(target, started, hit.seenNanos, SystemClock.elapsedRealtimeNanos()) ||
            !allowed() || isReady || isBusy) return@withLock false
        try {
            connect(hit.device, silent = true)
            handshake(silent = true)
            true
        } catch (e: Exception) {
            disconnect()
            throw e
        }
    }

    suspend fun link(
        targetSerial: String? = null,
        targetName: String? = null,
        timeoutMs: Long = 16_000,
        useHardwareFilters: Boolean = false,
        silent: Boolean = false,
        targetAddress: String? = null,
    ): WifiCredentials = linkLock.withLock {
        val cur = _status.value
        val existing = cachedCreds
        if (targetAddress == null && existing != null && shouldReuseActiveLink(isReady, cur.serial, cur.deviceName, targetSerial, targetName)) {
            log("BLE already ready (${cur.deviceName ?: existing.ssid}), reusing active GATT")
            return@withLock existing
        }
        val hit = scan(
            timeoutMs = timeoutMs,
            targetSerial = targetSerial,
            targetName = targetName,
            targetAddress = targetAddress,
            useHardwareFilters = useHardwareFilters,
            silent = silent,
        )
        if (hit.advert?.state?.reportsPowerOff == true) {
            val error = PowerOff()
            setLink(BleLink.ERROR, error.message)
            throw error
        }
        try {
            connect(hit.device, silent = silent)
            handshake(silent = silent)
        } catch (e: Exception) {
            disconnect()
            if (e !is kotlinx.coroutines.CancellationException) setLink(BleLink.ERROR, e.message)
            throw e
        }
    }

    /**
     * Triggers the camera's SoftAP during initial Bluetooth registration (`state == PAIRING`):
     * writes `0d6f1880 = 0x01` (SoftAP) then `e182ec40 = 0x05` (`CONNECT_MODE_PAIRING`), matching
     * Panasonic Image App's registration sequence.
     */
    suspend fun triggerPairingSoftAp(): String? {
        if (!isReady) return null
        if (!pairingSoftApTriggered) {
            pairingSoftApTriggered = true
            log("BLE pairing handoff: triggering SoftAP (0x01) + CONNECT_MODE_PAIRING (0x05)")
            runCatching { write(LumixBleProtocol.CHAR_WIFI_MODE, byteArrayOf(LumixBleProtocol.WIFI_MODE_SOFTAP)) }
            runCatching { write(LumixBleProtocol.CHAR_CONNECT_MODE, byteArrayOf(LumixBleProtocol.CONNECT_MODE_PAIRING)) }
        } else {
            log("BLE pairing SoftAP already triggered on this session")
        }
        return readCameraIpSafe()
    }

    private suspend fun readCameraIpSafe(): String? {
        val ip = if (has(LumixBleProtocol.CHAR_CAMERA_IP)) runCatching {
            LumixBleProtocol.decodeIp(read(LumixBleProtocol.CHAR_CAMERA_IP))
        }.getOrNull()?.takeIf { it.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")) && it != "0.0.0.0" } else null
        if (ip != null) _status.update { it.copy(cameraIp = ip) }
        return ip
    }

    /**
     * Asks a paired camera (powered-on in normal shooting mode, or sleeping with Remote Wakeup ON)
     * to turn on its SoftAP for Live View / Image Transfer:
     * - If BLE remote shutter mode is active, exits it (`0x03`) first so the camera releases its radio.
     * - When `pairing == true` or `isInPairingMode`, sends `0d6f1880=0x01` + `e182ec40=0x05`.
     * - Otherwise sends `0d6f1880=0x01` + `e182ec40=0x03` (`CONNECT_MODE_RECONNECT`) and listens
     *   briefly (400ms) for an immediate `e182ec41 == 0x01` rejection. On DC-TX3, `0x00` does not
     *   arrive until after Wi-Fi `req_acc` succeeds and `CHAR_CAMERA_IP` reads all zeros for SoftAP,
     *   so we skip the wasted extra 800ms + IP read and return [WakeWifiResult.Ready] with the
     *   exact [WakeWifiResult.Ready.wakeSentElapsedMs] timestamp for precise SoftAP scan pacing.
     */
    suspend fun wakeWifi(pairing: Boolean): WakeWifiResult {
        if (!isReady) return WakeWifiResult.Timeout
        if (_status.value.remoteActive) {
            log("Exiting BLE remote shutter mode before waking Wi-Fi")
            runCatching { finishRemote() }
            delay(250)
        }
        if (pairing || isInPairingMode) {
            val ip = triggerPairingSoftAp()
            return WakeWifiResult.Ready(ip = ip, wakeSentElapsedMs = SystemClock.elapsedRealtime())
        }
        val st = CompletableDeferred<Int>()
        connectStatus = st
        try {
            log("BLE Wi-Fi wake: writing SoftAP (0x01) + CONNECT_MODE_RECONNECT (0x03)")
            write(LumixBleProtocol.CHAR_WIFI_MODE, byteArrayOf(LumixBleProtocol.WIFI_MODE_SOFTAP))
            if (!st.isCompleted) {
                write(
                    LumixBleProtocol.CHAR_CONNECT_MODE,
                    byteArrayOf(LumixBleProtocol.CONNECT_MODE_RECONNECT),
                )
            }
            val wakeSentMs = SystemClock.elapsedRealtime()
            val code = withTimeoutOrNull(400) { st.await() }
            if (code == 1) {
                log("Camera reports: cannot remote wake-up / busy (0x01)")
                return WakeWifiResult.RemoteWakeDisabled
            }
            log("BLE Wi-Fi wake accepted (notify=${code ?: "none/SoftAP booting"})")
            return WakeWifiResult.Ready(ip = null, wakeSentElapsedMs = wakeSentMs)
        } finally {
            connectStatus = null
        }
    }

    fun disconnect() {
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
        cachedCreds = null
        pairingSoftApTriggered = false
        lastGpsPushElapsedMs = 0L
        lastClockSyncElapsedMs = 0L
        stopLocation()
        _status.update { it.copy(link = BleLink.OFF, detail = null, remoteActive = false, gpsPushing = false) }
    }

    // ---- Notifications -------------------------------------------------------------------

    private fun onNotify(uuid: UUID, v: ByteArray) {
        log("BLE notify ${uuid.short()} ← ${v.toHex()}")
        val b0 = v.firstOrNull()?.toInt()?.and(0xFF) ?: -1
        when (uuid) {
            LumixBleProtocol.CHAR_CLOCK_REQUEST -> scope.launch { runCatching { syncClock() } }
            LumixBleProtocol.CHAR_GPS_REQUEST -> when (b0) {
                LumixBleProtocol.GPS_REQ_START -> { _status.update { it.copy(gpsPushing = true) }; startLocation(); scope.launch { pushLastFix() } }
                LumixBleProtocol.GPS_REQ_STOP -> _status.update { it.copy(gpsPushing = false) }
                LumixBleProtocol.GPS_REQ_LAST_FIX -> scope.launch { pushLastFix(force = true) }
            }
            LumixBleProtocol.CHAR_CONNECT_STATUS -> connectStatus?.complete(b0)
            LumixBleProtocol.CHAR_REMOTE_ACK -> remoteAck?.trySend(b0)
            LumixBleProtocol.CHAR_CAMERA_REQUEST -> _status.update { it.copy(lastEvent = "camera Wi-Fi request ${v.toHex()}") }
            LumixBleProtocol.CHAR_STA_CHECK -> _status.update { it.copy(lastEvent = if (b0 == 0) "STA ok" else "SoftAP") }
            LumixBleProtocol.CHAR_TRANSFER_EVENT -> scope.launch { runCatching { syncClock() } }
        }
    }

    // ---- Clock + GPS -----------------------------------------------------------------------

    suspend fun syncClock(force: Boolean = false) {
        if (!has(LumixBleProtocol.CHAR_CLOCK_DATA)) return
        if (pauseBackgroundWrites && !force) return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!force && lastClockSyncElapsedMs > 0L && (nowElapsed - lastClockSyncElapsedMs) < CLOCK_SYNC_COOLDOWN_MS) {
            return
        }
        lastClockSyncElapsedMs = nowElapsed
        write(LumixBleProtocol.CHAR_CLOCK_DATA, LumixBleProtocol.clockPacket(System.currentTimeMillis(), TimeZone.getDefault()))
        _status.update { it.copy(clockSyncedAt = System.currentTimeMillis()) }
    }

    private suspend fun pushLastFix(force: Boolean = false) {
        val loc = lastLocation ?: bestLastKnown() ?: return
        push(loc, force = force)
    }

    private suspend fun push(loc: Location, force: Boolean = false) {
        if (!has(LumixBleProtocol.CHAR_GPS_DATA)) return
        if (pauseBackgroundWrites) return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!force && lastGpsPushElapsedMs > 0L && (nowElapsed - lastGpsPushElapsedMs) < GPS_PUSH_MIN_INTERVAL_MS) {
            return
        }
        lastGpsPushElapsedMs = nowElapsed
        val alt = if (loc.hasAltitude()) loc.altitude else null
        runCatching { write(LumixBleProtocol.CHAR_GPS_DATA, LumixBleProtocol.gpsPacket(loc.time, loc.latitude, loc.longitude, alt)) }
            .onSuccess { _status.update { it.copy(gpsSentAt = System.currentTimeMillis()) } }
    }

    private fun onLocation(loc: Location) {
        lastLocation = loc
        _status.update { it.copy(lat = loc.latitude, lon = loc.longitude, fixAt = loc.time) }
        if (prefs.offlineGpsTrack) {
            val alt = if (loc.hasAltitude()) loc.altitude else null
            LumixHub.gpsTrack.record(loc.latitude, loc.longitude, alt, loc.time)
        }
        if (_status.value.gpsPushing && isReady && !pauseBackgroundWrites) {
            scope.launch { push(loc) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun bestLastKnown(): Location? {
        if (!hasLocation()) return null
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        return providers.mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }.maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (!hasLocation() || locationListener != null) return
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return
        val l = LocationListener { onLocation(it) }
        locationListener = l
        bestLastKnown()?.let(::onLocation)
        val enabled = lm.getProviders(true)
        // Prefer single FUSED_PROVIDER on Android 12+ to avoid 4x burst BLE writes on every fix tick.
        val providers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocationManager.FUSED_PROVIDER in enabled) {
            listOf(LocationManager.FUSED_PROVIDER)
        } else {
            enabled.filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
        }
        for (p in providers) runCatching { lm.requestLocationUpdates(p, 5000L, 0f, l, Looper.getMainLooper()) }
        log("GPS listening: ${providers.joinToString()}")
    }

    private fun stopLocation() {
        val l = locationListener ?: return
        locationListener = null
        runCatching { ctx.getSystemService(LocationManager::class.java)?.removeUpdates(l) }
    }

    // ---- BLE remote shutter ----------------------------------------------------------------

    private suspend fun remote(cmd: RemoteCommand) = write(LumixBleProtocol.CHAR_REMOTE_CMD, cmd.bytes())

    suspend fun startRemote(): Boolean = remoteLock.withLock {
        if (!isReady || !has(LumixBleProtocol.CHAR_REMOTE_CMD)) return@withLock false
        if (_status.value.remoteActive) return@withLock true
        val ack = Channel<Int>(Channel.BUFFERED)
        remoteAck = ack
        try {
            remote(RemoteCommand.ARM)
            val code = withTimeoutOrNull(3000) { ack.receive() }
            remote(RemoteCommand.START_REMOTE)
            // TX3 returning from playback reports 04, then 00 about 3s later.
            // A press/release sent during this transition is lost. Never replay it.
            if (code == 4) {
                val ready = withTimeoutOrNull(5000) {
                    var next = ack.receive()
                    while (next == 4) next = ack.receive()
                    next == 0
                }
                if (ready != true || !isReady) {
                    if (isReady) runCatching { remote(RemoteCommand.FINISH_REMOTE) }
                    return@withLock false
                }
                // A short tap immediately after 00 can still be dropped on TX3.
                // Settle before pressing, without extending the press (burst risk).
                delay(1200)
                if (!isReady) return@withLock false
            }
            _status.update { it.copy(remoteActive = true) }
            true
        } finally {
            remoteAck = null
            ack.close()
        }
    }

    suspend fun shutterDown() = remote(RemoteCommand.SHUTTER_PRESS)
    suspend fun shutterUp() = remote(RemoteCommand.SHUTTER_RELEASE)
    suspend fun recDown() = remote(RemoteCommand.REC_PRESS)
    suspend fun recUp() = remote(RemoteCommand.REC_RELEASE)

    suspend fun finishRemote() {
        if (!_status.value.remoteActive) return
        runCatching { remote(RemoteCommand.FINISH_REMOTE) }
        _status.update { it.copy(remoteActive = false) }
    }

    /** Small helper so UI code can fire-and-forget a press/release pair. */
    suspend fun tap(down: suspend () -> Unit, up: suspend () -> Unit, holdMs: Long = 120) {
        down(); delay(holdMs); up()
    }

    private fun UUID.short() = toString().substring(0, 8)

    companion object {
        private const val GPS_PUSH_MIN_INTERVAL_MS = 5_000L
        private const val CLOCK_SYNC_COOLDOWN_MS = 10_000L

        /**
         * Pure policy deciding whether an active `BleLink.READY` GATT connection should be reused
         * instead of tearing down and rescanning (prevents double-tap scan timeouts on DC-TX3).
         */
        fun shouldReuseActiveLink(
            isReady: Boolean,
            currentSerial: String?,
            currentName: String?,
            targetSerial: String?,
            targetName: String?,
        ): Boolean {
            if (!isReady) return false
            val wantSerial = MultiCameraPolicy.normalizeSerial(targetSerial)
            val curSerial = MultiCameraPolicy.normalizeSerial(currentSerial)
            if (wantSerial != null && wantSerial != curSerial) return false
            val wantName = targetName?.trim()?.takeIf { it.isNotEmpty() }
            val curName = currentName?.trim()?.takeIf { it.isNotEmpty() }
            if (wantSerial == null && wantName != null && curName != null &&
                !curName.equals(wantName, ignoreCase = true)
            ) {
                return false
            }
            return true
        }
    }
}
