package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.LumixShootCaps
import io.github.bakaakari.lumixlink.protocol.LumixWifiClient
import io.github.bakaakari.lumixlink.protocol.SettingResult
import io.github.bakaakari.lumixlink.protocol.ShutterIo
import io.github.bakaakari.lumixlink.protocol.ShutterPressSequencer
import io.github.bakaakari.lumixlink.protocol.ShutterTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class ShutterPressSequencerTest {

    private class RecordingIo(val downDelayMs: Long, val downOk: Boolean = true) : ShutterIo {
        val events: MutableList<Pair<String, Long>> = Collections.synchronizedList(mutableListOf())
        override suspend fun down(): Boolean {
            delay(downDelayMs)
            events += "down" to System.currentTimeMillis()
            return downOk
        }
        override suspend fun up() {
            events += "up" to System.currentTimeMillis()
        }
    }

    @Test
    fun releaseBeforeSlowPressStillOrdersDownThenUpWithMinHold() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val io = RecordingIo(downDelayMs = 120)
        val seq = ShutterPressSequencer(scope, io, minHoldMs = 80)
        seq.press()
        seq.release()
        delay(400)
        assertEquals(listOf("down", "up"), io.events.map { it.first })
        assertTrue(io.events[1].second - io.events[0].second >= 70)
        assertFalse(seq.isDown)
        scope.cancel()
    }

    @Test
    fun failedPressDropsRelease() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val io = RecordingIo(downDelayMs = 10, downOk = false)
        val seq = ShutterPressSequencer(scope, io, minHoldMs = 10)
        seq.press()
        seq.release()
        delay(150)
        assertEquals(listOf("down"), io.events.map { it.first })
        scope.cancel()
    }

    @Test
    fun duplicatePressesCollapse() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val io = RecordingIo(downDelayMs = 5)
        val seq = ShutterPressSequencer(scope, io, minHoldMs = 5)
        seq.press(); seq.press(); seq.release(); seq.release()
        delay(150)
        assertEquals(listOf("down", "up"), io.events.map { it.first })
        scope.cancel()
    }

    /** Scripted I/O: each call consumes the next behaviour for that op; defaults to success. */
    private class ScriptedIo(
        val downScript: List<suspend () -> Boolean> = emptyList(),
        val upScript: List<suspend () -> Unit> = emptyList(),
    ) : ShutterIo {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val downs = AtomicInteger()
        private val ups = AtomicInteger()
        override suspend fun down(): Boolean {
            val i = downs.getAndIncrement()
            events += "down$i"
            return downScript.getOrNull(i)?.invoke() ?: true
        }
        override suspend fun up() {
            val i = ups.getAndIncrement()
            events += "up$i"
            upScript.getOrNull(i)?.invoke()
        }
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private suspend fun ShutterPressSequencer.closeAndJoin() {
        close()
        withTimeout(5_000) { worker.join() }
    }

    @Test
    fun localDownTimeoutKeepsWorkerAliveAndReleasesBestEffort() = runBlocking {
        repeat(20) {
            val scope = newScope()
            val errors = Collections.synchronizedList(mutableListOf<Throwable>())
            val io = ScriptedIo(downScript = listOf<suspend () -> Boolean>({ withTimeout(5) { delay(10_000) }; true }))
            val seq = ShutterPressSequencer(scope, io, minHoldMs = 1, onError = { errors += it })
            seq.press(); seq.release()
            seq.press(); seq.release()
            seq.closeAndJoin()
            assertEquals(listOf("down0", "up0", "down1", "up1"), io.events)
            assertTrue(errors.single() is TimeoutCancellationException)
            assertFalse(seq.worker.isCancelled)
            assertFalse(seq.isDown)
            scope.cancel()
        }
    }

    @Test
    fun localUpTimeoutKeepsWorkerAlive() = runBlocking {
        val scope = newScope()
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val io = ScriptedIo(upScript = listOf<suspend () -> Unit>({ withTimeout(5) { delay(10_000) } }))
        val seq = ShutterPressSequencer(scope, io, minHoldMs = 1, onError = { errors += it })
        seq.press(); seq.release()
        seq.press(); seq.release()
        seq.closeAndJoin()
        assertEquals(listOf("down0", "up0", "down1", "up1"), io.events)
        assertTrue(errors.single() is TimeoutCancellationException)
        assertFalse(seq.isDown)
        scope.cancel()
    }

    @Test
    fun downThrowingTriggersBestEffortReleaseAndHungReleaseIsBounded() = runBlocking {
        val scope = newScope()
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val io = ScriptedIo(
            downScript = listOf<suspend () -> Boolean>({ error("gatt write failed") }),
            upScript = listOf<suspend () -> Unit>({ delay(10_000) }),
        )
        val seq = ShutterPressSequencer(scope, io, minHoldMs = 1, onError = { errors += it }, releaseTimeoutMs = 20)
        seq.press(); seq.release()
        seq.press(); seq.release()
        seq.closeAndJoin()
        assertEquals(listOf("down0", "up0", "down1", "up1"), io.events)
        assertTrue(errors.single() is IllegalStateException)
        scope.cancel()
    }

    @Test
    fun parentCancelPropagatesAndReleasesInFlightPress() = runBlocking {
        val scope = newScope()
        val entered = CompletableDeferred<Unit>()
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val io = ScriptedIo(downScript = listOf<suspend () -> Boolean>({ entered.complete(Unit); awaitCancellation() }))
        val seq = ShutterPressSequencer(scope, io, minHoldMs = 1, onError = { errors += it })
        seq.press()
        withTimeout(5_000) { entered.await() }
        scope.cancel()
        withTimeout(5_000) { seq.worker.join() }
        assertTrue(seq.worker.isCancelled)
        assertEquals(listOf("down0", "up0"), io.events)
        assertTrue(errors.isEmpty())
        assertFalse(seq.isDown)
    }

    @Test
    fun parentCancelWhileHeldReleases() = runBlocking {
        val scope = newScope()
        val io = ScriptedIo()
        val seq = ShutterPressSequencer(scope, io, minHoldMs = 1)
        seq.press()
        withTimeout(5_000) { while (!seq.isDown) delay(1) }
        scope.cancel()
        withTimeout(5_000) { seq.worker.join() }
        assertTrue(seq.worker.isCancelled)
        assertEquals(listOf("down0", "up0"), io.events)
        assertFalse(seq.isDown)
    }

    @Test
    fun closeDrainsQueueAndReleasesHeldShutter() = runBlocking {
        val scope = newScope()
        val io = ScriptedIo()
        val seq = ShutterPressSequencer(scope, io, minHoldMs = 1)
        seq.press(); seq.release(); seq.press()
        seq.closeAndJoin()
        assertEquals(listOf("down0", "up0", "down1", "up1"), io.events)
        assertFalse(seq.worker.isCancelled)
        assertFalse(seq.isDown)
        seq.press()
        assertEquals(4, io.events.size)
        scope.cancel()
    }

    @Test
    fun wifiOnlyDisablesBulbAndHold() {
        val wifi = LumixShootCaps.of(bleReady = false, wifiReady = true)
        assertEquals(ShutterTransport.WIFI, wifi.transport)
        assertFalse(wifi.bulb)
        assertFalse(wifi.holdPress)
        assertTrue(wifi.timer && wifi.interval)
        val ble = LumixShootCaps.of(bleReady = true, wifiReady = true)
        assertEquals(ShutterTransport.BLE, ble.transport)
        assertTrue(ble.bulb && ble.holdPress)
        assertFalse(LumixShootCaps.of(false, false).single)
    }

    @Test
    fun parsesSettingReadback() {
        val xml = "<?xml version=\"1.0\"?><camrply><result>ok</result><settingvalue iso=\"400\"></settingvalue></camrply>"
        assertEquals("400", LumixWifiClient.parseSettingValue(xml, "iso"))
        val wb = "<camrply><result>ok</result><settingvalue whitebalance=\"daylight\" wb_color_temp=\"5500\"/></camrply>"
        assertEquals("daylight", LumixWifiClient.parseSettingValue(wb, "whitebalance"))
        assertNull(LumixWifiClient.parseSettingValue(wb, "unknown"))
        assertNull(LumixWifiClient.parseSettingValue("<camrply><result>err_non_support</result></camrply>", "iso"))
        assertFalse(SettingResult("iso", "err_non_support", null).supported)
        assertTrue(SettingResult("iso", "ok", "auto").supported)
    }
}
