package me.lampu.lampcord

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
import androidx.core.content.ContextCompat
import me.lampu.lampcord.shared.api.DynamicProxyRouter
import me.lampu.lampcord.shared.clash.ClashCoreController
import me.lampu.lampcord.shared.clash.ClashProxyStore
import me.lampu.lampcord.shared.notifications.NotificationIds
import org.koin.android.ext.android.getKoin

/**
 * Foreground Android Service keeping the embedded mihomo (Clash.Meta) proxy core alive
 * and cleanly tearing it down when the app task is swiped away or the user taps Stop.
 */
class ClashProxyService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                runCatching { getKoin().get<ClashProxyStore>().setAcceleratorEnabled(false) }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE -> {
                if (!ClashCoreController.isRunning) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                val node = intent.getStringExtra(EXTRA_NODE).orEmpty()
                val mgr = getSystemService(NotificationManager::class.java)
                mgr?.notify(NotificationIds.CLASH_ACCELERATOR, buildNotification(node))
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val node = intent.getStringExtra(EXTRA_NODE).orEmpty()
                val notification = buildNotification(node)
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(
                        NotificationIds.CLASH_ACCELERATOR,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                } else {
                    startForeground(NotificationIds.CLASH_ACCELERATOR, notification)
                }
                return START_NOT_STICKY
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Synchronously tear down mihomo & disable runtime routing WITHOUT wiping user's saved clashEnabled preference
        DynamicProxyRouter.clashEnabled = false
        DynamicProxyRouter.evictConnections()
        runCatching { ClashCoreController.stop() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "内置 Clash 节点加速",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "保持内置 mihomo 加速内核在后台稳定运行"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun buildNotification(nodeLabel: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ClashProxyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val detail = if (nodeLabel.isNotBlank()) "当前节点：$nodeLabel" else "内置 mihomo 加速运行中"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setColor(getColor(R.color.notification_accent))
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle("QQCord 节点加速")
            .setContentText(detail)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "关闭加速", stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "qqcord_clash_accelerator"
        private const val ACTION_START = "me.lampu.lampcord.clash.START"
        private const val ACTION_UPDATE = "me.lampu.lampcord.clash.UPDATE"
        private const val ACTION_STOP = "me.lampu.lampcord.clash.STOP"
        private const val EXTRA_NODE = "node"

        fun start(context: Context, nodeLabel: String) {
            val intent = Intent(context, ClashProxyService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_NODE, nodeLabel)
            // Guard against Android 12+ background foreground-service start restriction when FCM wakes app
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun updateNode(context: Context, nodeLabel: String) {
            if (!ClashCoreController.isRunning) return
            val intent = Intent(context, ClashProxyService::class.java)
                .setAction(ACTION_UPDATE)
                .putExtra(EXTRA_NODE, nodeLabel)
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, ClashProxyService::class.java)) }
        }
    }
}
