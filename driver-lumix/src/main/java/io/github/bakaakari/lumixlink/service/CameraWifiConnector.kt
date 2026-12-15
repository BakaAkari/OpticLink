package io.github.bakaakari.lumixlink.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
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

/**
 * Joins the camera SoftAP with a peer-to-peer [WifiNetworkSpecifier] request (no internet
 * capability), so the phone keeps its normal internet route and VPN while every camera
 * socket is bound to the returned [Network].
 */
class CameraWifiConnector(context: Context, private val log: (String) -> Unit) {
    private val ctx = context.applicationContext
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val wifi = ctx.getSystemService(WifiManager::class.java)

    suspend fun connect(ssid: String, passphrase: String?, timeoutMs: Int = 45_000): BoundCameraNetwork {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            log("Android 9: join \"$ssid\" in system settings, using the current Wi-Fi")
            return currentWifi() ?: throw IOException("Android 9: connect to $ssid in Wi-Fi settings first")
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
                    lock = newLock().also { it.acquire() }
                    log("Wi-Fi available: $network")
                    cont.resume(BoundCameraNetwork(network) {
                        runCatching { cm.unregisterNetworkCallback(this) }
                        runCatching { lock?.let { if (it.isHeld) it.release() } }
                        log("Wi-Fi released: $network")
                    })
                }

                override fun onUnavailable() {
                    if (cont.isActive) cont.resumeWithException(IOException("Camera Wi-Fi $ssid unavailable or rejected"))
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

    /** Uses whichever Wi-Fi the phone is already on (camera joined manually in settings). */
    fun currentWifi(): BoundCameraNetwork? {
        @Suppress("DEPRECATION")
        val net = cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: return null
        val lock = newLock().also { it.acquire() }
        return BoundCameraNetwork(net) { runCatching { if (lock.isHeld) lock.release() } }
    }

    private fun newLock(): WifiManager.WifiLock {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
        return wifi.createWifiLock(mode, "LumixLink:camera").apply { setReferenceCounted(false) }
    }
}
