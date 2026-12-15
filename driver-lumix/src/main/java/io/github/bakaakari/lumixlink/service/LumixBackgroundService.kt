package io.github.bakaakari.lumixlink.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.R
import io.github.bakaakari.lumixlink.OpticLumixRoutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the BLE link (GPS push + clock sync) and/or low-power offline GPS track logger
 * alive with the screen off. Reconnects by scanning, since the camera rotates its RPA MAC.
 */
class LumixBackgroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var linkJob: Job? = null
    private var notifJob: Job? = null
    private var trackListener: LocationListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        LumixHub.init(this)
        if (intent?.action == ACTION_STOP) {
            LumixHub.prefs.backgroundSync = false
            LumixHub.setOfflineGpsTrack(false)
            stopSelf()
            return START_NOT_STICKY
        }
        val wantBle = LumixHub.prefs.backgroundSync
        val wantTrack = LumixHub.prefs.offlineGpsTrack
        if (!wantBle && !wantTrack) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!promote(wantBle, wantTrack)) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (wantTrack) startTrackRecorder() else stopTrackRecorder()

        if (wantBle && linkJob?.isActive != true) {
            linkJob = scope.launch(Dispatchers.IO) {
                while (isActive && LumixHub.prefs.backgroundSync) {
                    if (!LumixHub.ble.isReady && LumixHub.ble.hasPermissions()) {
                        val active = LumixHub.activeCamera
                        val targetSerial = if (LumixHub.prefs.autoSwitchCamera) null else active?.serial
                        runCatching { LumixHub.ble.link(targetSerial = targetSerial, useHardwareFilters = true) }
                            .onFailure { LumixHub.log.add("Background BLE: ${it.message}") }
                    }
                    delay(30_000)
                }
            }
        } else if (!wantBle) {
            linkJob?.cancel()
            linkJob = null
        }

        if (notifJob?.isActive != true) {
            notifJob = scope.launch {
                combine(LumixHub.ble.status, LumixHub.gpsTrack.pointCount) { st, pts -> st to pts }
                    .collect { (st, pts) ->
                        val text = buildString {
                            if (LumixHub.prefs.backgroundSync) {
                                append(st.link.name)
                                st.deviceName?.let { append(" · ").append(it) }
                                st.clockSyncedAt?.let {
                                    append(" · ").append(SimpleDateFormat("HH:mm", Locale.US).format(Date(it)))
                                }
                            }
                            if (LumixHub.prefs.offlineGpsTrack) {
                                if (isNotEmpty()) append(" · ")
                                append("GPS Track $pts")
                            }
                        }.ifEmpty { getString(R.string.lumix_bg_starting) }
                        runCatching {
                            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
                        }
                    }
            }
        }
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startTrackRecorder() {
        if (trackListener != null) return
        val canLoc = granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!canLoc) return
        val lm = getSystemService(LocationManager::class.java) ?: return
        val listener = LocationListener { loc: Location ->
            val alt = if (loc.hasAltitude()) loc.altitude else null
            LumixHub.gpsTrack.record(loc.latitude, loc.longitude, alt, loc.time)
        }
        trackListener = listener
        val providers = lm.getProviders(true).filter {
            it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER || it == "fused"
        }
        for (p in providers) {
            runCatching { lm.requestLocationUpdates(p, 25_000L, 20f, listener, Looper.getMainLooper()) }
        }
    }

    private fun stopTrackRecorder() {
        val l = trackListener ?: return
        trackListener = null
        runCatching { getSystemService(LocationManager::class.java)?.removeUpdates(l) }
    }

    /** Foreground with only the types whose permissions are granted right now (Android 14+ enforces it). */
    private fun promote(wantBle: Boolean, wantTrack: Boolean): Boolean {
        val canLocation = granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        val canBt = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || granted(Manifest.permission.BLUETOOTH_CONNECT)
        if (!canBt && !canLocation) return false
        val notif = notification(getString(R.string.lumix_bg_starting))
        var types = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (wantBle && canBt) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if ((wantTrack || wantBle) && canLocation) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (types == 0 && canBt) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        return try {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, types)
            true
        } catch (e: Exception) {
            try {
                val fallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    if (canBt) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                } else 0
                ServiceCompat.startForeground(this, NOTIF_ID, notif, fallback)
                true
            } catch (e2: Exception) {
                LumixHub.log.add("Background service refused: ${e2.message}")
                false
            }
        }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.lumix_bg_channel), NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, OpticLumixRoutes.mainIntent(this), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LumixBackgroundService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_lumix)
            .setContentTitle(getString(R.string.lumix_bg_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.lumix_bg_stop), stop)
            .setColor(0xFFE11D48.toInt())
            .build()
    }

    override fun onDestroy() {
        stopTrackRecorder()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "lumix_bg"
        private const val NOTIF_ID = 42
        const val ACTION_STOP = "io.github.bakaakari.lumixlink.STOP_BG"

        fun sync(ctx: Context): Boolean {
            val need = LumixHub.prefs.backgroundSync || LumixHub.prefs.offlineGpsTrack
            return if (need) start(ctx) else { stop(ctx); true }
        }

        fun start(ctx: Context): Boolean = try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, LumixBackgroundService::class.java))
            true
        } catch (e: Exception) {
            LumixHub.log.add("Cannot start background service: ${e.message}")
            false
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, LumixBackgroundService::class.java))
        }
    }
}
