package io.github.bakaakari.lumixlink.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.lumixlink.R
import io.github.bakaakari.lumixlink.OpticLumixRoutes

/**
 * Foreground service keeping Wi-Fi photo downloads and USB-C SD card imports alive
 * across screen-off / ColorOS background transitions, with live progress and a Cancel action.
 */
class TransferForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                LumixHub.cancelActiveTransfer()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_FINISH -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: getString(R.string.lumix_transfer_title)
                val detail = intent?.getStringExtra(EXTRA_DETAIL) ?: ""
                val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0) ?: 0
                val max = intent?.getIntExtra(EXTRA_MAX, 100) ?: 100
                val indet = intent?.getBooleanExtra(EXTRA_INDETERMINATE, true) ?: true
                val notif = buildNotification(title, detail, progress, max, indet)
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else 0
                runCatching {
                    ServiceCompat.startForeground(this, NOTIF_ID, notif, type)
                }.onFailure {
                    LumixHub.log.add("Transfer FGS refused: ${it.message}")
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(
        title: String,
        detail: String,
        progress: Int,
        max: Int,
        indeterminate: Boolean,
    ): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.lumix_transfer_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val open = PendingIntent.getActivity(
            this, 10, OpticLumixRoutes.mainIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancel = PendingIntent.getService(
            this, 11, Intent(this, TransferForegroundService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_lumix)
            .setContentTitle(title)
            .setContentText(detail)
            .setProgress(max, progress, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.lumix_action_cancel), cancel)
            .setColor(0xFFE11D48.toInt())
            .build()
    }

    companion object {
        private const val CHANNEL = "lumix_transfer"
        private const val NOTIF_ID = 43
        private const val ACTION_UPDATE = "io.github.bakaakari.lumixlink.TRANSFER_UPDATE"
        private const val ACTION_FINISH = "io.github.bakaakari.lumixlink.TRANSFER_FINISH"
        private const val ACTION_CANCEL = "io.github.bakaakari.lumixlink.TRANSFER_CANCEL"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_DETAIL = "detail"
        private const val EXTRA_PROGRESS = "progress"
        private const val EXTRA_MAX = "max"
        private const val EXTRA_INDETERMINATE = "indet"

        @Volatile private var lastNotifyAt = 0L

        fun startOrUpdate(
            ctx: Context,
            title: String,
            detail: String,
            progress: Int,
            max: Int,
            indeterminate: Boolean = false,
            force: Boolean = false,
        ) {
            val now = System.currentTimeMillis()
            if (!force && now - lastNotifyAt < 350L) return
            lastNotifyAt = now
            val intent = Intent(ctx, TransferForegroundService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
                putExtra(EXTRA_PROGRESS, progress)
                putExtra(EXTRA_MAX, max)
                putExtra(EXTRA_INDETERMINATE, indeterminate)
            }
            runCatching { ContextCompat.startForegroundService(ctx, intent) }
        }

        fun finish(ctx: Context) {
            lastNotifyAt = 0L
            runCatching { ctx.stopService(Intent(ctx, TransferForegroundService::class.java)) }
        }
    }
}
