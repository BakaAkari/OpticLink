package pl.mwgo.ffsync

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.util.Log

/**
 * Low-power offline GPS track recorder that runs independently of the camera's
 * Bluetooth link whenever [Prefs.offlineTrackEnabled] is switched on.
 *
 * Combines zero-cost `PASSIVE_PROVIDER` observation with conservative low-power
 * active sampling (30 s / 25 m) so shooting sessions without BLE still accumulate
 * accurate WGS-84 track points for EXIF geotagging and GPX export.
 */
object OfflineTrackRecorder {

    private const val PASSIVE_INTERVAL_MS = 10_000L
    private const val ACTIVE_INTERVAL_MS = 30_000L
    private const val ACTIVE_MIN_DISTANCE_M = 25f

    private var appContext: Context? = null
    @Volatile
    private var active = false

    private val listener = LocationListener { fix ->
        appContext?.let { LocationTrack.add(it, fix) }
    }

    /** Synchronizes listener registration with [Prefs.offlineTrackEnabled] and permissions. */
    @SuppressLint("MissingPermission")
    fun sync(context: Context) {
        val app = context.applicationContext
        val enabled = Prefs(app).offlineTrackEnabled
        val permitted = Permissions.hasForegroundLocation(app)
        synchronized(this) {
            if (!enabled || !permitted) {
                stopLocked(app)
                return
            }
            if (active) return
            val manager = app.getSystemService(LocationManager::class.java) ?: return
            appContext = app
            seedLastKnown(app, manager)
            runCatching {
                manager.requestLocationUpdates(
                    LocationManager.PASSIVE_PROVIDER,
                    PASSIVE_INTERVAL_MS,
                    0f,
                    listener,
                    Looper.getMainLooper(),
                )
            }.onFailure { Log.w(Prefs.TAG, "Offline track passive provider unavailable", it) }

            val activeProvider = when {
                manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && manager.hasProvider(LocationManager.FUSED_PROVIDER) ->
                    LocationManager.FUSED_PROVIDER
                else -> null
            }
            if (activeProvider != null) {
                runCatching {
                    manager.requestLocationUpdates(
                        activeProvider,
                        ACTIVE_INTERVAL_MS,
                        ACTIVE_MIN_DISTANCE_M,
                        listener,
                        Looper.getMainLooper(),
                    )
                }.onFailure { Log.w(Prefs.TAG, "Offline track active provider unavailable", it) }
            }
            active = true
            Diagnostics.note("Offline GPS track recorder started")
        }
    }

    fun stop(context: Context) {
        synchronized(this) { stopLocked(context.applicationContext) }
    }

    private fun stopLocked(app: Context) {
        if (!active) return
        runCatching {
            app.getSystemService(LocationManager::class.java)?.removeUpdates(listener)
        }
        active = false
        Diagnostics.note("Offline GPS track recorder stopped")
    }

    @SuppressLint("MissingPermission")
    private fun seedLastKnown(app: Context, manager: LocationManager) {
        val known = manager.allProviders
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { it.hasAccuracy() && it.accuracy <= FujifilmGeo.MAX_ACCURACY_M }
            .maxWithOrNull(compareBy<Location>({ it.provider == LocationManager.GPS_PROVIDER }, { it.time }))
        if (known != null) {
            LocationTrack.add(app, known)
        }
    }
}
