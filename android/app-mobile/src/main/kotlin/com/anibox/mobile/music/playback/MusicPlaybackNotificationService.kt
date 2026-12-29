package com.anibox.mobile.music.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.session.MediaSession
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.anibox.core.model.MusicPlayMode
import com.anibox.mobile.MainActivity
import com.anibox.mobile.R

/**
 * 独立音乐 MediaStyle 前台通知栏与锁屏控制服务（完全独立于视频后台音频服务）：
 * - 绑定 [MusicMediaSessionBridge] 的 `MediaSession.Token`，完整驱动 Android 13–16 沉浸式全封面媒体卡片
 *   （高清专辑封面氛围底图、自适应主题色、波浪可拖动进度条、5 键满配、音频输出切换胶囊与锁屏控制）；
 * - 兼容 Android 8–12：展示着色大封面卡片与 5 键满配（播放模式 / 上一首 / 播放暂停 / 下一首 / 红心收藏），
 *   折叠态突出展示 [上一首, 播放暂停, 下一首]；
 * - 播放时前台保活不可误滑；暂停后降为可右滑清除，右滑自动清理播放态与服务。
 */
class MusicPlaybackNotificationService : Service() {

    data class RenderSnapshot(
        val title: String,
        val artist: String,
        val album: String,
        val qualityBadge: String,
        val isPlaying: Boolean,
        val isFavorite: Boolean,
        val playMode: MusicPlayMode,
        val accentColorArgb: Int,
        val artwork: Bitmap,
        val sessionToken: MediaSession.Token?,
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> {
                actionHandler?.onTogglePlayPause()
                return START_NOT_STICKY
            }
            ACTION_PREV -> {
                actionHandler?.onSkipPrevious()
                return START_NOT_STICKY
            }
            ACTION_NEXT -> {
                actionHandler?.onSkipNext()
                return START_NOT_STICKY
            }
            ACTION_FAVORITE -> {
                actionHandler?.onToggleFavorite()
                return START_NOT_STICKY
            }
            ACTION_PLAY_MODE -> {
                actionHandler?.onCyclePlayMode()
                return START_NOT_STICKY
            }
            ACTION_DISMISS -> {
                actionHandler?.onStop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val snap = currentSnapshot
        if (snap == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel()
        val notification = buildMediaNotification(snap)
        val nm = getSystemService(NotificationManager::class.java)

        if (snap.isPlaying) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }.onFailure {
                nm?.notify(NOTIFICATION_ID, notification)
            }
        } else {
            // 暂停后解除强制常驻锁，保留通知卡片且允许用户优雅右滑关闭
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_DETACH)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(false)
                }
            }
            nm?.notify(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val playing = currentSnapshot?.isPlaying == true
        if (!playing) {
            actionHandler?.onStop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "音乐播放控制",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "音乐播放通知栏与锁屏媒体控制"
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildMediaNotification(snap: RenderSnapshot): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_MUSIC_PLAYER, true)
        }
        val contentPi = PendingIntent.getActivity(
            this,
            5101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val deletePi = servicePendingIntent(ACTION_DISMISS, 5109)

        val modeIconRes = when (snap.playMode) {
            MusicPlayMode.LIST_LOOP -> R.drawable.ic_music_notif_repeat_all
            MusicPlayMode.SHUFFLE -> R.drawable.ic_music_notif_shuffle
            MusicPlayMode.SINGLE_LOOP -> R.drawable.ic_music_notif_repeat_one
        }
        val modeLabel = when (snap.playMode) {
            MusicPlayMode.LIST_LOOP -> "列表循环"
            MusicPlayMode.SHUFFLE -> "随机播放"
            MusicPlayMode.SINGLE_LOOP -> "单曲循环"
        }
        val playPauseIconRes = if (snap.isPlaying) {
            R.drawable.ic_music_notif_pause
        } else {
            R.drawable.ic_music_notif_play
        }
        val playPauseLabel = if (snap.isPlaying) "暂停" else "播放"
        val favIconRes = if (snap.isFavorite) {
            R.drawable.ic_music_notif_heart_filled
        } else {
            R.drawable.ic_music_notif_heart_outline
        }
        val favLabel = if (snap.isFavorite) "取消收藏" else "收藏"

        val mediaStyle = Notification.MediaStyle()
            .setShowActionsInCompactView(1, 2, 3)
        snap.sessionToken?.let { mediaStyle.setMediaSession(it) }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val subtitle = snap.artist.ifBlank { "AniBox 音乐" }
        val subText = snap.qualityBadge.ifBlank { snap.album }

        builder
            .setSmallIcon(R.drawable.ic_music_notif_small)
            .setLargeIcon(snap.artwork)
            .setContentTitle(snap.title.ifBlank { "正在播放" })
            .setContentText(subtitle)
            .setSubText(subText.takeIf { it.isNotBlank() && it != subtitle })
            .setContentIntent(contentPi)
            .setDeleteIntent(deletePi)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(snap.isPlaying)
            .setColor(snap.accentColorArgb)
            .setStyle(mediaStyle)
            .addAction(buildAction(modeIconRes, modeLabel, ACTION_PLAY_MODE, 5102))
            .addAction(buildAction(R.drawable.ic_music_notif_prev, "上一首", ACTION_PREV, 5103))
            .addAction(buildAction(playPauseIconRes, playPauseLabel, ACTION_PLAY_PAUSE, 5104))
            .addAction(buildAction(R.drawable.ic_music_notif_next, "下一首", ACTION_NEXT, 5105))
            .addAction(buildAction(favIconRes, favLabel, ACTION_FAVORITE, 5106))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setColorized(true)
        }

        return builder.build()
    }

    private fun buildAction(iconRes: Int, title: String, action: String, reqCode: Int): Notification.Action {
        val pi = servicePendingIntent(action, reqCode)
        return Notification.Action.Builder(Icon.createWithResource(this, iconRes), title, pi).build()
    }

    private fun servicePendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, MusicPlaybackNotificationService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val CHANNEL_ID = "anibox_music_playback"
        private const val NOTIFICATION_ID = 4301

        const val EXTRA_OPEN_MUSIC_PLAYER = "com.anibox.mobile.extra.OPEN_MUSIC_PLAYER"

        private const val ACTION_PLAY_PAUSE = "com.anibox.mobile.music.ACTION_PLAY_PAUSE"
        private const val ACTION_PREV = "com.anibox.mobile.music.ACTION_PREV"
        private const val ACTION_NEXT = "com.anibox.mobile.music.ACTION_NEXT"
        private const val ACTION_FAVORITE = "com.anibox.mobile.music.ACTION_FAVORITE"
        private const val ACTION_PLAY_MODE = "com.anibox.mobile.music.ACTION_PLAY_MODE"
        private const val ACTION_DISMISS = "com.anibox.mobile.music.ACTION_DISMISS"

        @Volatile
        var currentSnapshot: RenderSnapshot? = null

        @Volatile
        var actionHandler: MusicMediaSessionBridge.Callbacks? = null

        fun update(context: Context, snapshot: RenderSnapshot) {
            currentSnapshot = snapshot
            val intent = Intent(context.applicationContext, MusicPlaybackNotificationService::class.java)
            runCatching {
                if (snapshot.isPlaying) {
                    ContextCompat.startForegroundService(context.applicationContext, intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }.onFailure {
                // 某些后台启动受限场景兜底直接刷新已有通知
                runCatching {
                    val nm = context.applicationContext.getSystemService(NotificationManager::class.java)
                    if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                            nm.createNotificationChannel(
                                NotificationChannel(CHANNEL_ID, "音乐播放控制", NotificationManager.IMPORTANCE_LOW),
                            )
                        }
                    }
                }
            }
        }

        fun stop(context: Context) {
            currentSnapshot = null
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, MusicPlaybackNotificationService::class.java),
                )
            }
            runCatching {
                context.applicationContext
                    .getSystemService(NotificationManager::class.java)
                    ?.cancel(NOTIFICATION_ID)
            }
        }
    }
}
