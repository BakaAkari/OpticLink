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

/**
 * Plain-GATT LUMIX link (no OS bonding): RPA-immune multi-camera scan, serialized operation queue,
 * MEI0 handshake, SoftAP wake + credential fetch, GPS push, clock sync and BLE shutter.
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
    @Volatile private var pending: CompletableDeferred<ByteArray>? = null
    @Volatile private var servicesReady: CompletableDeferred<Unit>? = null
    @Volatile private var remoteAck: CompletableDeferred<Int>? = null
    @Volatile private var connectStatus: CompletableDeferred<Int>? = null
    @Volatile private var lastLocation: Location? = null
    private var locationListener: LocationListener? = null
    private var nearbyScanJob: Job? = null

    val isReady: Boolean get() = gatt != null && _status.value.link == BleLink.READY
    val isBusy: Boolean
        get() = _status.value.link in setOf(BleLink.SCANNING, BleLink.CONNECTING, BleLink.HANDSHAKE)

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
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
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
                    val key = MultiCameraPolicy.cameraKey(cleanSerial, null, displayName)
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

    data class ScanHit(val device: BluetoothDevice, val name: String?, val advert: LumixBleProtocol.Advert?)

    /**
     * Matches by session service UUID, 0x003A manufacturer data, or widened LUMIX name,
     * never by MAC (the camera rotates its RPA). When [targetSerial] is provided, prioritizes
     * that exact camera body.
     */
    suspend fun scan(
        timeoutMs: Long = 20_000,
        targetSerial: String? = null,
        targetName: String? = null,
    ): ScanHit {
        if (!hasPermissions()) throw IOException("Bluetooth permission missing")
        val bt = adapter ?: throw IOException("No Bluetooth adapter")
        if (!bt.isEnabled) throw IOException("Bluetooth is off")
        val scanner = bt.bluetoothLeScanner ?: throw IOException("BLE scanner unavailable")
        val wantSerial = MultiCameraPolicy.normalizeSerial(targetSerial)
        val wantName = targetName?.trim()?.takeIf { it.isNotEmpty() }
        setLink(BleLink.SCANNING)
        log("BLE scan (uuid 054ac620 | mfr 0x003A${wantSerial?.let { " | target=$it" } ?: ""})")
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(LumixBleProtocol.SERVICE_SESSION)).build(),
            ScanFilter.Builder().setManufacturerData(LumixBleProtocol.MANUFACTURER_ID, ByteArray(0)).build(),
        )
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val hit = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                var fallbackJob: Job? = null
                var widened = false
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

                        if (wantSerial != null && adSerial != null && adSerial != wantSerial) {
                            // Still inform hub in case auto-switch wants to react when idle
                            LumixHub.onNearbyCameraObserved(name, adSerial, ad?.state)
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
                            cont.resume(ScanHit(result.device, name, ad))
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
                // Some Qualcomm/ColorOS controllers silently drop empty manufacturer-data filters:
                // widen to unfiltered software matching after 3.5s if no hardware hit arrived yet.
                fallbackJob = scope.launch {
                    delay(3500)
                    if (cont.isActive && !widened) {
                        widened = true
                        log("BLE widening scan (software filter)")
                        runCatching { scanner.stopScan(cb) }
                        runCatching { scanner.startScan(null, settings, cb) }
                    }
                }
            }
        }
        if (hit == null) {
            setLink(BleLink.ERROR, "not found")
            throw IOException("No LUMIX camera advertising nearby")
        }
        val cleanSerial = MultiCameraPolicy.normalizeSerial(hit.advert?.serial)
        log("BLE found ${hit.name ?: "?"} ${hit.device.address} state=${hit.advert?.state} serial=$cleanSerial")
        _status.update { it.copy(deviceName = hit.name, serial = cleanSerial, advertState = hit.advert?.state) }
        return hit
    }

    // ---- GATT plumbing -------------------------------------------------------------------

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            log("GATT state=$newState status=$status")
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                pending?.completeExceptionally(IOException("disconnected"))
                servicesReady?.completeExceptionally(IOException("disconnected ($status)"))
                if (gatt == g) gatt = null
                g.close()
                stopLocation()
                _status.update { it.copy(link = BleLink.OFF, detail = "disconnected", remoteActive = false, gpsPushing = false) }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            log("GATT services=${g.services.size} status=$status")
            if (status == BluetoothGatt.GATT_SUCCESS) servicesReady?.complete(Unit)
            else servicesReady?.completeExceptionally(IOException("discovery failed $status"))
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            finish(status, value)

        @Deprecated("Before Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            finish(status, c.value ?: ByteArray(0))

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            finish(status, ByteArray(0))

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
            finish(status, ByteArray(0))

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = finish(BluetoothGatt.GATT_SUCCESS, byteArrayOf())

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            onNotify(c.uuid, value)

        @Deprecated("Before Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) =
            onNotify(c.uuid, c.value ?: ByteArray(0))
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

    // ---- Connect + handshake ---------------------------------------------------------------

    suspend fun connect(device: BluetoothDevice) {
        disconnect()
        setLink(BleLink.CONNECTING)
        val ready = CompletableDeferred<Unit>()
        servicesReady = ready
        log("GATT connect ${device.address}")
        gatt = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
        try {
            withTimeout(20_000) { ready.await() }
        } catch (e: Exception) {
            disconnect()
            setLink(BleLink.ERROR, "connect failed")
            throw IOException("GATT connect failed: ${e.message}")
        }
        runCatching { op("mtu") { it.requestMtu(247) } }
    }

    /** CCCDs → MEI0 id → device name → challenge → SSID → password. */
    suspend fun handshake(): WifiCredentials {
        setLink(BleLink.HANDSHAKE)
        for (u in LumixBleProtocol.NOTIFY_CHARS) enableNotify(u)
        val seed = prefs.clientSeed
        write(LumixBleProtocol.CHAR_CLIENT_ID, LumixBleProtocol.clientId(seed))
        write(LumixBleProtocol.CHAR_DEVICE_NAME, LumixBleProtocol.deviceName(prefs.deviceName))
        val key = LumixBleProtocol.challengeKey(read(LumixBleProtocol.CHAR_CHALLENGE))
        val ssid = LumixBleProtocol.decodeSsid(read(LumixBleProtocol.CHAR_AP_SSID))
        val password = LumixBleProtocol.decodePassword(read(LumixBleProtocol.CHAR_AP_PASSWORD), key)
        log("BLE handshake ok: ssid=$ssid password=${"•".repeat(password.length)}")
        prefs.lastSsid = ssid
        prefs.lastPassword = password
        _status.update { it.copy(link = BleLink.READY, detail = null, ssid = ssid) }
        val st = _status.value
        val creds = WifiCredentials(ssid, password, st.deviceName, st.serial)
        LumixHub.recordCameraHandshake(creds, host = prefs.lastHost, paired = false)
        scope.launch { runCatching { syncClock() }; startLocation() }
        return creds
    }

    /** Scan → connect → handshake, serialized so two buttons cannot race each other. */
    suspend fun link(targetSerial: String? = null, targetName: String? = null): WifiCredentials = linkLock.withLock {
        val hit = scan(targetSerial = targetSerial, targetName = targetName)
        connect(hit.device)
        handshake()
    }

    /** Asks the camera to raise its SoftAP: mode 0x03 reconnect/remote wake, 0x05 initial pairing. */
    suspend fun wakeWifi(pairing: Boolean): String? {
        val st = CompletableDeferred<Int>()
        connectStatus = st
        write(LumixBleProtocol.CHAR_WIFI_MODE, byteArrayOf(LumixBleProtocol.WIFI_MODE_SOFTAP))
        write(
            LumixBleProtocol.CHAR_CONNECT_MODE,
            byteArrayOf(if (pairing) LumixBleProtocol.CONNECT_MODE_PAIRING else LumixBleProtocol.CONNECT_MODE_RECONNECT),
        )
        val code = withTimeoutOrNull(6000) { st.await() }
        connectStatus = null
        if (code == 1) log("Camera reports: cannot remote wake-up (0x01)")
        val ip = if (has(LumixBleProtocol.CHAR_CAMERA_IP)) runCatching {
            LumixBleProtocol.decodeIp(read(LumixBleProtocol.CHAR_CAMERA_IP))
        }.getOrNull()?.takeIf { it.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")) } else null
        _status.update { it.copy(cameraIp = ip) }
        return ip
    }

    fun disconnect() {
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
        stopLocation()
        _status.update { it.copy(link = BleLink.OFF, remoteActive = false, gpsPushing = false) }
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
                LumixBleProtocol.GPS_REQ_LAST_FIX -> scope.launch { pushLastFix() }
            }
            LumixBleProtocol.CHAR_CONNECT_STATUS -> connectStatus?.complete(b0)
            LumixBleProtocol.CHAR_REMOTE_ACK -> remoteAck?.complete(b0)
            LumixBleProtocol.CHAR_CAMERA_REQUEST -> _status.update { it.copy(lastEvent = "camera Wi-Fi request ${v.toHex()}") }
            LumixBleProtocol.CHAR_STA_CHECK -> _status.update { it.copy(lastEvent = if (b0 == 0) "STA ok" else "SoftAP") }
            LumixBleProtocol.CHAR_TRANSFER_EVENT -> scope.launch { runCatching { syncClock() } }
        }
    }

    // ---- Clock + GPS -----------------------------------------------------------------------

    suspend fun syncClock() {
        if (!has(LumixBleProtocol.CHAR_CLOCK_DATA)) return
        write(LumixBleProtocol.CHAR_CLOCK_DATA, LumixBleProtocol.clockPacket(System.currentTimeMillis(), TimeZone.getDefault()))
        _status.update { it.copy(clockSyncedAt = System.currentTimeMillis()) }
    }

    private suspend fun pushLastFix() {
        val loc = lastLocation ?: bestLastKnown() ?: return
        push(loc)
    }

    private suspend fun push(loc: Location) {
        if (!has(LumixBleProtocol.CHAR_GPS_DATA)) return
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
        if (_status.value.gpsPushing && isReady) scope.launch { push(loc) }
    }

    @SuppressLint("MissingPermission")
    private fun bestLastKnown(): Location? {
        if (!hasLocation()) return null
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        val providers = buildList {
            add(LocationManager.GPS_PROVIDER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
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
        val providers = lm.getProviders(true).filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER || it == LocationManager.PASSIVE_PROVIDER || it == "fused" }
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

    suspend fun startRemote(): Boolean {
        if (!isReady || !has(LumixBleProtocol.CHAR_REMOTE_CMD)) return false
        val ack = CompletableDeferred<Int>()
        remoteAck = ack
        remote(RemoteCommand.ARM)
        val code = withTimeoutOrNull(3000) { ack.await() }
        remoteAck = null
        if (code != null && code != 0) log("Remote arm ack=$code")
        remote(RemoteCommand.START_REMOTE)
        _status.update { it.copy(remoteActive = true) }
        return true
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
}
