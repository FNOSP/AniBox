package com.anibox.mobile.ui.player

import kotlin.math.abs
import kotlin.math.hypot

/** 播放器滑动手势类型（互斥：一次触摸周期内最多激活其中一种，且与长按倍速严格互斥）。 */
internal enum class PlayerDragGestureMode {
    NONE,
    SEEK,
    BRIGHTNESS,
    VOLUME,
}

/** 播放器双击分区动作。 */
internal enum class PlayerDoubleTapAction {
    SEEK_BACKWARD,
    TOGGLE_PAUSE,
    SEEK_FORWARD,
}

/**
 * 播放器手势纯领域策略：
 * - 系统边缘保护区：起点落在顶部 10%、底部 10%、左侧 8%、右侧 8% 范围内时交还给系统，避免下拉通知栏/上划退出/侧滑返回误触；
 * - 拖拽方向裁决与双击分区裁决；
 * - 无 Compose / Android 依赖，便于独立单元测试。
 */
internal object PlayerGesturePolicy {
    const val EDGE_EXCLUSION_TOP_RATIO = 0.10f
    const val EDGE_EXCLUSION_BOTTOM_RATIO = 0.10f
    const val EDGE_EXCLUSION_LEFT_RATIO = 0.08f
    const val EDGE_EXCLUSION_RIGHT_RATIO = 0.08f

    const val DOUBLE_TAP_LEFT_ZONE_RATIO = 0.25f
    const val DOUBLE_TAP_RIGHT_ZONE_RATIO = 0.75f

    /**
     * 判断触摸起点是否落在系统手势边缘保护区内。
     * 容器尺寸尚未就绪（<= 0）时不拦截，返回 false。
     */
    fun isInSystemEdgeExclusionZone(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
    ): Boolean {
        if (width <= 0f || height <= 0f) return false
        val leftBound = width * EDGE_EXCLUSION_LEFT_RATIO
        val rightBound = width * (1f - EDGE_EXCLUSION_RIGHT_RATIO)
        val topBound = height * EDGE_EXCLUSION_TOP_RATIO
        val bottomBound = height * (1f - EDGE_EXCLUSION_BOTTOM_RATIO)
        return x < leftBound || x > rightBound || y < topBound || y > bottomBound
    }

    /** 判断累计位移是否超出触摸防抖阈值（超过后立即取消长按倍速并可切入拖拽）。 */
    fun hasExceededSlop(dx: Float, dy: Float, slopPx: Float): Boolean {
        if (slopPx <= 0f) return dx != 0f || dy != 0f
        return hypot(dx.toDouble(), dy.toDouble()) > slopPx.toDouble()
    }

    /**
     * 根据起手位置与当前偏移锁定唯一滑动手势模式：
     * - 水平主导：快进 / 快退
     * - 垂直主导 + 左半屏：亮度
     * - 垂直主导 + 右半屏：音量
     */
    fun resolveDragMode(
        startX: Float,
        dx: Float,
        dy: Float,
        width: Float,
    ): PlayerDragGestureMode {
        if (abs(dx) >= abs(dy)) return PlayerDragGestureMode.SEEK
        return if (startX < width * 0.5f) {
            PlayerDragGestureMode.BRIGHTNESS
        } else {
            PlayerDragGestureMode.VOLUME
        }
    }

    /** 根据双击横坐标决定快退 / 播放暂停 / 快进。 */
    fun resolveDoubleTapAction(tapX: Float, width: Float): PlayerDoubleTapAction {
        if (width <= 0f) return PlayerDoubleTapAction.TOGGLE_PAUSE
        return when {
            tapX < width * DOUBLE_TAP_LEFT_ZONE_RATIO -> PlayerDoubleTapAction.SEEK_BACKWARD
            tapX > width * DOUBLE_TAP_RIGHT_ZONE_RATIO -> PlayerDoubleTapAction.SEEK_FORWARD
            else -> PlayerDoubleTapAction.TOGGLE_PAUSE
        }
    }
}
