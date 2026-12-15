package io.github.bakaakari.lumixlink.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.SystemClock
import io.github.bakaakari.lumixlink.protocol.LumixUpnpBrowser
import io.github.bakaakari.lumixlink.protocol.LumixWifiClient
import io.github.bakaakari.lumixlink.protocol.MultiCameraPolicy
import io.github.bakaakari.lumixlink.protocol.UrlOpener
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/** A camera Wi-Fi network held for this app only; [release] drops the request and the Wi-Fi lock. */
class BoundCameraNetwork(
    val network: Network,
    bssid: String? = null,
    frequencyMhz: Int? = null,
    private val onRelease: () -> Unit,
) {
    @Volatile var bssid: String? = MultiCameraPolicy.normalizeBssid(bssid)
        private set

    @Volatile var frequencyMhz: Int? = frequencyMhz?.takeIf { it in 2400..7125 }
        private set

    @Volatile private var released = false

    internal fun updateMetadata(newBssid: String?, newFrequencyMhz: Int?) {
        MultiCameraPolicy.normalizeBssid(newBssid)?.let { bssid = it }
        newFrequencyMhz?.takeIf { it in 2400..7125 }?.let { frequencyMhz = it }
    }

    fun release() {
        if (released) return
        released = true
        onRelease()
    }
}

enum class PreferredWifiBand { ANY, BAND_24_GHZ, BAND_5_GHZ }

data class ExistingCameraWifi(
    val bound: BoundCameraNetwork,
    val ssid: String?,
    val modelName: String?,
    val modelNumber: String? = null,
    val firmVersion: String? = null,
)

data class ActiveCameraWifiHint(
    val displayName: String,
    val ssid: String?,
    val modelNumber: String?,
    val host: String,
)

/**
 * Joins the camera SoftAP with a peer-to-peer [WifiNetworkSpecifier] request (no internet
 * capability), so the phone keeps its normal internet route and VPN while every camera
 * socket is bound to the returned [Network].
 *
 * Speed optimizations:
 * 1. Detects & reuses an already-connected camera SoftAP in Android system Wi-Fi settings.
 * 2. Captures unredacted BSSID & frequency via `NetworkCallback(FLAG_INCLUDE_LOCATION_INFO)`
 *    on Android 12+ (`onCapabilitiesChanged`) and pins unicast `setBssid` on subsequent joins.
 *    (Note: `WifiNetworkSpecifier.Builder.setBand` is intentionally NOT called because AOSP
 *    `WifiNetworkFactory` still rejects it through Android 17 with
 *    `"Requesting specific frequency bands is not yet supported"`.)
 * 3. For previously-approved cameras (where Android auto-bypasses the system dialog), uses
 *    5.5s / 6.0s scan-miss retry windows to break AOSP/OEM `AlarmManager` 10–20s periodic scan
 *    sleeps while leaving ample headroom for a ~4.4s scan + WPA2 + DHCP join to complete,
 *    followed by a full unconstrained fallback attempt at the end.
 */
class CameraWifiConnector(context: Context, private val log: (String) -> Unit) {
    private val ctx = context.applicationContext
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val wifi = ctx.getSystemService(WifiManager::class.java)

    private data class RequestAttemptResult(
        val bound: BoundCameraNetwork?,
        val elapsedMs: Long,
    )

    suspend fun connect(
        ssid: String,
        passphrase: String?,
        host: String = "192.168.54.1",
        timeoutMs: Int = 45_000,
        bssid: String? = null,
        @Suppress("UNUSED_PARAMETER") preferredBand: PreferredWifiBand = PreferredWifiBand.ANY,
        fastScanRetry: Boolean = false,
        skipExistingProbe: Boolean = false,
    ): BoundCameraNetwork {
        // 1. Reuse already-connected system Wi-Fi if it already matches SSID or hosts the camera
        if (!skipExistingProbe) {
            probeExistingCameraWifi(host = host, expectedSsid = ssid)?.let { existing ->
                log("Reusing already-connected camera Wi-Fi (${existing.ssid ?: existing.modelNumber ?: existing.modelName ?: host})")
                return existing.bound
            }
        }
        findExistingWifiBySsid(ssid)?.let { existing ->
            log("Reusing active system Wi-Fi matching SSID=$ssid")
            return existing
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            log("Android 9: join \"$ssid\" in system settings, using the current Wi-Fi")
            return currentWifi(host) ?: throw IOException("Android 9: connect to $ssid in Wi-Fi settings first")
        }

        val cleanBssid = MultiCameraPolicy.normalizeBssid(bssid)
        if (!fastScanRetry) {
            // First-time or dialog-possible flow: give enough time for user confirmation AND
            // OEM inexact AlarmManager periodic scans (which can stretch up to ~20s).
            val firstWindow = if (cleanBssid != null) {
                minOf(timeoutMs, 20_000)
            } else {
                maxOf(timeoutMs, 30_000)
            }
            val first = requestSpecifierOnce(
                ssid = ssid,
                passphrase = passphrase,
                bssid = cleanBssid,
                timeoutMs = firstWindow,
                attemptLabel = "single",
            )
            first.bound?.let { return it }

            if (cleanBssid != null) {
                log("Wi-Fi retrying without BSSID filter for $ssid")
                delay(150)
                requestSpecifierOnce(
                    ssid = ssid,
                    passphrase = passphrase,
                    bssid = null,
                    timeoutMs = maxOf(28_000, timeoutMs - firstWindow),
                    attemptLabel = "fallback",
                ).bound?.let { return it }
            }
            throw IOException("无法加入相机 Wi-Fi ($ssid)，请确认相机已开启「遥控拍摄与查看」")
        }

        // Approved/dialog-bypassed fast-retry sequence:
        // Breaks AOSP/ColorOS 10–20s AlarmManager periodic scan sleep if scan #1 finishes
        // slightly before the camera SoftAP starts broadcasting beacons, while keeping each
        // window >=5.5s so a hitting scan (~2.4s) + WPA2 + DHCP (~2.0s) never gets cut off.
        val deadline = SystemClock.elapsedRealtime() + maxOf(timeoutMs, 45_000)
        val plan = listOf(
            Triple(cleanBssid, 5_500, "fast#1"),
            Triple(cleanBssid, 6_000, "fast#2"),
            Triple(null, 28_000, "fallback"),
        )
        var skipPinnedRetry = false
        for ((idx, step) in plan.withIndex()) {
            val (stepBssid, windowMs, label) = step
            if (skipPinnedRetry && stepBssid != null) continue
            val remaining = (deadline - SystemClock.elapsedRealtime()).toInt()
            if (remaining < 1_500) break
            val effectiveTimeout = minOf(windowMs, remaining)
            val attempt = requestSpecifierOnce(
                ssid = ssid,
                passphrase = passphrase,
                bssid = stepBssid,
                timeoutMs = effectiveTimeout,
                attemptLabel = label,
            )
            attempt.bound?.let { return it }
            if (stepBssid != null && attempt.elapsedMs < 500L) {
                // Specifier rejected immediately by system; jump straight to plain SSID fallback.
                skipPinnedRetry = true
            }
            if (idx < plan.lastIndex) {
                delay(120)
            }
        }
        throw IOException("无法加入相机 Wi-Fi ($ssid)，请确认相机已开启「遥控拍摄与查看」")
    }

    private suspend fun requestSpecifierOnce(
        ssid: String,
        passphrase: String?,
        bssid: String?,
        timeoutMs: Int,
        attemptLabel: String,
    ): RequestAttemptResult {
        val spec = buildSpecifier(ssid, passphrase, bssid)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        val startedMs = SystemClock.elapsedRealtime()
        log(
            "Wi-Fi requestNetwork[$attemptLabel] ssid=$ssid" +
                "${bssid?.let { " bssid=$it" } ?: ""} timeout=${timeoutMs}ms",
        )
        return suspendCancellableCoroutine { cont ->
            val lockRef = AtomicReference<WifiManager.WifiLock?>()
            val boundRef = AtomicReference<BoundCameraNetwork?>()
            val capBssidRef = AtomicReference<String?>()
            val capFreqRef = AtomicReference<Int?>()
            lateinit var callback: ConnectivityManager.NetworkCallback
            callback = createLocationAwareCallback(
                onAvailable = { network ->
                    if (!cont.isActive) return@createLocationAwareCallback
                    val lock = acquireLockSafe()
                    lockRef.set(lock)
                    val info = wifiInfoOf(network, expectedSsid = ssid)
                    val observedBssid = capBssidRef.get()
                        ?: MultiCameraPolicy.normalizeBssid(info?.bssid)
                        ?: bssid
                    val observedFreq = capFreqRef.get() ?: info?.frequency?.takeIf { it in 2400..7125 }
                    val elapsedMs = SystemClock.elapsedRealtime() - startedMs
                    val bound = BoundCameraNetwork(
                        network = network,
                        bssid = observedBssid,
                        frequencyMhz = observedFreq,
                    ) {
                        runCatching { cm.unregisterNetworkCallback(callback) }
                        runCatching { lockRef.get()?.let { if (it.isHeld) it.release() } }
                        log("Wi-Fi released: $network")
                    }
                    boundRef.set(bound)
                    // Apply any capabilities update that raced with bound creation.
                    bound.updateMetadata(capBssidRef.get(), capFreqRef.get())
                    log(
                        "Wi-Fi available[$attemptLabel]: $network in ${elapsedMs}ms" +
                            "${bound.bssid?.let { " bssid=$it" } ?: ""}" +
                            "${bound.frequencyMhz?.let { " freq=${it}MHz" } ?: ""}",
                    )
                    cont.resume(RequestAttemptResult(bound = bound, elapsedMs = elapsedMs))
                },
                onCapabilitiesChanged = { _, nc ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val info = nc.transportInfo as? WifiInfo ?: return@createLocationAwareCallback
                        val nb = MultiCameraPolicy.normalizeBssid(info.bssid)
                        val nf = info.frequency.takeIf { it in 2400..7125 }
                        if (nb != null) capBssidRef.set(nb)
                        if (nf != null) capFreqRef.set(nf)
                        boundRef.get()?.updateMetadata(nb, nf)
                    }
                },
                onUnavailable = {
                    val elapsedMs = SystemClock.elapsedRealtime() - startedMs
                    log("Wi-Fi unavailable[$attemptLabel] after ${elapsedMs}ms")
                    runCatching { cm.unregisterNetworkCallback(callback) }
                    if (cont.isActive) cont.resume(RequestAttemptResult(bound = null, elapsedMs = elapsedMs))
                },
                onLost = { network ->
                    log("Wi-Fi lost: $network")
                },
            )
            cont.invokeOnCancellation { runCatching { cm.unregisterNetworkCallback(callback) } }
            cm.requestNetwork(request, callback, timeoutMs)
        }
    }

    private fun createLocationAwareCallback(
        onAvailable: (Network) -> Unit,
        onCapabilitiesChanged: (Network, NetworkCapabilities) -> Unit,
        onUnavailable: () -> Unit,
        onLost: (Network) -> Unit,
    ): ConnectivityManager.NetworkCallback {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onAvailable(network: Network) = onAvailable(network)
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                    onCapabilitiesChanged(network, networkCapabilities)
                override fun onUnavailable() = onUnavailable()
                override fun onLost(network: Network) = onLost(network)
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = onAvailable(network)
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                    onCapabilitiesChanged(network, networkCapabilities)
                override fun onUnavailable() = onUnavailable()
                override fun onLost(network: Network) = onLost(network)
            }
        }
    }

    private fun buildSpecifier(
        ssid: String,
        passphrase: String?,
        bssid: String?,
    ): WifiNetworkSpecifier = runCatching {
        WifiNetworkSpecifier.Builder().setSsid(ssid).apply {
            if (!passphrase.isNullOrEmpty()) setWpa2Passphrase(passphrase)
            if (bssid != null) {
                setBssid(MacAddress.fromString(bssid))
            }
        }.build()
    }.getOrElse { err ->
        log("Wi-Fi specifier hint skipped (${err.message}); falling back to plain SSID")
        WifiNetworkSpecifier.Builder().setSsid(ssid).apply {
            if (!passphrase.isNullOrEmpty()) setWpa2Passphrase(passphrase)
        }.build()
    }

    /**
     * Lightweight read-only check used by the Hub foreground banner to notice when the user
     * already connected to a LUMIX camera Wi-Fi in Android system settings. Never holds locks.
     */
    fun detectActiveCameraWifiHint(
        host: String = "192.168.54.1",
        expectedSsid: String? = null,
    ): ActiveCameraWifiHint? {
        val found = probeExistingCameraWifi(host = host, expectedSsid = expectedSsid, timeoutMs = 1200) ?: return null
        found.bound.release()
        val label = found.ssid ?: found.modelNumber ?: found.modelName ?: host
        return ActiveCameraWifiHint(
            displayName = label,
            ssid = found.ssid,
            modelNumber = found.modelNumber,
            host = host,
        )
    }

    /**
     * Fast check: if the phone is ALREADY connected to a Wi-Fi network in the camera's subnet
     * (e.g. `192.168.54.10/24` with gateway `192.168.54.1`) or matching [expectedSsid],
     * verifies `cam.cgi?mode=getinfo&type=capability` (and enriches with `:60606/Lumix/Server0/ddd`)
     * over that exact [Network] and returns it.
     *
     * Runs in <10 ms on unrelated Wi-Fi networks because non-matching subnets are skipped
     * without making any network call.
     */
    fun probeExistingCameraWifi(
        host: String = "192.168.54.1",
        expectedSsid: String? = null,
        timeoutMs: Int = 1800,
    ): ExistingCameraWifi? {
        val cleanHost = host.trim().ifBlank { "192.168.54.1" }
        val cleanExpected = stripSsidQuotes(expectedSsid)
        for (net in wifiNetworks()) {
            val lp = runCatching { cm.getLinkProperties(net) }.getOrNull()
            val ssid = ssidOf(net)
            val ssidMatch = cleanExpected != null && ssid != null && ssid.equals(cleanExpected, ignoreCase = true)
            val subnetMatch = matchesHostSubnet(lp, cleanHost)
            if (!ssidMatch && !subnetMatch) continue

            val capModel = probeCapability(net, cleanHost, timeoutMs)
            val ddd = if (capModel != null || subnetMatch) {
                LumixUpnpBrowser(
                    host = cleanHost,
                    port = LumixUpnpBrowser.DEFAULT_PORT,
                    opener = UrlOpener { net.openConnection(it) },
                    timeoutMs = minOf(timeoutMs, 1200),
                ).fetchDeviceDescription()
            } else null

            if (capModel != null || ddd != null) {
                val lock = acquireLockSafe()
                val info = wifiInfoOf(net, expectedSsid = ssid ?: cleanExpected)
                val bound = BoundCameraNetwork(
                    network = net,
                    bssid = MultiCameraPolicy.normalizeBssid(info?.bssid),
                    frequencyMhz = info?.frequency?.takeIf { it in 2400..7125 },
                ) {
                    runCatching { lock?.let { if (it.isHeld) it.release() } }
                }
                return ExistingCameraWifi(
                    bound = bound,
                    ssid = ssid ?: ddd?.friendlyName ?: cleanExpected,
                    modelName = capModel?.takeIf { it.isNotBlank() } ?: ddd?.modelNumber,
                    modelNumber = ddd?.modelNumber,
                    firmVersion = ddd?.firmVersion,
                )
            }
        }
        return null
    }

    /** Returns an already-connected system Wi-Fi network whose SSID matches [expectedSsid]. */
    private fun findExistingWifiBySsid(expectedSsid: String?): BoundCameraNetwork? {
        val want = stripSsidQuotes(expectedSsid) ?: return null
        val match = wifiNetworks().firstOrNull { net ->
            ssidOf(net)?.equals(want, ignoreCase = true) == true
        } ?: return null
        val lock = acquireLockSafe()
        val info = wifiInfoOf(match, expectedSsid = want)
        return BoundCameraNetwork(
            network = match,
            bssid = MultiCameraPolicy.normalizeBssid(info?.bssid),
            frequencyMhz = info?.frequency?.takeIf { it in 2400..7125 },
        ) {
            runCatching { lock?.let { if (it.isHeld) it.release() } }
        }
    }

    /** Uses whichever Wi-Fi the phone is already on, preferring the one matching [host]'s subnet. */
    fun currentWifi(host: String = "192.168.54.1"): BoundCameraNetwork? {
        val nets = wifiNetworks()
        val cleanHost = host.trim().ifBlank { "192.168.54.1" }
        val chosen = nets.firstOrNull { net ->
            matchesHostSubnet(runCatching { cm.getLinkProperties(net) }.getOrNull(), cleanHost)
        } ?: nets.firstOrNull() ?: return null
        val lock = acquireLockSafe()
        val info = wifiInfoOf(chosen, expectedSsid = ssidOf(chosen))
        return BoundCameraNetwork(
            network = chosen,
            bssid = MultiCameraPolicy.normalizeBssid(info?.bssid),
            frequencyMhz = info?.frequency?.takeIf { it in 2400..7125 },
        ) { runCatching { lock?.let { if (it.isHeld) it.release() } } }
    }

    fun inspectWifiMetadata(network: Network, expectedSsid: String? = null): Pair<String?, Int?> {
        val info = wifiInfoOf(network, expectedSsid = expectedSsid) ?: return null to null
        return MultiCameraPolicy.normalizeBssid(info.bssid) to info.frequency.takeIf { it in 2400..7125 }
    }

    private fun wifiNetworks(): List<Network> {
        @Suppress("DEPRECATION")
        return cm.allNetworks.filter { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    private fun wifiInfoOf(network: Network, expectedSsid: String? = null): WifiInfo? {
        val capInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cm.getNetworkCapabilities(network)?.transportInfo as? WifiInfo
        } else null
        if (capInfo != null && MultiCameraPolicy.normalizeBssid(capInfo.bssid) != null) {
            return capInfo
        }
        @Suppress("DEPRECATION")
        val legacyInfo = runCatching { wifi.connectionInfo }.getOrNull()
        if (legacyInfo != null && MultiCameraPolicy.normalizeBssid(legacyInfo.bssid) != null) {
            val cleanExpected = stripSsidQuotes(expectedSsid)
            val legacySsid = stripSsidQuotes(legacyInfo.ssid)
            if (cleanExpected == null || legacySsid == null || legacySsid.equals(cleanExpected, ignoreCase = true)) {
                return legacyInfo
            }
        }
        return capInfo ?: legacyInfo
    }

    private fun ssidOf(network: Network): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val info = cm.getNetworkCapabilities(network)?.transportInfo as? WifiInfo
            stripSsidQuotes(info?.ssid)?.let { return it }
        }
        @Suppress("DEPRECATION")
        return stripSsidQuotes(runCatching { wifi.connectionInfo?.ssid }.getOrNull())
    }

    private fun matchesHostSubnet(lp: LinkProperties?, host: String): Boolean {
        if (lp == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val dhcp = lp.dhcpServerAddress?.hostAddress
            if (dhcp != null && dhcp == host) return true
        }
        for (la in lp.linkAddresses) {
            val addr = la.address as? Inet4Address ?: continue
            if (sameIpv4Subnet24(addr.hostAddress, host)) return true
        }
        for (route in lp.routes) {
            val gw = route.gateway as? Inet4Address ?: continue
            if (gw.hostAddress == host || sameIpv4Subnet24(gw.hostAddress, host)) return true
        }
        return false
    }

    /**
     * Probes `http://$host/cam.cgi?mode=getinfo&type=capability` directly over [network].
     * Returns the parsed `<modelname>` (or `""` if `<camrply>` was received without modelname),
     * or `null` if the host is not a responding Lumix camera.
     */
    private fun probeCapability(network: Network, host: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://$host/cam.cgi?mode=getinfo&type=capability")
            conn = (network.openConnection(url) as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                useCaches = false
                setRequestProperty("Connection", "close")
            }
            val code = conn.responseCode
            if (code !in 200..299) return null
            val body = conn.inputStream?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            if (!body.contains("<camrply>", ignoreCase = true) && !body.startsWith("ok", ignoreCase = true)) {
                return null
            }
            LumixWifiClient.parseCapabilityModel(body).orEmpty()
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun acquireLockSafe(): WifiManager.WifiLock? = runCatching {
        newLock().also { it.acquire() }
    }.onFailure {
        log("WifiLock skipped: ${it.message}")
    }.getOrNull()

    private fun newLock(): WifiManager.WifiLock {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
        return wifi.createWifiLock(mode, "LumixLink:camera").apply { setReferenceCounted(false) }
    }

    companion object {
        fun stripSsidQuotes(raw: String?): String? {
            val cleaned = raw?.trim()?.removePrefix("\"")?.removeSuffix("\"")?.trim() ?: return null
            if (cleaned.isEmpty() || cleaned.equals("<unknown ssid>", ignoreCase = true)) return null
            return cleaned
        }

        fun sameIpv4Subnet24(a: String?, b: String?): Boolean {
            if (a.isNullOrBlank() || b.isNullOrBlank()) return false
            val pa = a.trim().split('.')
            val pb = b.trim().split('.')
            if (pa.size != 4 || pb.size != 4) return false
            return pa[0] == pb[0] && pa[1] == pb[1] && pa[2] == pb[2]
        }

        fun preferredBandFor(frequencyMhz: Int?, wifi24GhzOnly: Boolean): PreferredWifiBand = when {
            frequencyMhz != null && frequencyMhz in 2400..2500 -> PreferredWifiBand.BAND_24_GHZ
            frequencyMhz != null && frequencyMhz in 5000..5900 -> PreferredWifiBand.BAND_5_GHZ
            wifi24GhzOnly -> PreferredWifiBand.BAND_24_GHZ
            else -> PreferredWifiBand.ANY
        }
    }
}
