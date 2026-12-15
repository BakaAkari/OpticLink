package io.github.bakaakari.opticlink.service

import android.companion.CompanionDeviceService
import android.os.Build
import androidx.annotation.RequiresApi
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.service.LumixBackgroundService
import pl.mwgo.ffsync.CameraLinkService
import pl.mwgo.ffsync.FujifilmCamera
import pl.mwgo.ffsync.Prefs as FujiPrefs

/**
 * Unified CompanionDeviceManager presence service waking the appropriate brand driver
 * when a paired Fujifilm or Panasonic Lumix body comes within BLE range.
 */
@RequiresApi(Build.VERSION_CODES.S)
class OpticPresenceService : CompanionDeviceService() {
    @Deprecated("Deprecated in Android 13")
    @Suppress("DEPRECATION")
    override fun onDeviceAppeared(address: String) {
        val fujiPrefs = FujiPrefs(this)
        if (FujifilmCamera.pairedDevices(this).any { it.address.equals(address, ignoreCase = true) } ||
            fujiPrefs.cameraAddress.equals(address, ignoreCase = true)
        ) {
            if (fujiPrefs.cameraEnabled) runCatching { CameraLinkService.start(this) }
            return
        }
        LumixHub.init(this)
        if (LumixHub.prefs.backgroundSync && LumixHub.prefs.paired) {
            runCatching { LumixBackgroundService.start(this) }
        }
    }

    @Deprecated("Deprecated in Android 13")
    @Suppress("DEPRECATION")
    override fun onDeviceDisappeared(address: String) {
        // Brand services manage their own passive disconnect timeouts gracefully.
    }
}
