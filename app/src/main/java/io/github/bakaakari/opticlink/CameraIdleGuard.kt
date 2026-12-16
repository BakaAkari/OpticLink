package io.github.bakaakari.opticlink

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Window
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.WifiLink
import io.github.bakaakari.opticlink.offline.OfflineImportEngine
import io.github.bakaakari.opticlink.offline.OfflinePhase
import io.github.bakaakari.opticlink.api.CameraBrand
import kotlinx.coroutines.flow.MutableStateFlow
import pl.mwgo.ffsync.CameraLinkService
import pl.mwgo.ffsync.CameraPhotos

/** Only UI input and active tasks extend a session. Radio traffic never counts as user activity. */
internal object CameraIdleGuard : Application.ActivityLifecycleCallbacks {
    private val handler = Handler(Looper.getMainLooper())
    private val timer = IdlePolicy()
    private var started = 0
    private var syncKey: String? = null
        set(value) {
            field = value
            OfflineImportEngine.requestSync(value)
        }
    private var priorListing = 0L
    private var syncStarted = 0L
    private var watching = false
    private val pausedBodies = mutableSetOf<String>()
    fun paused(body: String) = body in pausedBodies
    fun resumeBody(body: String) { pausedBodies.remove(body) }
    var viewing = false
    var pressing = false
    var capturing = false
    val warning = MutableStateFlow(0)

    fun touch() {
        timer.touch(SystemClock.elapsedRealtime())
        warning.value = 0
        if (!watching) {
            watching = true
            handler.postDelayed(::checkIdle, 1000)
        }
    }

    fun syncOnce(key: String?) {
        syncKey = key
        syncStarted = SystemClock.elapsedRealtime()
        priorListing = OfflineImportEngine.bodies.value[key]?.listedAtMs ?: 0
        touch()
    }

    private fun checkIdle() {
        watching = false
        val wifi = LumixHub.wifi.value
        val connected = CameraLinkService.running || CameraPhotos.active || LumixHub.ble.isReady ||
            LumixHub.ble.isBusy || wifi.link in setOf(WifiLink.JOINING, WifiLink.PAIRING, WifiLink.CONNECTED)
        if (!connected && started == 0) {
            warning.value = 0
            syncKey = null
            return
        }
        val body = syncKey?.let { OfflineImportEngine.bodies.value[it] }
        val listing = body?.phase == OfflinePhase.LISTING ||
            (body?.brand == CameraBrand.FUJIFILM &&
                CameraPhotos.state is CameraPhotos.State.Ready && !CameraPhotos.listingComplete)
        val now = SystemClock.elapsedRealtime()
        val transfer = OpticCoordinator.busy()
        val joining = wifi.link in setOf(WifiLink.JOINING, WifiLink.PAIRING) ||
            CameraPhotos.state is CameraPhotos.State.Busy || CameraPhotos.reconnecting
        val failed = syncKey != null && (OfflineImportEngine.syncFailed ||
            body?.saveFailed == true || OfflineImportEngine.liveUnsafe.value.containsKey(body?.brand) ||
            (body?.brand == CameraBrand.LUMIX && wifi.link == WifiLink.ERROR) ||
            (body?.brand == CameraBrand.FUJIFILM && CameraPhotos.state is CameraPhotos.State.Failed && now - syncStarted > 21000))
        if (failed && !connected) syncKey = null
        val protected = transfer || wifi.recording || pressing || capturing ||
            (viewing && started > 0) ||
            (connected && !failed && (joining || listing || body?.phase == OfflinePhase.IMPORTING) && now - syncStarted < 120_000L)
        val done = !listing && body != null && body.listedAtMs != priorListing && body.phase == OfflinePhase.CONNECTED_IDLE &&
            (body.queued.isEmpty() || body.paused || body.queued.all { it in body.parked || it in body.waiting })
        val left = timer.remaining(now, protected)
        warning.value = if (connected && started > 0 && left in 1..15000) ((left + 999) / 1000).toInt() else 0
        if (connected && !protected && (failed || done || left <= 0)) {
            release()
        }
        watching = true
        handler.postDelayed(::checkIdle, 1000)
    }

    fun release() {
        pausedBodies.add(OpticCoordinator.currentBodyId())
        syncKey = null
        warning.value = 0
        timer.touch(SystemClock.elapsedRealtime())
        OpticCoordinator.connection.disconnectAllDrivers()
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) {
        val previous = activity.window.callback ?: return
        activity.window.callback = object : Window.Callback by previous {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_UP) touch()
                return previous.dispatchTouchEvent(event)
            }
        }
    }
    override fun onActivityStarted(activity: Activity) {
        if (++started == 1) timer.visible(SystemClock.elapsedRealtime(), true)
        touch()
    }
    override fun onActivityStopped(activity: Activity) {
        if (--started == 0) timer.visible(SystemClock.elapsedRealtime(), false)
    }
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
