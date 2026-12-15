package io.github.bakaakari.lumixlink

import android.content.Context
import android.content.Intent

/**
 * Route hooks registered by `:app` so Lumix foreground services open Optic Link's
 * unified shell without creating a circular dependency.
 */
object OpticLumixRoutes {
    @Volatile
    var openMainIntent: ((Context) -> Intent)? = null

    @Volatile
    var versionName: String = "1.0.0"

    fun mainIntent(context: Context): Intent =
        openMainIntent?.invoke(context)
            ?: context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent()
}
