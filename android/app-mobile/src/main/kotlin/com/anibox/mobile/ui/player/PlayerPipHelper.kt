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
import java.util.UUID

/**
 * 画中画（PiP）统一参数与媒体控制动作构建器：
 * - 自动将横屏/竖屏/超宽屏视频比例钳位到 Android PiP 合法范围 [1/2.39, 2.39/1]；
 * - 底部仅保留最核心的「播放 / 暂停」1 个控制按钮，避免遮挡小窗画面；
 * - 附带进程内随机 nonce，配合 RECEIVER_EXPORTED 确保 SystemUI 跨进程点击 100% 必达且防外部伪造。
 */
object PlayerPipHelper {
    const val ACTION_PIP_CONTROL = "com.anibox.mobile.ACTION_PIP_CONTROL"
    const val EXTRA_CONTROL_TYPE = "control_type"
    private const val EXTRA_NONCE = "pip_nonce"

    const val CONTROL_PLAY_PAUSE = 1

    private val sessionNonce: String = UUID.randomUUID().toString()

    private const val MIN_ASPECT_RATIO = 0.42f // Android 要求 >= 1/2.39 (~0.4184)
    private const val MAX_ASPECT_RATIO = 2.38f // Android 要求 <= 2.39/1

    @Volatile
    private var lastAppliedParamsKey: String? = null

    fun isValidControlIntent(intent: Intent?): Boolean {
        return intent?.action == ACTION_PIP_CONTROL &&
            intent.getStringExtra(EXTRA_NONCE) == sessionNonce
    }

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
                iconRes = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                title = if (isPlaying) "暂停" else "播放",
                controlType = CONTROL_PLAY_PAUSE,
                requestCode = 1002,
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
        val rectKey = if (sourceRectHint != null && !sourceRectHint.isEmpty) {
            "${sourceRectHint.left},${sourceRectHint.top},${sourceRectHint.right},${sourceRectHint.bottom}"
        } else {
            ""
        }
        val paramsKey = "${System.identityHashCode(activity)}|$videoWidth|$videoHeight|$isPlaying|$autoEnter|$rectKey"
        if (lastAppliedParamsKey == paramsKey) return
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
            lastAppliedParamsKey = paramsKey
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
        val disabledKey = "${System.identityHashCode(activity)}|disabled"
        if (lastAppliedParamsKey == disabledKey) return
        runCatching {
            val params = PictureInPictureParams.Builder()
                .setAutoEnterEnabled(false)
                .build()
            activity.setPictureInPictureParams(params)
            lastAppliedParamsKey = disabledKey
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
            .putExtra(EXTRA_NONCE, sessionNonce)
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
