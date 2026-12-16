package pl.mwgo.ffsync

import android.content.Context
import android.content.Intent

/**
 * Decoupled navigation and app metadata bridge injected by `:app` at startup,
 * keeping `:driver-fujifilm` free of any reverse dependency on `:app`.
 */
object OpticFujiRoutes {
    const val ACTION_BASE = "io.github.bakaakari.opticlink"
    const val EXTRA_TAB = "optic_tab"
    const val TAB_SHUTTER = "shutter"
    const val TAB_SETTINGS = "settings"

    /** Null means the displayed picture does not belong to the selected body. */
    var queueUpdates: kotlinx.coroutines.flow.Flow<*> = kotlinx.coroutines.flow.emptyFlow<Unit>()
    var queuedImport: (String) -> Boolean? = { null }
    var setQueuedImport: (String, Boolean) -> Unit = { _, _ -> }

    @Volatile var versionName: String = "1.0.0"
    @Volatile var versionCode: Int = 1

    fun launcherIntent(context: Context, tab: String? = null): Intent {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ?: Intent(Intent.ACTION_MAIN).apply {
                setPackage(context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        if (tab != null) intent.putExtra(EXTRA_TAB, tab)
        return intent
    }

    fun openShutter(context: Context) {
        context.startActivity(launcherIntent(context, TAB_SHUTTER))
    }

    fun openSettings(context: Context) {
        context.startActivity(launcherIntent(context, TAB_SETTINGS))
    }
}
