package com.anibox.mobile.offline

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
import com.anibox.mobile.MainActivity
import com.anibox.mobile.R
import com.anibox.mobile.device.DeviceShellPrefStore

/**
 * 离线缓存前台保活服务：
 * - 任务进行中保持 dataSync 前台服务并推送实时进度通知；
 * - 全部结束后自动停止前台服务；
 * - 尊重 DeviceShellPrefStore 的进度通知与完成提醒开关。
 */
class OfflineDownloadService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_COMPLETE_NOTICE -> {
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "剧集离线缓存" }
                val success = intent.getBooleanExtra(EXTRA_SUCCESS, true)
                val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty()
                if (DeviceShellPrefStore.current(this).downloadCompleteNotifications) {
                    postCompletionNotification(title, success, detail)
                }
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "正在离线缓存" }
                val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0)?.coerceIn(0, 100) ?: 0
                val activeCount = intent?.getIntExtra(EXTRA_ACTIVE_COUNT, 1)?.coerceAtLeast(1) ?: 1
                val speedText = intent?.getStringExtra(EXTRA_SPEED).orEmpty()
                val notification = buildProgressNotification(title, progress, activeCount, speedText)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID_PROGRESS,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                    )
                } else {
                    startForeground(NOTIFICATION_ID_PROGRESS, notification)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun buildProgressNotification(
        title: String,
        progress: Int,
        activeCount: Int,
        speedText: String,
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val contentText = buildString {
            append("$progress%")
            if (speedText.isNotBlank()) append(" · $speedText")
            if (activeCount > 1) append("（共 $activeCount 项）")
        }
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, progress, progress <= 0)
            .setContentIntent(openIntent)
            .build()
    }

    private fun postCompletionNotification(title: String, success: Boolean, detail: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_COMPLETE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(if (success) "缓存完成：$title" else "缓存失败：$title")
            .setContentText(detail.ifBlank { if (success) "可在断网环境下直接播放" else "点击前往离线缓存查看原因并重试" })
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        nm.notify((System.currentTimeMillis() % 100000).toInt() + 2000, notif)
    }

    companion object {
        private const val CHANNEL_PROGRESS = "anibox_offline_progress"
        private const val CHANNEL_COMPLETE = "anibox_offline_complete"
        private const val NOTIFICATION_ID_PROGRESS = 1701

        private const val ACTION_UPDATE = "com.anibox.mobile.offline.UPDATE"
        private const val ACTION_STOP = "com.anibox.mobile.offline.STOP"
        private const val ACTION_COMPLETE_NOTICE = "com.anibox.mobile.offline.COMPLETE"

        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_PROGRESS = "extra_progress"
        private const val EXTRA_ACTIVE_COUNT = "extra_active_count"
        private const val EXTRA_SPEED = "extra_speed"
        private const val EXTRA_SUCCESS = "extra_success"
        private const val EXTRA_DETAIL = "extra_detail"

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_PROGRESS) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_PROGRESS,
                        "离线缓存进度",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply { setShowBadge(false) },
                )
            }
            if (nm.getNotificationChannel(CHANNEL_COMPLETE) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_COMPLETE,
                        "离线缓存完成提醒",
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
        }

        fun updateProgress(
            context: Context,
            title: String,
            progress: Int,
            activeCount: Int,
            speedText: String,
        ) {
            if (!DeviceShellPrefStore.current(context).downloadProgressNotifications) return
            val intent = Intent(context, OfflineDownloadService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PROGRESS, progress)
                putExtra(EXTRA_ACTIVE_COUNT, activeCount)
                putExtra(EXTRA_SPEED, speedText)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun notifyComplete(context: Context, title: String, success: Boolean, detail: String = "") {
            if (!DeviceShellPrefStore.current(context).downloadCompleteNotifications) return
            val intent = Intent(context, OfflineDownloadService::class.java).apply {
                action = ACTION_COMPLETE_NOTICE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUCCESS, success)
                putExtra(EXTRA_DETAIL, detail)
            }
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, OfflineDownloadService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
