package io.github.bakaakari.lumixlink.protocol

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference

/** Holds only the newest frame: a slow decoder skips stale frames instead of lagging behind. */
class LatestFrameSlot {
    private val slot = AtomicReference<ByteArray?>(null)
    @Volatile var dropped: Long = 0; private set
    @Volatile var received: Long = 0; private set

    fun offer(frame: ByteArray) {
        received++
        if (slot.getAndSet(frame) != null) dropped++
    }

    fun take(): ByteArray? = slot.getAndSet(null)
}

/**
 * UDP live-view receiver. [bindSocket] binds the socket to the camera `Network`
 * (`network::bindSocket`) so frames never route through a VPN or mobile data.
 */
class LumixLiveViewReceiver(
    private val requestedPort: Int = 0,
    private val bindSocket: (DatagramSocket) -> Unit = {},
    private val onFrame: (ByteArray) -> Unit,
) {
    @Volatile private var socket: DatagramSocket? = null
    private var thread: Thread? = null
    @Volatile var lastFrameAt: Long = 0; private set

    val isRunning: Boolean get() = socket?.isClosed == false

    /** Opens the socket and returns the local UDP port to pass to `startstream`. */
    @Synchronized
    fun start(): Int {
        socket?.let { if (!it.isClosed) return it.localPort }
        val s = DatagramSocket(null)
        s.reuseAddress = true
        bindSocket(s)
        s.bind(InetSocketAddress(requestedPort))
        s.soTimeout = 500
        s.receiveBufferSize = 512 * 1024
        socket = s
        thread = Thread({ loop(s) }, "lumix-liveview").apply { isDaemon = true; start() }
        return s.localPort
    }

    private fun loop(s: DatagramSocket) {
        val buf = ByteArray(65536)
        val packet = DatagramPacket(buf, buf.size)
        while (!s.isClosed) {
            try {
                packet.setLength(buf.size)
                s.receive(packet)
                val jpeg = LumixLiveViewParser.extractJpeg(buf, packet.length) ?: continue
                lastFrameAt = System.currentTimeMillis()
                onFrame(jpeg)
            } catch (_: SocketTimeoutException) {
            } catch (_: SocketException) {
                break
            }
        }
    }

    @Synchronized
    fun stop() {
        socket?.close()
        socket = null
        thread = null
    }
}
