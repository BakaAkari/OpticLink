package io.github.bakaakari.lumixlink.protocol

import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pro shutter sequence planner & state machine for zero-Wi-Fi BLE shooting:
 * self-timer, timed bulb exposure (with anti-shake pre-delay), and intervalometer / astro bulb timelapse,
 * plus ND filter math.
 */
object ShutterEngine {

    enum class Mode { SINGLE, SELF_TIMER, BULB, INTERVAL }

    const val TAP_MS = 180L
    const val DEFAULT_SELF_TIMER_SEC = 2
    const val MAX_DELAY_SEC = 60
    const val MAX_EXPOSURE_SEC = 3600
    const val MIN_INTERVAL_SEC = 2
    const val MAX_INTERVAL_SEC = 3600
    const val MAX_SHOTS = 9999
    const val INTERVAL_PAD_SEC = 2

    data class Plan(
        val mode: Mode,
        val delaySec: Int = 0,
        val exposureSec: Int = 0,
        val intervalSec: Int = 5,
        /** 0 means endless until user stops. */
        val shotCount: Int = 30,
    ) {
        fun sanitized(): Plan {
            val delay = when (mode) {
                Mode.SELF_TIMER -> if (delaySec <= 0) DEFAULT_SELF_TIMER_SEC else delaySec.coerceAtMost(MAX_DELAY_SEC)
                else -> delaySec.coerceIn(0, MAX_DELAY_SEC)
            }
            val exposure = when (mode) {
                Mode.INTERVAL -> exposureSec.coerceIn(0, MAX_INTERVAL_SEC - INTERVAL_PAD_SEC)
                Mode.BULB -> if (exposureSec <= 0) 30 else exposureSec.coerceAtMost(MAX_EXPOSURE_SEC)
                else -> 0
            }
            var interval = intervalSec.coerceIn(MIN_INTERVAL_SEC, MAX_INTERVAL_SEC)
            if (mode == Mode.INTERVAL && exposure > 0) interval = maxOf(interval, exposure + INTERVAL_PAD_SEC)
            return Plan(mode, delay, exposure, interval, shotCount.coerceIn(0, MAX_SHOTS))
        }

        val holdMs: Long
            get() = when (mode) {
                Mode.BULB -> exposureSec.coerceAtLeast(1) * 1000L
                Mode.INTERVAL -> if (exposureSec > 0) exposureSec * 1000L else TAP_MS
                else -> TAP_MS
            }

        fun estimatedTotalMs(): Long? {
            val p = sanitized()
            val delayMs = p.delaySec * 1000L
            return when (p.mode) {
                Mode.SINGLE -> TAP_MS
                Mode.SELF_TIMER, Mode.BULB -> delayMs + p.holdMs
                Mode.INTERVAL -> if (p.shotCount == 0) null
                else delayMs + (p.shotCount - 1) * p.intervalSec * 1000L + p.holdMs
            }
        }
    }

    enum class Phase { COUNTDOWN, EXPOSING, INTERVAL_WAIT }

    enum class FinishReason { COMPLETED, USER_STOPPED, DISCONNECTED }

    sealed interface State {
        data object Idle : State
        data class Running(
            val plan: Plan,
            val phase: Phase,
            val remainingMs: Long,
            val phaseTotalMs: Long,
            val shotIndex: Int,
            val shotsCompleted: Int,
            val shutterHeld: Boolean,
        ) : State {
            val progress: Float
                get() = if (phaseTotalMs <= 0L) 1f else (1f - remainingMs.toFloat() / phaseTotalMs.toFloat()).coerceIn(0f, 1f)
        }

        data class Finished(
            val mode: Mode,
            val shotsCompleted: Int,
            val aborted: Boolean,
            val reason: FinishReason,
        ) : State
    }

    interface Clock {
        fun now(): Long
        fun schedule(delayMs: Long, task: () -> Unit)
        fun cancelAll()
    }

    class Driver(
        private val clock: Clock,
        private val shutter: (pressed: Boolean) -> Unit,
        private val gate: () -> FinishReason? = { null },
        private val onChange: (State) -> Unit = {},
    ) {
        private var plan: Plan? = null
        private var phase = Phase.COUNTDOWN
        private var phaseEnd = 0L
        private var phaseTotal = 0L
        private var shotIndex = 0
        private var completed = 0
        private var held = false
        private var seriesStart = 0L
        private var generation = 0
        private var last: State = State.Idle

        val running: Boolean get() = plan != null

        val state: State
            get() {
                val p = plan ?: return last
                return State.Running(
                    plan = p,
                    phase = phase,
                    remainingMs = (phaseEnd - clock.now()).coerceAtLeast(0L),
                    phaseTotalMs = phaseTotal,
                    shotIndex = shotIndex,
                    shotsCompleted = completed,
                    shutterHeld = held,
                )
            }

        fun start(requested: Plan) {
            if (running) stop(FinishReason.USER_STOPPED)
            val p = requested.sanitized()
            plan = p
            generation++
            shotIndex = 0
            completed = 0
            held = false
            if (p.delaySec > 0) enter(Phase.COUNTDOWN, p.delaySec * 1000L) { shoot() } else shoot()
        }

        fun stop(reason: FinishReason = FinishReason.USER_STOPPED) {
            if (!running) return
            if (held && reason != FinishReason.DISCONNECTED) runCatching { shutter(false) }
            held = false
            finish(reason)
        }

        fun reset() {
            if (!running) last = State.Idle
        }

        private fun enter(next: Phase, durationMs: Long, then: () -> Unit) {
            phase = next
            phaseTotal = durationMs
            phaseEnd = clock.now() + durationMs
            val mine = generation
            clock.schedule(durationMs) { if (mine == generation) then() }
            onChange(state)
        }

        private fun shoot() {
            val p = plan ?: return
            gate()?.let { finish(it); return }
            if (shotIndex == 0) seriesStart = clock.now()
            shotIndex++
            held = true
            shutter(true)
            enter(Phase.EXPOSING, p.holdMs) { release() }
        }

        private fun release() {
            val p = plan ?: return
            held = false
            shutter(false)
            completed++
            val done = p.mode != Mode.INTERVAL || (p.shotCount > 0 && completed >= p.shotCount)
            if (done) {
                finish(FinishReason.COMPLETED)
                return
            }
            val nextAt = seriesStart + completed * p.intervalSec * 1000L
            enter(Phase.INTERVAL_WAIT, (nextAt - clock.now()).coerceAtLeast(0L)) { shoot() }
        }

        private fun finish(reason: FinishReason) {
            val p = plan ?: return
            generation++
            clock.cancelAll()
            plan = null
            held = false
            last = State.Finished(p.mode, completed, reason != FinishReason.COMPLETED, reason)
            onChange(last)
        }
    }

    fun step(value: Int, up: Boolean, range: IntRange, stepFor: (Int) -> Int): Int {
        val size = stepFor(if (up) value else value - 1).coerceAtLeast(1)
        val next = if (up) (value / size + 1) * size else (value - 1) / size * size
        return next.coerceIn(range)
    }

    fun stepBulb(sec: Int, up: Boolean): Int = step(sec, up, 1..MAX_EXPOSURE_SEC) {
        when { it < 15 -> 1; it < 60 -> 5; it < 300 -> 15; else -> 30 }
    }

    /** Per-frame Bulb exposure for astro / Milky Way timelapse (0 = OFF / camera shutter). */
    fun stepIntervalBulb(sec: Int, up: Boolean): Int = when {
        sec <= 0 -> if (up) 5 else 0
        !up && sec <= 1 -> 0
        else -> step(sec, up, 0..(MAX_INTERVAL_SEC - INTERVAL_PAD_SEC)) {
            when { it < 15 -> 1; it < 60 -> 5; it < 300 -> 15; else -> 30 }
        }
    }

    fun stepInterval(sec: Int, up: Boolean): Int = step(sec, up, MIN_INTERVAL_SEC..MAX_INTERVAL_SEC) {
        when { it < 10 -> 1; it < 60 -> 5; it < 300 -> 15; else -> 30 }
    }

    fun stepShots(count: Int, up: Boolean): Int = when {
        count <= 0 -> if (up) 10 else 0
        else -> step(count, up, 1..MAX_SHOTS) {
            when { it < 10 -> 1; it < 100 -> 10; it < 1000 -> 50; else -> 100 }
        }
    }
}

/** ND filter long-exposure helper for LUMIX Bulb shooting. */
object NdFilterMath {
    data class BaseSpeed(val label: String, val seconds: Double)
    data class NdStop(val label: String, val stops: Int)

    val BASE_SPEEDS = listOf(8000,6400,5000,4000,3200,2500,2000,1600,1250,1000,800,640,500,
        400,320,250,200,160,125,100,80,60,50,40,30,25,20,15,13,10,8,6,5,4,3,2.5,2)
        .map { BaseSpeed("1/$it", 1.0 / it.toDouble()) } +
        listOf(0.6,0.8,1,1.3,1.6,2,2.5,3.2,4,5,6,8,10,13,15,20,25,30,40,50,60)
            .map { BaseSpeed("${it}s", it.toDouble()) }

    val ND_STOPS = listOf(
        NdStop("ND8", 3), NdStop("ND64", 6), NdStop("ND1000", 10), NdStop("ND32000", 15),
        NdStop("ND2", 1), NdStop("ND4", 2), NdStop("ND16", 4), NdStop("ND32", 5),
        NdStop("ND128", 7), NdStop("ND256", 8), NdStop("ND512", 9), NdStop("ND2000", 11),
        NdStop("ND4000", 12), NdStop("ND8000", 13), NdStop("ND16000", 14),
    )

    fun exposureSeconds(baseSeconds: Double, stops: Int): Double = baseSeconds * 2.0.pow(stops)

    data class Exposure(val aperture: Double, val iso: Int) : java.io.Serializable

    /** Meter without ND. Missing light or incomplete changes must never imply a usable time. */
    fun equivalentSeconds(
        metered: Double?, stops: Int?, before: Exposure? = null, after: Exposure? = null,
    ): Double? {
        if (metered == null || !metered.isFinite() || metered <= 0 || stops == null || stops !in 1..20) return null
        val base = exposureSeconds(metered, stops)
        if (before == null && after == null) return base.takeIf { it.isFinite() }
        if (before == null || after == null || before.iso <= 0 || after.iso <= 0 ||
            before.aperture <= 0 || after.aperture <= 0) return null
        return (base * (after.aperture / before.aperture).pow(2) * before.iso / after.iso)
            .takeIf { it.isFinite() && it > 0 }
    }

    // Check the unrounded value so an out-of-range result never becomes a valid preset.
    fun timedSeconds(seconds: Double, maxSeconds: Int): Int? =
        if (seconds in 1.0..maxSeconds.toDouble()) seconds.roundToInt() else null

    fun bulbSeconds(baseSeconds: Double, stops: Int): Int =
        exposureSeconds(baseSeconds, stops).roundToInt().coerceIn(1, ShutterEngine.MAX_EXPOSURE_SEC)

    fun formatExposure(seconds: Double): String {
        if (seconds <= 0.0) return "0s"
        if (seconds < 0.75) return "1/${(1.0 / seconds).roundToInt()}s"
        if (seconds < 4.0) {
            val tenths = (seconds * 10).roundToInt() / 10.0
            if (abs(tenths - tenths.roundToInt()) > 1e-9) return String.format(Locale.US, "%.1fs", tenths)
        }
        val whole = seconds.roundToLong()
        return when {
            whole < 60 -> "${whole}s"
            whole < 3600 -> String.format(Locale.US, "%dm %02ds", whole / 60, whole % 60)
            else -> String.format(Locale.US, "%dh %02dm %02ds", whole / 3600, whole % 3600 / 60, whole % 60)
        }
    }

    fun formatClock(ms: Long, ceil: Boolean = true): String {
        val clamped = ms.coerceAtLeast(0L)
        val total = if (ceil) (clamped + 999L) / 1000L else clamped / 1000L
        val h = total / 3600
        val m = total % 3600 / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }
}
