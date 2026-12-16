package io.github.bakaakari.lumixlink.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Transport a LUMIX shutter press is routed through. */
enum class ShutterTransport { NONE, BLE, WIFI }

/**
 * What the active transport can physically do.
 * BLE remote exposes real press/hold/release; Wi-Fi `cam.cgi` only has one-shot `capture`,
 * so hold-to-focus, Bulb, and per-frame bulb in intervals are not available over Wi-Fi.
 */
data class LumixShootCaps(
    val transport: ShutterTransport,
    val single: Boolean,
    val timer: Boolean,
    val interval: Boolean,
    val bulb: Boolean,
    val holdPress: Boolean,
) {
    companion object {
        fun of(bleReady: Boolean, wifiReady: Boolean): LumixShootCaps = when {
            bleReady -> LumixShootCaps(ShutterTransport.BLE, true, true, true, bulb = true, holdPress = true)
            wifiReady -> LumixShootCaps(ShutterTransport.WIFI, true, true, true, bulb = false, holdPress = false)
            else -> LumixShootCaps(ShutterTransport.NONE, false, false, false, bulb = false, holdPress = false)
        }
    }
}

/** Physical shutter I/O. [down] returns whether the press actually reached the camera. */
interface ShutterIo {
    suspend fun down(): Boolean
    suspend fun up()
}

/**
 * Strictly ordered press/release pipe.
 *
 * DC-TX3 race: the UI used to launch press and release as two independent IO coroutines; arming
 * the BLE remote makes press slow (~0.3–3 s), so release could land first and leave the shutter
 * latched. Here [press]/[release] are non-suspending enqueues consumed by one worker, a release
 * waits until the press has completed, and the shutter is held at least [minHoldMs] so the body
 * registers a tap. A release whose press failed is dropped.
 *
 * Worker survival: a transport-local `withTimeout` surfaces as a CancellationException while the
 * worker is still active; that is treated as an ordinary I/O error so the next press still works.
 * Only cancellation of the worker itself (parent scope) propagates. A press that threw may still
 * have reached the camera, so it is followed by a bounded best-effort release. [close] lets the
 * worker drain queued events and, if the shutter is still held at the end, releases it.
 */
class ShutterPressSequencer(
    scope: CoroutineScope,
    private val io: ShutterIo,
    private val minHoldMs: Long = ShutterEngine.TAP_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val onError: (Throwable) -> Unit = {},
    private val releaseTimeoutMs: Long = 3_000,
) {
    private val queue = Channel<Boolean>(Channel.UNLIMITED)

    @Volatile var isDown: Boolean = false; private set

    internal val worker: Job = scope.launch {
        var pressedAt = 0L
        // True while io.down() is in flight: its outcome is unknown, so a teardown must release.
        var downInFlight = false
        try {
            for (pressed in queue) {
                try {
                    if (pressed) {
                        if (isDown) continue
                        downInFlight = true
                        val ok = io.down()
                        downInFlight = false
                        if (ok) {
                            isDown = true
                            pressedAt = nowMs()
                        }
                    } else {
                        if (!isDown) continue
                        val held = nowMs() - pressedAt
                        if (held < minHoldMs) delay(minHoldMs - held)
                        isDown = false
                        io.up()
                    }
                } catch (t: Throwable) {
                    // Rethrows only if this worker itself was cancelled; a local timeout falls through.
                    if (t is CancellationException) currentCoroutineContext().ensureActive()
                    onError(t)
                    if (pressed) {
                        downInFlight = false
                        if (!isDown) bestEffortUp()
                    } else {
                        isDown = false
                    }
                }
            }
        } finally {
            queue.cancel()
            if (isDown || downInFlight) {
                isDown = false
                withContext(NonCancellable) { bestEffortUp() }
            }
        }
    }

    private suspend fun bestEffortUp() {
        try {
            withTimeoutOrNull(releaseTimeoutMs) { io.up() }
        } catch (t: Throwable) {
            if (t is CancellationException) currentCoroutineContext().ensureActive()
            onError(t)
        }
    }

    fun press() { queue.trySend(true) }
    fun release() { queue.trySend(false) }

    /** Stops accepting input; queued events are still processed and a held shutter is released. */
    fun close() { queue.close() }
}
