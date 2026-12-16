package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.NdFilterMath
import io.github.bakaakari.lumixlink.protocol.ShutterEngine
import io.github.bakaakari.lumixlink.protocol.ShutterEngine.FinishReason
import io.github.bakaakari.lumixlink.protocol.ShutterEngine.Mode
import io.github.bakaakari.lumixlink.protocol.ShutterEngine.Plan
import io.github.bakaakari.lumixlink.protocol.ShutterEngine.State
import io.github.bakaakari.lumixlink.protocol.ShutterIo
import io.github.bakaakari.lumixlink.protocol.ShutterPressSequencer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.PriorityQueue

class ShutterEngineTest {

    private class FakeClock : ShutterEngine.Clock {
        private data class Entry(val at: Long, val seq: Int, val task: () -> Unit) : Comparable<Entry> {
            override fun compareTo(other: Entry) = compareValuesBy(this, other, { it.at }, { it.seq })
        }

        private var nowMs = 0L
        private var seq = 0
        private val queue = PriorityQueue<Entry>()

        override fun now() = nowMs
        override fun schedule(delayMs: Long, task: () -> Unit) {
            queue += Entry(nowMs + delayMs, seq++, task)
        }
        override fun cancelAll() = queue.clear()

        fun advanceBy(ms: Long) {
            val target = nowMs + ms
            while (queue.isNotEmpty() && queue.peek()!!.at <= target) {
                val e = queue.poll()!!
                nowMs = e.at
                e.task()
            }
            nowMs = target
        }
    }

    @Test
    fun normalTapAfterEachSequenceUsesTheSameQueue() = runBlocking {
        val clock = FakeClock()
        val events = mutableListOf<Boolean>()
        val queue = ShutterPressSequencer(this, object : ShutterIo {
            override suspend fun down(): Boolean { events += true; return true }
            override suspend fun up() { events += false }
        }, minHoldMs = 0)
        val driver = ShutterEngine.Driver(clock, shutter = { if (it) queue.press() else queue.release() })
        val plans = listOf(
            Plan(Mode.BULB, exposureSec = 4),
            Plan(Mode.INTERVAL, intervalSec = 2, shotCount = 2),
            Plan(Mode.BULB, exposureSec = NdFilterMath.bulbSeconds(1.0 / 250, 10)),
            Plan(Mode.SELF_TIMER, delaySec = 2),
        )
        try {
            for (plan in plans) {
                driver.start(plan)
                clock.advanceBy(plan.estimatedTotalMs()!!)
                assertFalse(driver.running)
                queue.press()
                queue.release()
            }
        } finally {
            queue.close()
        }
        queue.worker.join()
        assertEquals(List(9) { listOf(true, false) }.flatten(), events)
        assertFalse(queue.isDown)
    }

    @Test
    fun selfTimerCountsDownThenFiresOnce() {
        val clock = FakeClock()
        val events = mutableListOf<Pair<Long, Boolean>>()
        val driver = ShutterEngine.Driver(clock, shutter = { events += clock.now() to it })
        driver.start(Plan(Mode.SELF_TIMER, delaySec = 5))
        assertTrue(driver.running)
        clock.advanceBy(4999)
        assertTrue(events.isEmpty())
        clock.advanceBy(1)
        assertEquals(listOf(5000L to true), events)
        clock.advanceBy(ShutterEngine.TAP_MS)
        assertEquals(listOf(5000L to true, 5000L + ShutterEngine.TAP_MS to false), events)
        assertFalse(driver.running)
        val finished = driver.state as State.Finished
        assertEquals(1, finished.shotsCompleted)
        assertEquals(FinishReason.COMPLETED, finished.reason)
    }

    @Test
    fun bulbExposureSupportsAntiShakePreDelayAndUserStop() {
        val clock = FakeClock()
        val events = mutableListOf<Pair<Long, Boolean>>()
        val driver = ShutterEngine.Driver(clock, shutter = { events += clock.now() to it })
        driver.start(Plan(Mode.BULB, delaySec = 2, exposureSec = 30))
        clock.advanceBy(1999)
        assertTrue(events.isEmpty())
        clock.advanceBy(1)
        assertEquals(listOf(2000L to true), events)
        clock.advanceBy(12_000)
        assertTrue(driver.running)
        driver.stop(FinishReason.USER_STOPPED)
        assertEquals(listOf(2000L to true, 14_000L to false), events)
        val finished = driver.state as State.Finished
        assertTrue(finished.aborted)
        assertEquals(FinishReason.USER_STOPPED, finished.reason)
    }

    @Test
    fun intervalometerShootsAnchoredCadenceAndAstroBulbAutoPads() {
        val clock = FakeClock()
        val events = mutableListOf<Pair<Long, Boolean>>()
        val driver = ShutterEngine.Driver(clock, shutter = { events += clock.now() to it })
        // 15s astro exposure with 10s requested interval -> auto-pads interval to 15 + 2 = 17s
        driver.start(Plan(Mode.INTERVAL, exposureSec = 15, intervalSec = 10, shotCount = 2))
        clock.advanceBy(35_000)
        assertEquals(
            listOf(0L to true, 15_000L to false, 17_000L to true, 32_000L to false),
            events,
        )
        val finished = driver.state as State.Finished
        assertEquals(2, finished.shotsCompleted)
        assertEquals(FinishReason.COMPLETED, finished.reason)
    }

    @Test
    fun ndUsesTheMeteredLightAndOnlyChangesRequestedParameters() {
        val source = NdFilterMath.Exposure(4.0, 400)
        val speed = 1.0 / 250
        assertEquals(4.096, NdFilterMath.equivalentSeconds(speed, 10)!!, 0.00001)
        assertEquals(4.096, NdFilterMath.equivalentSeconds(speed, 10, source, source)!!, 0.00001)
        assertEquals(16.384, NdFilterMath.equivalentSeconds(speed, 10, source, NdFilterMath.Exposure(8.0, 400))!!, 0.00001)
        assertEquals(2.048, NdFilterMath.equivalentSeconds(speed, 10, source, NdFilterMath.Exposure(4.0, 800))!!, 0.00001)
        assertEquals(65.536, NdFilterMath.equivalentSeconds(speed, 10, source, NdFilterMath.Exposure(8.0, 100))!!, 0.00001)
    }

    @Test
    fun incompleteNdInputNeverArmsTimer() {
        val source = NdFilterMath.Exposure(4.0, 400)
        assertEquals(null, NdFilterMath.equivalentSeconds(null, 10, source, source))
        assertEquals(null, NdFilterMath.equivalentSeconds(0.01, null))
        assertEquals(null, NdFilterMath.equivalentSeconds(0.01, 6, source, null))
        assertEquals(null, NdFilterMath.equivalentSeconds(0.01, 6, source, source.copy(iso = 0)))
        assertEquals(null, NdFilterMath.equivalentSeconds(Double.NaN, 6))
    }

    @Test
    fun timedExposureRejectsOutOfRangeInsteadOfClipping() {
        assertEquals(null, NdFilterMath.timedSeconds(0.99, 120))
        assertEquals(4, NdFilterMath.timedSeconds(NdFilterMath.exposureSeconds(1.0 / 250, 10), 120))
        assertEquals(120, NdFilterMath.timedSeconds(120.0, 120))
        assertEquals(null, NdFilterMath.timedSeconds(120.01, 120))
        assertEquals(256, NdFilterMath.timedSeconds(256.0, 3600))
        assertEquals(null, NdFilterMath.timedSeconds(32768.0, 3600))
    }

    @Test
    fun ndFilterMathComputes10StopLongExposure() {
        // 1/30s + ND1000 (10 stops = 1024x) = 34.13s -> 34s
        assertEquals(34, NdFilterMath.bulbSeconds(1.0 / 30.0, 10))
        assertEquals("34s", NdFilterMath.formatExposure(34.0))
        assertEquals("1m 04s", NdFilterMath.formatExposure(64.0))
        assertEquals("01:05", NdFilterMath.formatClock(64_100L))
    }

    @Test
    fun steppersSnapCleanlyAcrossRanges() {
        assertEquals(15, ShutterEngine.stepBulb(14, up = true))
        assertEquals(20, ShutterEngine.stepBulb(15, up = true))
        assertEquals(14, ShutterEngine.stepBulb(15, up = false))
        assertEquals(5, ShutterEngine.stepIntervalBulb(0, up = true))
        assertEquals(0, ShutterEngine.stepIntervalBulb(1, up = false))
        assertEquals(10, ShutterEngine.stepShots(0, up = true))
        assertEquals(0, ShutterEngine.stepShots(0, up = false))
    }
}
