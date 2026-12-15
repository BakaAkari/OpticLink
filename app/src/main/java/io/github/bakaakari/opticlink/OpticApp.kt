package io.github.bakaakari.opticlink

import android.app.Application
import android.content.Intent
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.OpticLumixRoutes
import pl.mwgo.ffsync.OpticFujiRoutes

class OpticApp : Application() {
    override fun onCreate() {
        super.onCreate()
        OpticFujiRoutes.versionName = BuildConfig.VERSION_NAME
        OpticFujiRoutes.versionCode = BuildConfig.VERSION_CODE
        OpticLumixRoutes.versionName = BuildConfig.VERSION_NAME
        OpticLumixRoutes.openMainIntent = { ctx ->
            Intent(ctx, OpticMainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
        LumixHub.init(this)
        OpticCoordinator.init(this)
    }
}
