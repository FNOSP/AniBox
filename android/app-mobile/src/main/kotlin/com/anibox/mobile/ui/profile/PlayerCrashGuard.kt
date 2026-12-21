package com.anibox.mobile.ui.profile

import android.content.Context
import com.anibox.core.model.MobilePlayTracer
import com.anibox.core.model.ShaderPreset

data class PlaybackCrashRecovery(
    val title: String,
    val message: String,
    val updatedPrefs: PlayerPrefConfig,
)

/**
 * 播放器崩溃熔断保护：
 * - 进入播放器时同步落盘活跃会话标记（含当前超分、硬解模式与片源摘要）
 * - 正常退出播放器时清除标记
 * - 下次启动若发现脏标记，说明上次播放中途发生原生崩溃或异常终止，自动降级为安全播放配置并提示用户
 */
object PlayerCrashGuard {
    private const val PREFS_NAME = "anibox_player_crash_guard_v1"
    private const val KEY_ACTIVE = "playback_active"
    private const val KEY_ENTER_TS = "enter_ts"
    private const val KEY_SHADER = "shader"
    private const val KEY_HWDEC = "hwdec"
    private const val KEY_TITLE = "title"

    fun markPlaybackEntered(
        context: Context,
        shader: ShaderPreset,
        hwdecMode: HwdecMode,
        title: String,
    ) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ACTIVE, true)
            .putLong(KEY_ENTER_TS, System.currentTimeMillis())
            .putString(KEY_SHADER, shader.key)
            .putString(KEY_HWDEC, hwdecMode.key)
            .putString(KEY_TITLE, title.take(80))
            .commit()
    }

    fun markPlaybackExitedCleanly(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ACTIVE, false)
            .apply()
    }

    fun checkAndRecoverIfNeeded(
        context: Context,
        prefStore: PlayerPrefStore,
    ): PlaybackCrashRecovery? {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return null

        val lastShaderKey = prefs.getString(KEY_SHADER, ShaderPreset.OFF.key).orEmpty()
        val lastHwdecKey = prefs.getString(KEY_HWDEC, HwdecMode.MEDIACODEC_COPY.key).orEmpty()
        val lastTitle = prefs.getString(KEY_TITLE, "").orEmpty()
        val enterTs = prefs.getLong(KEY_ENTER_TS, 0L)

        // 先清除脏标记，避免重复弹窗
        prefs.edit().putBoolean(KEY_ACTIVE, false).commit()

        val current = prefStore.load()
        val (recovered, actionDesc) = when {
            current.defaultShader != ShaderPreset.OFF || current.autoAnimeShaderEnabled -> {
                current.copy(
                    defaultShader = ShaderPreset.OFF,
                    autoAnimeShaderEnabled = false,
                ) to "已自动关闭 Anime4K 超分与动漫自动超分"
            }
            current.hwdecMode != HwdecMode.SOFTWARE -> {
                current.copy(
                    hwdecMode = HwdecMode.SOFTWARE,
                    hwdecEnabled = false,
                ) to "已自动切换为软件解码兜底模式"
            }
            else -> current to "已保留当前安全播放配置"
        }

        if (recovered != current) {
            prefStore.save(recovered)
        }

        val reason = "上次播放中途异常退出（着色器=$lastShaderKey，解码=$lastHwdecKey），$actionDesc"
        val detail = buildString {
            appendLine("Title: ${lastTitle.ifBlank { "未知片源" }}")
            appendLine("EnteredAt: $enterTs")
            appendLine("Shader: $lastShaderKey  Hwdec: $lastHwdecKey")
            appendLine("Action: $actionDesc")
            appendLine("RecentTrace:")
            append(MobilePlayTracer.dump())
        }
        CrashHistoryStore.recordCustomIncident(
            context = appCtx,
            kind = CrashKind.PLAYBACK_GUARD,
            reason = reason,
            detail = detail,
        )

        return PlaybackCrashRecovery(
            title = "已启用播放安全保护",
            message = "检测到上次播放过程中发生异常闪退，$actionDesc。你可以在「设置 / 播放设置」中重新调整。",
            updatedPrefs = recovered,
        )
    }
}
