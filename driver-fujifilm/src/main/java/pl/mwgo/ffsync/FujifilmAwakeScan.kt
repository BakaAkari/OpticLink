package pl.mwgo.ffsync

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * One advertisement of the selected camera reduced to the fields that could carry
 * its power state, with nothing that identifies the body or its owner: no address,
 * no name, no manufacturer payload bytes, signal
 * in coarse steps.
 */
data class FujifilmAdvertSample(
    val connectable: Boolean?,
    val legacy: Boolean?,
    val primaryPhy: Int?,
    val secondaryPhy: Int?,
    val flags: Int,
    val txPower: Int?,
    val rssi: Int,
    /** Company id to that block's payload, as Android returns it (id stripped). */
    val manufacturer: Map<Int, ByteArray>,
    val serviceUuids: List<String>,
    val serviceDataUuids: List<String>,
) {
    /** One line for [Diagnostics]; see the class for what is left out. */
    fun describe(): String = buildString {
        append("Fuji awake sample:")
        append(" conn=").append(connectable?.toString() ?: "?")
        append(" legacy=").append(legacy?.toString() ?: "?")
        append(" phy=").append(primaryPhy ?: "?").append('/').append(secondaryPhy ?: "?")
        append(" flags=").append(if (flags < 0) "-" else "0x%02x".format(Locale.ROOT, flags))
        append(" tx=").append(txPower ?: "-")
        append(" rssi~").append(rssiBucket(rssi))
        append(" mfr=")
        append(
            if (manufacturer.isEmpty()) "-" else manufacturer.entries.sortedBy { it.key }.joinToString(",") { (id, data) ->
                "%04x/len%d".format(Locale.ROOT, id, data.size)
            },
        )
        append(" svc=").append(uuidPrefixes(serviceUuids))
        append(" sdata=").append(uuidPrefixes(serviceDataUuids))
    }

    // ByteArray in a data class compares by reference; samples are compared by content.
    override fun equals(other: Any?): Boolean = other is FujifilmAdvertSample && describe() == other.describe()
    override fun hashCode(): Int = describe().hashCode()

    companion object {
        fun rssiBucket(rssi: Int): Int = (rssi / 10) * 10

        /** The vendor part only (first 8 hex digits), never a whole 128-bit UUID. */
        private fun uuidPrefixes(uuids: List<String>): String =
            if (uuids.isEmpty()) "-" else uuids.map { it.filter(Char::isLetterOrDigit).take(8).lowercase() }.sorted().joinToString(",")
    }
}

// Standby can briefly advertise XApp too. Do not treat that UUID as proof of power.
object FujifilmPowerSignature {
    const val REMOTE = "117c4142-edd4-4c77-8696-dd18eebb770a"
    const val STANDBY = "731893f9-744e-4899-b7e3-174106ff2b82"
    enum class Verdict { AWAKE, STANDBY, UNVALIDATED }

    fun classify(sample: FujifilmAdvertSample): Verdict {
        val services = (sample.serviceUuids + sample.serviceDataUuids).map { it.lowercase() }
        return when {
            STANDBY in services -> Verdict.STANDBY
            sample.connectable == true && REMOTE in services && sample.manufacturer.isEmpty() -> Verdict.AWAKE
            else -> Verdict.UNVALIDATED
        }
    }

    class Window(private val start: Long) {
        private var first: Long? = null
        private var blocked = false
        fun accept(sample: FujifilmAdvertSample, seen: Long, now: Long): Boolean {
            if (blocked || seen < start || now - seen !in 0L..1_000_000_000L) return false
            when (classify(sample)) {
                Verdict.STANDBY -> blocked = true
                Verdict.UNVALIDATED -> first = null
                Verdict.AWAKE -> {
                    val prior = first
                    if (prior == null || seen - prior > 2_000_000_000L) first = seen
                    else if (seen - prior >= 250_000_000L) return true
                }
            }
            return false
        }
    }
}

/**
 * Looks for the camera at [address], and only it, for at most six seconds with a
 * foreground scan: passive where the platform allows it, no connection and no
 * request to the camera. True only on an advertisement with a validated power-on
 * signature (see [FujifilmPowerSignature]), never for being seen; each distinct
 * sample is noted for calibration. The scan is stopped however this ends,
 * cancellation included.
 */
@SuppressLint("MissingPermission")
suspend fun FujifilmCamera.scanAwake(context: Context, address: String): Boolean {
    val app = context.applicationContext
    val target = MultiCameraPolicy.normalizeAddress(address)
    if (!BluetoothAdapter.checkBluetoothAddress(target) || !Permissions.hasBluetoothScan(app)) return false
    val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return false
    if (!adapter.isEnabled) return false
    val scanner = adapter.bluetoothLeScanner ?: return false

    val window = FujifilmPowerSignature.Window(android.os.SystemClock.elapsedRealtimeNanos())
    val results = Channel<ScanResult>(Channel.BUFFERED)
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (result.device.address.equals(target, true)) results.trySend(result)
        }

        override fun onBatchScanResults(batch: MutableList<ScanResult>) {
            batch.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, it) }
        }

        override fun onScanFailed(errorCode: Int) {
            Diagnostics.note("Fuji awake scan failed ($errorCode)")
            results.close()
        }
    }
    // Some Android controllers filter by the over-the-air address before resolving
    // a bonded device's identity. Match the framework-resolved address instead.
    val settings = ScanSettings.Builder()
        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
        .also(::preferPassive)
        .build()
    if (runCatching { scanner.startScan(null, settings, callback) }.isFailure) {
        Diagnostics.note("Fuji awake scan did not start")
        return false
    }
    try {
        return withTimeoutOrNull(AWAKE_SCAN_MS) {
            val seen = LinkedHashSet<FujifilmAdvertSample>()
            for (result in results) {
                if (!result.device.address.equals(target, ignoreCase = true)) continue
                val sample = awakeSample(result)
                if (seen.size < MAX_SAMPLES && seen.add(sample)) Diagnostics.note(sample.describe())
                if (window.accept(sample, result.timestampNanos, android.os.SystemClock.elapsedRealtimeNanos())) return@withTimeoutOrNull true
            }
            false
        } ?: false
    } finally {
        results.close()
        runCatching { scanner.stopScan(callback) }
    }
}

private const val AWAKE_SCAN_MS = 6_000L
private const val MAX_SAMPLES = 4

/** Android 16 can scan without asking for scan responses; reached by name so older SDKs still build. */
private fun preferPassive(builder: ScanSettings.Builder) {
    runCatching {
        val passive = ScanSettings::class.java.getField("SCAN_TYPE_PASSIVE").getInt(null)
        ScanSettings.Builder::class.java.getMethod("setScanType", Int::class.javaPrimitiveType).invoke(builder, passive)
    }
}

private fun awakeSample(result: ScanResult): FujifilmAdvertSample {
    val record = result.scanRecord
    val manufacturer = buildMap {
        val data = record?.manufacturerSpecificData ?: return@buildMap
        for (i in 0 until data.size()) put(data.keyAt(i), data.valueAt(i) ?: ByteArray(0))
    }
    return FujifilmAdvertSample(
        connectable = result.isConnectable,
        legacy = result.isLegacy,
        primaryPhy = result.primaryPhy,
        secondaryPhy = result.secondaryPhy,
        flags = record?.advertiseFlags ?: -1,
        txPower = record?.txPowerLevel?.takeIf { it != Int.MIN_VALUE },
        rssi = result.rssi,
        manufacturer = manufacturer,
        serviceUuids = record?.serviceUuids.orEmpty().map { it.toString() },
        serviceDataUuids = record?.serviceData?.keys.orEmpty().map { it.toString() },
    )
}
