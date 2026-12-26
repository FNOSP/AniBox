package com.anibox.mobile.device

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * 全局语义化触觉反馈（受 DeviceShellPrefStore.hapticFeedback 总开关统一控制）。
 */
enum class HapticEvent {
    NAVIGATE,
    TAP,
    SELECT,
    TOGGLE,
    SUCCESS,
    WARNING,
    ERROR,
    DOWNLOAD_COMPLETE,
}

object AniBoxHaptics {

    fun trigger(context: Context, event: HapticEvent, view: View? = null) {
        if (!DeviceShellPrefStore.current(context).hapticFeedback) return

        // 优先使用 View 原生系统触觉常量（手感最贴近系统线性马达）
        if (view != null && performViewHaptic(view, event)) {
            return
        }
        vibrateFallback(context, event)
    }

    private fun performViewHaptic(view: View, event: HapticEvent): Boolean {
        val constant = when (event) {
            HapticEvent.NAVIGATE, HapticEvent.TAP -> HapticFeedbackConstants.KEYBOARD_TAP
            HapticEvent.SELECT, HapticEvent.TOGGLE -> HapticFeedbackConstants.CLOCK_TICK
            HapticEvent.SUCCESS, HapticEvent.DOWNLOAD_COMPLETE -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.VIRTUAL_KEY
                }
            }
            HapticEvent.WARNING -> HapticFeedbackConstants.LONG_PRESS
            HapticEvent.ERROR -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.REJECT
                } else {
                    HapticFeedbackConstants.LONG_PRESS
                }
            }
        }
        return runCatching { view.performHapticFeedback(constant) }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun vibrateFallback(context: Context, event: HapticEvent) {
        val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val mgr = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            mgr?.defaultVibrator ?: return
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        }
        if (!vibrator.hasVibrator()) return

        runCatching {
            val effect = when (event) {
                HapticEvent.NAVIGATE, HapticEvent.TAP ->
                    VibrationEffect.createOneShot(8L, VibrationEffect.DEFAULT_AMPLITUDE)
                HapticEvent.SELECT, HapticEvent.TOGGLE ->
                    VibrationEffect.createOneShot(10L, VibrationEffect.DEFAULT_AMPLITUDE)
                HapticEvent.SUCCESS ->
                    VibrationEffect.createWaveform(longArrayOf(0L, 12L, 45L, 22L), -1)
                HapticEvent.DOWNLOAD_COMPLETE ->
                    VibrationEffect.createWaveform(longArrayOf(0L, 15L, 50L, 15L, 60L, 25L), -1)
                HapticEvent.WARNING ->
                    VibrationEffect.createWaveform(longArrayOf(0L, 20L, 60L, 20L), -1)
                HapticEvent.ERROR ->
                    VibrationEffect.createWaveform(longArrayOf(0L, 30L, 40L, 30L, 40L, 30L), -1)
            }
            vibrator.vibrate(effect)
        }
    }
}
