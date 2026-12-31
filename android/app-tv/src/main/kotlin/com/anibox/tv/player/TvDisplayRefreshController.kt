package com.anibox.tv.player

import android.app.Activity
import android.os.Build
import android.view.Display
import android.view.Surface
import androidx.annotation.RequiresApi
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * TV 自动帧率匹配（AFR）策略（参考 Wholphin / SmartTube / Kodi）：
 * - OFF：关闭，保持系统默认刷新率；
 * - EXACT：优先精确匹配片源帧率（如 23.976fps -> 23.976Hz/24Hz），其次整数倍频；
 * - INTEGER_MULTIPLE：仅切换至整数倍频（如 24fps -> 48Hz/120Hz，25fps -> 50Hz），兼顾流畅与减少电视黑屏握手。
 */
enum class TvAfrMode(val key: String, val label: String) {
    OFF("off", "关闭"),
    EXACT("exact", "精确匹配"),
    INTEGER_MULTIPLE("multiple", "整数倍频"),
    ;

    companion object {
        fun fromKey(key: String?): TvAfrMode =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: OFF
    }
}

data class TvAfrAppliedResult(
    val switched: Boolean,
    val targetHz: Float = 0f,
    val summary: String = "",
)

/**
 * TV 端自动刷新率切换控制器（AFR）：
 * - Android 11+ 同步通过 `Surface.setFrameRate` 与 `WindowManager.LayoutParams.preferredDisplayModeId` 生效；
 * - 严格锁定在当前物理分辨率下选择 `Display.Mode`，绝不降低 4K 分辨率；
 * - 退出播放时一键恢复原始刷新率与显示模式。
 */
class TvDisplayRefreshController(
    private val activity: Activity?,
) {
    private var originalModeId: Int = 0
    private var appliedModeId: Int = 0
    private var lastAppliedFps: Float = 0f
    private var attachedSurface: Surface? = null

    fun attachSurface(surface: Surface?) {
        attachedSurface = surface
    }

    fun applyForVideo(videoFps: Float, mode: TvAfrMode): TvAfrAppliedResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return TvAfrAppliedResult(switched = false)
        }
        if (mode == TvAfrMode.OFF || videoFps < 10f || videoFps > 125f) {
            return TvAfrAppliedResult(switched = false)
        }
        if (abs(videoFps - lastAppliedFps) < 0.08f && appliedModeId != 0) {
            return TvAfrAppliedResult(switched = false)
        }
        val act = activity ?: return TvAfrAppliedResult(switched = false)
        val display = currentDisplay(act) ?: return TvAfrAppliedResult(switched = false)
        val currentMode = display.mode ?: return TvAfrAppliedResult(switched = false)
        if (originalModeId == 0) {
            originalModeId = currentMode.modeId
        }

        // Android 11+ Surface 级帧率提示（无黑屏平滑切帧，支持的设备直接响应）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            attachedSurface?.takeIf { it.isValid }?.let { surface ->
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        surface.setFrameRate(
                            videoFps,
                            Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                            Surface.CHANGE_FRAME_RATE_ALWAYS,
                        )
                    } else {
                        surface.setFrameRate(
                            videoFps,
                            Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                        )
                    }
                }
            }
        }

        // 仅在相同物理分辨率的可用显示模式中匹配最佳刷新率，绝不把 4K 降成 1080p
        val sameResModes = display.supportedModes.filter {
            it.physicalWidth == currentMode.physicalWidth &&
                it.physicalHeight == currentMode.physicalHeight
        }
        val picked = pickBestDisplayMode(sameResModes, videoFps, mode)
            ?: return TvAfrAppliedResult(switched = false)

        if (picked.modeId == currentMode.modeId) {
            lastAppliedFps = videoFps
            appliedModeId = picked.modeId
            return TvAfrAppliedResult(switched = false)
        }

        runCatching {
            val lp = act.window.attributes
            lp.preferredDisplayModeId = picked.modeId
            act.window.attributes = lp
        }.onSuccess {
            lastAppliedFps = videoFps
            appliedModeId = picked.modeId
            val hzText = if (abs(picked.refreshRate - picked.refreshRate.roundToInt()) < 0.05f) {
                "${picked.refreshRate.roundToInt()}Hz"
            } else {
                String.format(java.util.Locale.US, "%.2fHz", picked.refreshRate)
            }
            return TvAfrAppliedResult(
                switched = true,
                targetHz = picked.refreshRate,
                summary = "自动匹配刷新率 $hzText",
            )
        }
        return TvAfrAppliedResult(switched = false)
    }

    fun restore() {
        val act = activity
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            attachedSurface?.takeIf { it.isValid }?.let { surface ->
                runCatching { surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT) }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && act != null && originalModeId != 0 && appliedModeId != originalModeId) {
            runCatching {
                val lp = act.window.attributes
                lp.preferredDisplayModeId = originalModeId
                act.window.attributes = lp
            }
        }
        appliedModeId = 0
        lastAppliedFps = 0f
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun pickBestDisplayMode(
        candidates: List<Display.Mode>,
        videoFps: Float,
        strategy: TvAfrMode,
    ): Display.Mode? {
        if (candidates.isEmpty()) return null
        val exact = candidates.minByOrNull { abs(it.refreshRate - videoFps) }
            ?.takeIf { abs(it.refreshRate - videoFps) <= 0.18f }

        val multiple = candidates
            .mapNotNull { m ->
                val ratio = m.refreshRate / videoFps
                val mult = ratio.roundToInt()
                if (mult in 2..4 && abs(ratio - mult) <= 0.015f) {
                    m to abs(ratio - mult)
                } else {
                    null
                }
            }
            .minByOrNull { it.second }
            ?.first

        return when (strategy) {
            TvAfrMode.EXACT -> exact ?: multiple
            TvAfrMode.INTEGER_MULTIPLE -> multiple ?: exact
            TvAfrMode.OFF -> null
        }
    }

    private fun currentDisplay(activity: Activity): Display? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay
        }
    }
}
