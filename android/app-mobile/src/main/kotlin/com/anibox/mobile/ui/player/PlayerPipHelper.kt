package com.anibox.mobile.ui.player

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.annotation.RequiresApi

/**
 * 画中画（PiP）统一参数与媒体控制动作构建器：
 * - 自动将横屏/竖屏/超宽屏视频比例钳位到 Android PiP 合法范围 [1/2.39, 2.39/1]；
 * - 提供快退 10 秒 / 播放或暂停 / 快进 10 秒系统小窗控制按钮；
 * - 在 Android 12+ 上自动配置无缝缩放与播放态自动进入小窗。
 */
object PlayerPipHelper {
    const val ACTION_PIP_CONTROL = "com.anibox.mobile.ACTION_PIP_CONTROL"
    const val EXTRA_CONTROL_TYPE = "control_type"

    const val CONTROL_PLAY_PAUSE = 1
    const val CONTROL_SEEK_BACK = 2
    const val CONTROL_SEEK_FORWARD = 3

    private const val MIN_ASPECT_RATIO = 0.42f // Android 要求 >= 1/2.39 (~0.4184)
    private const val MAX_ASPECT_RATIO = 2.38f // Android 要求 <= 2.39/1

    /** 将真实视频宽高转换为 Android PiP 合法的 Rational（兼容竖屏 9:16 与宽屏 21:9） */
    fun computeSafeAspectRatio(videoWidth: Int, videoHeight: Int): Rational {
        if (videoWidth <= 0 || videoHeight <= 0) {
            return Rational(16, 9)
        }
        val ratio = videoWidth.toFloat() / videoHeight.toFloat()
        val clamped = ratio.coerceIn(MIN_ASPECT_RATIO, MAX_ASPECT_RATIO)
        return Rational((clamped * 1000f).toInt().coerceAtLeast(420), 1000)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun buildParams(
        context: Context,
        videoWidth: Int,
        videoHeight: Int,
        isPlaying: Boolean,
        autoEnter: Boolean,
        sourceRectHint: Rect? = null,
    ): PictureInPictureParams {
        val aspect = computeSafeAspectRatio(videoWidth, videoHeight)
        val actions = listOf(
            createAction(
                context = context,
                iconRes = android.R.drawable.ic_media_rew,
                title = "快退10秒",
                controlType = CONTROL_SEEK_BACK,
                requestCode = 1001,
            ),
            createAction(
                context = context,
                iconRes = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                title = if (isPlaying) "暂停" else "播放",
                controlType = CONTROL_PLAY_PAUSE,
                requestCode = 1002,
            ),
            createAction(
                context = context,
                iconRes = android.R.drawable.ic_media_ff,
                title = "快进10秒",
                controlType = CONTROL_SEEK_FORWARD,
                requestCode = 1003,
            ),
        )

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(aspect)
            .setActions(actions)

        if (sourceRectHint != null && !sourceRectHint.isEmpty) {
            builder.setSourceRectHint(sourceRectHint)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    fun updateParamsSafely(
        activity: Activity?,
        videoWidth: Int,
        videoHeight: Int,
        isPlaying: Boolean,
        autoEnter: Boolean,
        sourceRectHint: Rect? = null,
    ) {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (activity.isFinishing || activity.isDestroyed) return
        runCatching {
            val params = buildParams(
                context = activity,
                videoWidth = videoWidth,
                videoHeight = videoHeight,
                isPlaying = isPlaying,
                autoEnter = autoEnter,
                sourceRectHint = sourceRectHint,
            )
            activity.setPictureInPictureParams(params)
        }
    }

    fun enterPipSafely(
        activity: Activity?,
        videoWidth: Int,
        videoHeight: Int,
        isPlaying: Boolean,
        sourceRectHint: Rect? = null,
    ): Boolean {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (activity.isFinishing || activity.isDestroyed) return false
        return runCatching {
            val params = buildParams(
                context = activity,
                videoWidth = videoWidth,
                videoHeight = videoHeight,
                isPlaying = isPlaying,
                autoEnter = isPlaying,
                sourceRectHint = sourceRectHint,
            )
            activity.enterPictureInPictureMode(params)
        }.getOrDefault(false)
    }

    fun disableAutoEnter(activity: Activity?) {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (activity.isFinishing || activity.isDestroyed) return
        runCatching {
            val params = PictureInPictureParams.Builder()
                .setAutoEnterEnabled(false)
                .build()
            activity.setPictureInPictureParams(params)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun createAction(
        context: Context,
        iconRes: Int,
        title: String,
        controlType: Int,
        requestCode: Int,
    ): RemoteAction {
        val intent = Intent(ACTION_PIP_CONTROL)
            .setPackage(context.packageName)
            .putExtra(EXTRA_CONTROL_TYPE, controlType)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return RemoteAction(
            Icon.createWithResource(context, iconRes),
            title,
            title,
            pendingIntent,
        )
    }
}
