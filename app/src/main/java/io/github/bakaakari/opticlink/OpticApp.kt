package io.github.bakaakari.opticlink

import android.app.Application
import android.content.Intent
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.OpticLumixRoutes
import pl.mwgo.ffsync.OpticFujiRoutes
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.media.offline.BodyIdentity
import io.github.bakaakari.opticlink.offline.OfflineImportEngine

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
        registerActivityLifecycleCallbacks(CameraIdleGuard)
        fun bodyFor(key: String): String? = OfflineImportEngine.activeBodyKey(CameraBrand.FUJIFILM)
            ?.takeIf { BodyIdentity.fujiKeyBelongs(key, it.removePrefix(BodyIdentity.FUJI_PREFIX)) }
        OpticFujiRoutes.queueUpdates = OfflineImportEngine.bodies
        OpticFujiRoutes.queuedImport = { key ->
            bodyFor(key)?.let { OfflineImportEngine.bodies.value[it]?.queued?.contains(key) }
        }
        OpticFujiRoutes.setQueuedImport = { key, add ->
            bodyFor(key)?.let {
                if (add) OfflineImportEngine.enqueue(it, listOf(key))
                else OfflineImportEngine.dequeue(it, listOf(key))
            }
        }
    }
}
