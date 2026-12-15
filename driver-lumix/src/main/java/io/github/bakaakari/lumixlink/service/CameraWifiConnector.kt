package io.github.bakaakari.lumixlink.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import io.github.bakaakari.lumixlink.protocol.LumixUpnpBrowser
import io.github.bakaakari.lumixlink.protocol.LumixWifiClient
import io.github.bakaakari.lumixlink.protocol.UrlOpener
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A camera Wi-Fi network held for this app only; [release] drops the request and the Wi-Fi lock. */
class BoundCameraNetwork(val network: Network, private val onRelease: () -> Unit) {
    @Volatile private var released = false
    fun release() {
        if (released) return
        released = true
        onRelease()
    }
}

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
 * When the phone is ALREADY connected to the camera's Wi-Fi in Android system settings
 * (which carries `mMatchLocalOnlySpecifiers=false` on Android 10+), calling
 * `WifiNetworkSpecifier` would conflict with the active system Wi-Fi and fail to match.
 * Therefore we first detect and reuse an already-connected camera Wi-Fi network directly.
 */
class CameraWifiConnector(context: Context, private val log: (String) -> Unit) {
    private val ctx = context.applicationContext
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val wifi = ctx.getSystemService(WifiManager::class.java)

    suspend fun connect(
        ssid: String,
        passphrase: String?,
        host: String = "192.168.54.1",
        timeoutMs: Int = 45_000,
    ): BoundCameraNetwork {
        // 1. Reuse already-connected system Wi-Fi if it already matches SSID or hosts the camera
        probeExistingCameraWifi(host = host, expectedSsid = ssid)?.let { existing ->
            log("Reusing already-connected camera Wi-Fi (${existing.ssid ?: existing.modelNumber ?: existing.modelName ?: host})")
            return existing.bound
        }
        findExistingWifiBySsid(ssid)?.let { existing ->
            log("Reusing active system Wi-Fi matching SSID=$ssid")
            return existing
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            log("Android 9: join \"$ssid\" in system settings, using the current Wi-Fi")
            return currentWifi(host) ?: throw IOException("Android 9: connect to $ssid in Wi-Fi settings first")
        }
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).apply {
            if (!passphrase.isNullOrEmpty()) setWpa2Passphrase(passphrase)
        }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        log("Wi-Fi requestNetwork ssid=$ssid")
        return suspendCancellableCoroutine { cont ->
            var lock: WifiManager.WifiLock? = null
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!cont.isActive) return
                    lock = acquireLockSafe()
                    log("Wi-Fi available: $network")
                    cont.resume(BoundCameraNetwork(network) {
                        runCatching { cm.unregisterNetworkCallback(this) }
                        runCatching { lock?.let { if (it.isHeld) it.release() } }
                        log("Wi-Fi released: $network")
                    })
                }

                override fun onUnavailable() {
                    if (cont.isActive) cont.resumeWithException(IOException("无法加入相机 Wi-Fi ($ssid)，请确认相机已开启「遥控拍摄与查看」"))
                    runCatching { cm.unregisterNetworkCallback(this) }
                }

                override fun onLost(network: Network) {
                    log("Wi-Fi lost: $network")
                }
            }
            cont.invokeOnCancellation { runCatching { cm.unregisterNetworkCallback(callback) } }
            cm.requestNetwork(request, callback, timeoutMs)
        }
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
                val bound = BoundCameraNetwork(net) {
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
        return BoundCameraNetwork(match) {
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
        return BoundCameraNetwork(chosen) { runCatching { lock?.let { if (it.isHeld) it.release() } } }
    }

    private fun wifiNetworks(): List<Network> {
        @Suppress("DEPRECATION")
        return cm.allNetworks.filter { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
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
    }
}
