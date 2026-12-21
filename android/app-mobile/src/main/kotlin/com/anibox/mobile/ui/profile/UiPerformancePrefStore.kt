package com.anibox.mobile.ui.profile

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class UiPerformanceMode(val key: String, val displayName: String) {
    AUTO("auto", "自动"),
    SMOOTH("smooth", "流畅优先"),
    QUALITY("quality", "效果优先");

    companion object {
        fun fromKey(key: String?): UiPerformanceMode = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

data class UiPerformanceConfig(
    val mode: UiPerformanceMode = UiPerformanceMode.AUTO,
    val motionEnabled: Boolean = true,
)

/**
 * 界面性能与动效偏好持久化（单进程 StateFlow，修改后 AppShell 即时生效）：
 * - 流畅优先：关闭高开销实时离屏磨砂录制，减少中低端机型掉帧
 * - 效果优先：完整启用液态玻璃实时模糊与动态过渡
 * - 自动：按系统版本与设备能力智能启用
 */
object UiPerformancePrefStore {
    private const val PREFS_NAME = "anibox_ui_perf_prefs_v1"
    private const val KEY_MODE = "perf_mode"
    private const val KEY_MOTION = "motion_enabled"

    @Volatile
    private var initialized = false
    private val _state = MutableStateFlow(UiPerformanceConfig())

    fun observe(context: Context): StateFlow<UiPerformanceConfig> {
        ensureLoaded(context)
        return _state.asStateFlow()
    }

    fun current(context: Context): UiPerformanceConfig {
        ensureLoaded(context)
        return _state.value
    }

    fun update(context: Context, transform: (UiPerformanceConfig) -> UiPerformanceConfig) {
        ensureLoaded(context)
        val next = transform(_state.value)
        _state.value = next
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, next.mode.key)
            .putBoolean(KEY_MOTION, next.motionEnabled)
            .apply()
    }

    private fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _state.value = UiPerformanceConfig(
                mode = UiPerformanceMode.fromKey(prefs.getString(KEY_MODE, UiPerformanceMode.AUTO.key)),
                motionEnabled = prefs.getBoolean(KEY_MOTION, true),
            )
            initialized = true
        }
    }
}
