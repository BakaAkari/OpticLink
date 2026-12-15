package io.github.bakaakari.opticlink.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.service.LumixBackgroundService
import pl.mwgo.ffsync.CameraLinkService
import pl.mwgo.ffsync.Prefs as FujiPrefs

/**
 * Unified boot / upgrade receiver that resumes configured background camera links
 * cleanly across both Fujifilm and Panasonic Lumix drivers.
 */
class OpticBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val fujiPrefs = FujiPrefs(context)
        if (fujiPrefs.cameraEnabled && fujiPrefs.cameraAddress.isNotEmpty()) {
            runCatching { CameraLinkService.start(context) }
        }

        LumixHub.init(context)
        if (LumixHub.prefs.backgroundSync && LumixHub.prefs.paired) {
            runCatching { LumixBackgroundService.start(context) }
        }
    }
}
