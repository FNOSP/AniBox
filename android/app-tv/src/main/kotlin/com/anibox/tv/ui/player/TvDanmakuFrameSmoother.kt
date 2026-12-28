package com.anibox.tv.ui.player

import kotlin.math.max

/**
 * TV 端弹幕帧间隔平滑器（借鉴 open-ani/animeko `FrameTimeSmoother`，对齐手机端实现）：
 * - 通过不对称低通 EMA 估计刷新周期，杜绝单次调度抖动或偶发掉帧后的“停顿 -> 猛追”视觉卡顿；
 * - 超过 250ms 的真实长间隔（切后台/暂停恢复）直接透传，不污染刷新周期估计值。
 */
internal class TvDanmakuFrameSmoother(
    private val smoothingFactor: Float = 1f / 64f,
    private val trackingFactor: Float = 1f / 4f,
    private val rateChangeTolerance: Float = 0.125f,
    private val trackingTolerance: Float = 0.03f,
    private val shorterRunLength: Int = 4,
    private val longerRunLength: Int = 24,
    private val snapThresholdNanos: Long = 250_000_000L,
) {
    private var periodNanos: Float = 0f
    private var sampleCount: Int = 0
    private var deviationRun: Int = 0

    private val isTrackingRateChange: Boolean
        get() = deviationRun >= longerRunLength || deviationRun <= -shorterRunLength

    fun reset() {
        periodNanos = 0f
        sampleCount = 0
        deviationRun = 0
    }

    fun smooth(rawDeltaNanos: Long): Long {
        if (rawDeltaNanos <= 0L) return 0L
        if (rawDeltaNanos >= snapThresholdNanos) {
            deviationRun = 0
            return rawDeltaNanos
        }
        if (periodNanos == 0f) {
            periodNanos = rawDeltaNanos.toFloat().coerceIn(MIN_PERIOD_NANOS, MAX_PERIOD_NANOS)
            sampleCount = 1
            return rawDeltaNanos
        }
        val clamped = rawDeltaNanos.toFloat()
            .coerceIn(periodNanos * 0.5f, periodNanos * 2f)
            .coerceIn(MIN_PERIOD_NANOS, MAX_PERIOD_NANOS)
        val deviation = clamped - periodNanos
        val tolerance = periodNanos * if (isTrackingRateChange) trackingTolerance else rateChangeTolerance
        deviationRun = when {
            deviation > tolerance -> if (deviationRun > 0) deviationRun + 1 else 1
            deviation < -tolerance -> if (deviationRun < 0) deviationRun - 1 else -1
            else -> 0
        }
        val factor = when {
            isTrackingRateChange -> trackingFactor
            deviation > 0f && deviationRun > 1 -> smoothingFactor / deviationRun.toFloat()
            else -> max(smoothingFactor, 1f / (sampleCount + 1).toFloat())
        }
        periodNanos = (periodNanos + deviation * factor).coerceIn(MIN_PERIOD_NANOS, MAX_PERIOD_NANOS)
        if (sampleCount < Int.MAX_VALUE) sampleCount++
        return periodNanos.toLong()
    }

    private companion object {
        const val MIN_PERIOD_NANOS = 1_000_000_000f / 240f
        const val MAX_PERIOD_NANOS = 1_000_000_000f / 15f
    }
}
