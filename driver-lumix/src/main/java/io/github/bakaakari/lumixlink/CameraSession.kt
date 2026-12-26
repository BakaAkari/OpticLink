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
import java.io.IOException
import io.github.bakaakari.lumixlink.protocol.DirectoryUnavailable
import io.github.bakaakari.lumixlink.protocol.MediaItem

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

    /** Seeds known camera mode from initial `getstate` to avoid redundant mode switches. */
    fun seedMode(initialMode: String?) {
        val norm = initialMode?.trim()?.lowercase()
        if (norm == "play" || norm == "rec") {
            mode = norm
        }
    }

    /**
     * Switches play/rec only when needed; leaving rec always stops the stream first.
     * Retries when the camera returns `err_busy` during rapid mode transitions (verified on DC-TX3).
     */
    suspend fun ensureMode(target: String, force: Boolean = false) = modeLock.withLock {
        if (!force && mode == target) return@withLock
        if (target == "play" && mode == "rec") runCatching { client.stopStream() }
        repeat(3) { attempt ->
            val r = if (target == "play") client.playMode() else client.recMode()
            if (r.ok) {
                mode = target
                // Let the camera settle before the next request; it rejects commands mid-switch.
                delay(500)
                return@withLock
            }
            if (r.result == "err_busy" && attempt < 2) {
                log("Mode switch → $target returned err_busy (retry ${attempt + 1})")
                delay(900)
            } else {
                if (force) {
                    if (client.keepAlive()?.camMode == target) {
                        mode = target
                        return@withLock
                    }
                    throw IOException("Camera refused $target mode")
                }
                return@withLock
            }
        }
    }

    /** A cached play state does not mean TX3 has published its media directory yet. */
    suspend fun firstMediaPage(pageSize: Int): Pair<Int, List<MediaItem>> {
        ensureMode("play", force = true)
        var consistentZero = true
        var confirmedEmptyPages = 0
        var sawMedia = false
        repeat(3) { attempt ->
            if (attempt > 0) delay(450L * attempt)
            val count = client.getContentInfo().takeIf { it.ok }?.let { LumixWifiClient.parseContentCount(it.body) }
            log("Gallery playback attempt=${attempt + 1}, media count=${count ?: "unknown"}")
            consistentZero = consistentZero && count == 0
            try {
                val total = count?.takeIf { it > 0 } ?: upnp.totalCount()
                if (total > 0) {
                    consistentZero = false
                    sawMedia = true
                    val size = minOf(total, pageSize)
                    val page = upnp.browse(total - size, size)
                    if (page.totalMatches == total && page.numberReturned == size && page.items.size == size)
                        return total to page.items.asReversed()
                } else if (total == 0) {
                    confirmedEmptyPages++
                }
            } catch (missing: DirectoryUnavailable) {
                if (attempt == 2 && !consistentZero) throw missing
            }
        }
        // TX3 reports 701 for an empty card. Never prune on a trailing zero,
        // an unmounted card or a transition out of playback.
        if (!sawMedia && (consistentZero || confirmedEmptyPages == 3)) {
            val state = client.getState()
            log("Empty album check: mode=${state?.camMode}, card=${state?.sdMemory}")
            if (state?.camMode == "play" && state.sdMemory == "set") return 0 to emptyList()
        }
        throw IOException("Camera directory not confirmed")
    }

    /** Independent ~0.8 Hz keep-alive via plain `mode=getstate`; [onLost] after 5 consecutive misses. */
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
                delay(1200)
            }
        }
    }

    fun close() {
        keepAliveJob?.cancel()
    }
}
