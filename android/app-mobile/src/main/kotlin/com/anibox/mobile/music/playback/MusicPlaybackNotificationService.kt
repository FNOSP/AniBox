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
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.anibox.core.model.MusicPlayMode
import com.anibox.mobile.MainActivity
import com.anibox.mobile.R
import com.anibox.mobile.ui.music.theme.MusicNotificationStyle

/**
 * 独立音乐前台通知栏控制服务（支持三套精制皮肤自由热切换，与视频后台音频彻底解耦）：
 * - [MusicNotificationStyle.GLASS_AURORA]（默认）：全自绘流光封面玻璃卡片（弥散柔光氛围底卡 + 16dp 圆角封面 +
 *   极细流光进度条 + 纯白圆形居中主控 5 键 + 右上角零卡顿音频设备胶囊），彻底告别原生 AOSP 丑卡片与 4 秒卡死弹窗；
 * - [MusicNotificationStyle.FROSTED_LIGHT]：AniBox 同系冰川浅蓝磨砂玻璃卡片 + 靛蓝圆球主控 5 键；
 * - [MusicNotificationStyle.SYSTEM_NATIVE]：保留系统原生 MediaStyle 媒体卡片供真机按需选用。
 */
class MusicPlaybackNotificationService : Service() {

    data class RenderSnapshot(
        val title: String,
        val artist: String,
        val album: String,
        val badge: String,
        val outputDeviceName: String,
        val positionMs: Long,
        val durationMs: Long,
        val isPlaying: Boolean,
        val isFavorite: Boolean,
        val playMode: MusicPlayMode,
        val accentColorArgb: Int,
        val artwork: Bitmap,
        val style: MusicNotificationStyle,
        val sessionToken: MediaSession.Token?,
    ) {
        fun signature(): String {
            val progressBucket = if (durationMs > 0L) {
                ((positionMs * 250L) / durationMs).coerceIn(0L, 250L)
            } else {
                0L
            }
            val posSec = positionMs / 1000L
            val durSec = durationMs / 1000L
            return buildString {
                append(style.id).append('|')
                append(title).append('|')
                append(artist).append('|')
                append(badge).append('|')
                append(outputDeviceName).append('|')
                append(isPlaying).append('|')
                append(isFavorite).append('|')
                append(playMode.name).append('|')
                append(accentColorArgb).append('|')
                append(artwork.generationId).append('|')
                if (style != MusicNotificationStyle.SYSTEM_NATIVE) {
                    append(progressBucket).append('|').append(posSec).append('|').append(durSec)
                }
            }
        }
    }

    private var inForeground = false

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
                inForeground = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val snap = currentSnapshot
        if (snap == null) {
            inForeground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel()
        val notification = buildNotification(snap)
        val nm = getSystemService(NotificationManager::class.java)

        if (snap.isPlaying) {
            if (!inForeground) {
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
                    inForeground = true
                }.onFailure {
                    nm?.notify(NOTIFICATION_ID, notification)
                }
            } else {
                nm?.notify(NOTIFICATION_ID, notification)
            }
        } else {
            if (inForeground) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        stopForeground(STOP_FOREGROUND_DETACH)
                    } else {
                        @Suppress("DEPRECATION")
                        stopForeground(false)
                    }
                }
                inForeground = false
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
            inForeground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        inForeground = false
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
                    description = "音乐播放通知栏与锁屏控制"
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(snap: RenderSnapshot): Notification {
        return when (snap.style) {
            MusicNotificationStyle.SYSTEM_NATIVE -> buildSystemNativeMediaNotification(snap)
            MusicNotificationStyle.GLASS_AURORA,
            MusicNotificationStyle.FROSTED_LIGHT,
            -> buildCustomGlassNotification(snap)
        }
    }

    private fun buildCustomGlassNotification(snap: RenderSnapshot): Notification {
        val isLight = snap.style == MusicNotificationStyle.FROSTED_LIGHT
        val visuals = MusicNotificationArtwork.getOrRenderCardVisuals(
            artwork = snap.artwork,
            accentColor = snap.accentColorArgb,
            style = snap.style,
        )

        val openPlayerPi = activityPendingIntent(EXTRA_OPEN_MUSIC_PLAYER, 5101)
        val openOutputPi = activityPendingIntent(EXTRA_OPEN_MUSIC_AUDIO_OUTPUT, 5108)
        val deletePi = servicePendingIntent(ACTION_DISMISS, 5109)
        val prevPi = servicePendingIntent(ACTION_PREV, 5103)
        val playPausePi = servicePendingIntent(ACTION_PLAY_PAUSE, 5104)
        val nextPi = servicePendingIntent(ACTION_NEXT, 5105)
        val favPi = servicePendingIntent(ACTION_FAVORITE, 5106)
        val modePi = servicePendingIntent(ACTION_PLAY_MODE, 5102)

        val playPauseIconRes = if (isLight) {
            if (snap.isPlaying) R.drawable.ic_music_notif_pause else R.drawable.ic_music_notif_play
        } else {
            if (snap.isPlaying) R.drawable.ic_music_notif_pause_dark else R.drawable.ic_music_notif_play_dark
        }
        val modeIconRes = if (isLight) {
            when (snap.playMode) {
                MusicPlayMode.LIST_LOOP -> R.drawable.ic_music_notif_repeat_all_dark
                MusicPlayMode.SHUFFLE -> R.drawable.ic_music_notif_shuffle_dark
                MusicPlayMode.SINGLE_LOOP -> R.drawable.ic_music_notif_repeat_one_dark
            }
        } else {
            when (snap.playMode) {
                MusicPlayMode.LIST_LOOP -> R.drawable.ic_music_notif_repeat_all
                MusicPlayMode.SHUFFLE -> R.drawable.ic_music_notif_shuffle
                MusicPlayMode.SINGLE_LOOP -> R.drawable.ic_music_notif_repeat_one
            }
        }
        val favIconRes = when {
            snap.isFavorite -> R.drawable.ic_music_notif_heart_red
            isLight -> R.drawable.ic_music_notif_heart_outline_dark
            else -> R.drawable.ic_music_notif_heart_outline
        }

        val title = snap.title.ifBlank { "正在播放" }
        val subtitle = buildString {
            append(snap.artist.ifBlank { "AniBox 音乐" })
            val alb = snap.album.trim()
            if (alb.isNotBlank() && alb != "单曲" && alb != snap.artist && alb != title) {
                append("  ")
                append(alb)
            }
        }

        val collapsedLayoutRes = if (isLight) {
            R.layout.layout_music_notif_collapsed_light
        } else {
            R.layout.layout_music_notif_collapsed_aurora
        }
        val expandedLayoutRes = if (isLight) {
            R.layout.layout_music_notif_expanded_light
        } else {
            R.layout.layout_music_notif_expanded_aurora
        }

        val collapsedView = RemoteViews(packageName, collapsedLayoutRes).apply {
            setImageViewBitmap(R.id.iv_card_bg, visuals.collapsedBg)
            setImageViewBitmap(R.id.iv_cover, visuals.roundedCover)
            setTextViewText(R.id.tv_title, title)
            setTextViewText(R.id.tv_artist, snap.artist.ifBlank { "AniBox 音乐" })
            setImageViewResource(R.id.btn_play_pause, playPauseIconRes)
            setOnClickPendingIntent(R.id.btn_prev, prevPi)
            setOnClickPendingIntent(R.id.btn_play_pause, playPausePi)
            setOnClickPendingIntent(R.id.btn_next, nextPi)
        }

        val safeDur = snap.durationMs.coerceAtLeast(0L)
        val safePos = snap.positionMs.coerceIn(0L, safeDur.takeIf { it > 0L } ?: Long.MAX_VALUE)
        val progress = if (safeDur > 0L) ((safePos * 1000L) / safeDur).toInt().coerceIn(0, 1000) else 0

        val expandedView = RemoteViews(packageName, expandedLayoutRes).apply {
            setImageViewBitmap(R.id.iv_card_bg, visuals.expandedBg)
            setImageViewBitmap(R.id.iv_cover, visuals.roundedCover)
            setTextViewText(R.id.tv_title, title)
            setTextViewText(R.id.tv_artist, subtitle)
            if (snap.badge.isNotBlank()) {
                setViewVisibility(R.id.tv_badge, View.VISIBLE)
                setTextViewText(R.id.tv_badge, snap.badge)
            } else {
                setViewVisibility(R.id.tv_badge, View.GONE)
            }
            setTextViewText(R.id.tv_output_device, snap.outputDeviceName.ifBlank { "扬声器" })
            setTextViewText(R.id.tv_pos, MusicNotificationArtwork.formatDurationLabel(safePos))
            setTextViewText(
                R.id.tv_dur,
                if (safeDur > 0L) MusicNotificationArtwork.formatDurationLabel(safeDur) else "--:--",
            )
            setProgressBar(R.id.pb_progress, 1000, progress, false)

            setImageViewResource(R.id.btn_play_mode, modeIconRes)
            setImageViewResource(R.id.btn_play_pause, playPauseIconRes)
            setImageViewResource(R.id.btn_favorite, favIconRes)

            setOnClickPendingIntent(R.id.btn_output_device, openOutputPi)
            setOnClickPendingIntent(R.id.btn_close, deletePi)
            setOnClickPendingIntent(R.id.btn_play_mode, modePi)
            setOnClickPendingIntent(R.id.btn_prev, prevPi)
            setOnClickPendingIntent(R.id.btn_play_pause, playPausePi)
            setOnClickPendingIntent(R.id.btn_next, nextPi)
            setOnClickPendingIntent(R.id.btn_favorite, favPi)
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        builder
            .setSmallIcon(R.drawable.ic_music_notif_small)
            .setContentTitle(title)
            .setContentText(snap.artist.ifBlank { "AniBox 音乐" })
            .setContentIntent(openPlayerPi)
            .setDeleteIntent(deletePi)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(snap.isPlaying)
            .setCustomContentView(collapsedView)
            .setCustomBigContentView(expandedView)
            .setCustomHeadsUpContentView(collapsedView)

        return builder.build()
    }

    private fun buildSystemNativeMediaNotification(snap: RenderSnapshot): Notification {
        val contentPi = activityPendingIntent(EXTRA_OPEN_MUSIC_PLAYER, 5101)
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

        builder
            .setSmallIcon(R.drawable.ic_music_notif_small)
            .setLargeIcon(snap.artwork)
            .setContentTitle(snap.title.ifBlank { "正在播放" })
            .setContentText(subtitle)
            .setSubText(snap.badge.takeIf { it.isNotBlank() && it != subtitle })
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

    private fun activityPendingIntent(extraKey: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(extraKey, true)
        }
        return PendingIntent.getActivity(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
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
        const val EXTRA_OPEN_MUSIC_AUDIO_OUTPUT = "com.anibox.mobile.extra.OPEN_MUSIC_AUDIO_OUTPUT"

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

        @Volatile
        private var lastDispatchedSignature: String = ""

        @Volatile
        private var lastDispatchedStyle: MusicNotificationStyle? = null

        fun update(context: Context, snapshot: RenderSnapshot, force: Boolean = false) {
            val sig = snapshot.signature()
            if (!force && sig == lastDispatchedSignature) {
                return
            }
            val styleChanged = lastDispatchedStyle != null && lastDispatchedStyle != snapshot.style
            lastDispatchedSignature = sig
            lastDispatchedStyle = snapshot.style
            currentSnapshot = snapshot

            if (styleChanged) {
                // 切换皮肤（尤其在系统原生 MediaStyle 与自定义卡片之间切换）时先清旧卡片，避免 SystemUI 残留旧模板
                runCatching {
                    context.applicationContext
                        .getSystemService(NotificationManager::class.java)
                        ?.cancel(NOTIFICATION_ID)
                }
            }

            val intent = Intent(context.applicationContext, MusicPlaybackNotificationService::class.java)
            runCatching {
                if (snapshot.isPlaying) {
                    ContextCompat.startForegroundService(context.applicationContext, intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            currentSnapshot = null
            lastDispatchedSignature = ""
            lastDispatchedStyle = null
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
