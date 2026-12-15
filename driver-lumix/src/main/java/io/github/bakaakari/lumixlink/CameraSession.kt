package io.github.bakaakari.lumixlink

import android.net.Network
import io.github.bakaakari.lumixlink.protocol.CamState
import io.github.bakaakari.lumixlink.protocol.LumixDownloader
import io.github.bakaakari.lumixlink.protocol.LumixUpnpBrowser
import io.github.bakaakari.lumixlink.protocol.LumixWifiClient
import io.github.bakaakari.lumixlink.protocol.UrlOpener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.DatagramSocket

/** One live Wi-Fi link to a Panasonic LUMIX camera. */
class CameraSession(
    val host: String,
    val httpPort: Int,
    val upnpPort: Int,
    val network: Network?,
    private val log: (String) -> Unit,
) {
    val opener: UrlOpener = network?.let { n -> UrlOpener { n.openConnection(it) } } ?: UrlOpener.DEFAULT
    val bindSocket: (DatagramSocket) -> Unit = { s -> network?.bindSocket(s) }
    val client = LumixWifiClient(host, httpPort, opener, log)
    val upnp = LumixUpnpBrowser(host, upnpPort, opener, log)
    val downloader = LumixDownloader(opener, log = log)

    @Volatile var mode: String? = null; private set
    private val modeLock = Mutex()
    private var keepAliveJob: Job? = null

    /** Switches play/rec only when needed; leaving rec always stops the stream first. */
    suspend fun ensureMode(target: String) = modeLock.withLock {
        if (mode == target) return@withLock
        if (target == "play") runCatching { client.stopStream() }
        val r = if (target == "play") client.playMode() else client.recMode()
        if (r.ok) mode = target
        // Let the camera settle before the next request; it rejects commands mid-switch.
        delay(600)
    }

    /** Independent 1 Hz keep-alive; [onLost] after 5 consecutive failures. */
    fun startKeepAlive(scope: CoroutineScope, onState: (CamState) -> Unit, onLost: () -> Unit) {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            var fails = 0
            while (isActive) {
                val st = runCatching { client.keepAlive() }.getOrNull()
                if (st != null) {
                    fails = 0
                    st.camMode?.let { m -> if (m == "play" || m == "rec") mode = m }
                    onState(st)
                } else if (++fails >= 5) {
                    log("Keep-alive lost (5 misses)")
                    onLost()
                    break
                }
                delay(1000)
            }
        }
    }

    fun close() {
        keepAliveJob?.cancel()
    }
}
