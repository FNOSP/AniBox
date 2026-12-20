package com.anibox.mobile.player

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

/**
 * 后台纯音频播放前台服务：
 * - 开启「后台播放」切后台时启动，保持音频流不被系统回收；
 * - 通知栏提供播放/暂停快捷按钮与一键返回播放器入口。
 */
class BackgroundAudioService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PAUSE -> {
                onTogglePauseCallback?.invoke()
                val playing = isPlayingProvider?.invoke() ?: false
                val title = currentTitleProvider?.invoke().orEmpty().ifBlank { "AniBox 后台播放中" }
                updateNotification(title, playing)
                return START_NOT_STICKY
            }

            ACTION_STOP -> {
                onStopCallback?.invoke()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
            .ifBlank { currentTitleProvider?.invoke().orEmpty() }
            .ifBlank { "AniBox 后台播放中" }
        val playing = intent?.getBooleanExtra(EXTRA_PLAYING, true)
            ?: (isPlayingProvider?.invoke() ?: true)

        ensureChannel()
        val notification = buildNotification(title, playing)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    private fun updateNotification(title: String, playing: Boolean) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(title, playing))
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "后台音频播放",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "息屏或切换应用时保持视频音频继续播放"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(title: String, playing: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val toggleIntent = Intent(this, BackgroundAudioService::class.java).apply {
            action = ACTION_TOGGLE_PAUSE
        }
        val togglePi = PendingIntent.getService(
            this,
            102,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, BackgroundAudioService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            103,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(if (playing) "后台纯音频播放中 · 点击返回视频" else "已暂停 · 点击返回视频")
            .setContentIntent(contentPi)
            .setOngoing(playing)
            .setSilent(true)
            .addAction(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "暂停" else "继续",
                togglePi,
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "停止",
                stopPi,
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "anibox_bg_audio"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_TOGGLE_PAUSE = "com.anibox.mobile.action.BG_AUDIO_TOGGLE"
        private const val ACTION_STOP = "com.anibox.mobile.action.BG_AUDIO_STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PLAYING = "playing"

        @Volatile
        var currentTitleProvider: (() -> String)? = null

        @Volatile
        var isPlayingProvider: (() -> Boolean)? = null

        @Volatile
        var onTogglePauseCallback: (() -> Unit)? = null

        @Volatile
        var onStopCallback: (() -> Unit)? = null

        fun start(context: Context, title: String, playing: Boolean) {
            val intent = Intent(context, BackgroundAudioService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PLAYING, playing)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, BackgroundAudioService::class.java))
            }
        }
    }
}
