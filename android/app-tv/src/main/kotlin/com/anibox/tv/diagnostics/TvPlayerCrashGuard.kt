package com.anibox.tv.diagnostics

import android.content.Context
import com.anibox.core.model.MobilePlayTracer
import com.anibox.core.model.ShaderPreset
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.tv.data.TvPlayerPrefs
import com.anibox.tv.data.TvPrefStore

data class TvPlaybackCrashRecovery(
    val title: String,
    val message: String,
    val errorSummary: String,
    val updatedPrefs: TvPlayerPrefs,
)

/**
 * TV 端播放器崩溃熔断保护（完整移植手机端 PlayerCrashGuard）：
 * - 进入播放器同步落盘活跃会话标记（含引擎、超分、硬解模式与片源摘要）；
 * - 正常退出播放器时清除标记；
 * - 下次冷启动若检测到脏标记，自动降级至更安全的播放配置，落盘 PLAYBACK_GUARD 异常记录并引导用户扫码一键发日志。
 */
object TvPlayerCrashGuard {
    private const val PREFS_NAME = "anibox_tv_player_crash_guard_v1"
    private const val KEY_ACTIVE = "playback_active"
    private const val KEY_ENTER_TS = "enter_ts"
    private const val KEY_ENGINE = "engine"
    private const val KEY_SHADER = "shader"
    private const val KEY_HWDEC = "hwdec"
    private const val KEY_TITLE = "title"

    fun markPlaybackEntered(
        context: Context,
        engineMode: PlaybackEngineMode,
        shader: ShaderPreset,
        hwdecMode: String,
        title: String,
    ) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ACTIVE, true)
            .putLong(KEY_ENTER_TS, System.currentTimeMillis())
            .putString(KEY_ENGINE, engineMode.key)
            .putString(KEY_SHADER, shader.key)
            .putString(KEY_HWDEC, hwdecMode)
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
        prefStore: TvPrefStore,
    ): TvPlaybackCrashRecovery? {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return null

        val lastEngine = prefs.getString(KEY_ENGINE, PlaybackEngineMode.AUTO.key).orEmpty()
        val lastShader = prefs.getString(KEY_SHADER, ShaderPreset.OFF.key).orEmpty()
        val lastHwdec = prefs.getString(KEY_HWDEC, "mediacodec-copy").orEmpty()
        val lastTitle = prefs.getString(KEY_TITLE, "").orEmpty()
        val enterTs = prefs.getLong(KEY_ENTER_TS, 0L)

        prefs.edit().putBoolean(KEY_ACTIVE, false).commit()

        val current = prefStore.playerPrefs.value
        val (recovered, actionDesc) = when {
            current.defaultShader != ShaderPreset.OFF || current.autoAnimeShader -> {
                current.copy(
                    defaultShader = ShaderPreset.OFF,
                    autoAnimeShader = false,
                ) to "已自动关闭 Anime4K 超分与番剧自动超分"
            }
            current.hwdecMode != "no" -> {
                current.copy(hwdecMode = "no") to "已自动切换为 libmpv 纯软件解码兜底模式"
            }
            else -> current to "已保留当前安全播放配置"
        }

        if (recovered != current) {
            prefStore.updatePlayerPrefs { recovered }
        }

        val reason = "上次播放中途异常闪退（内核=$lastEngine，着色器=$lastShader，解码=$lastHwdec），$actionDesc"
        val detail = buildString {
            appendLine("Title: ${lastTitle.ifBlank { "未知片源" }}")
            appendLine("EnteredAt: $enterTs")
            appendLine("Engine: $lastEngine  Shader: $lastShader  Hwdec: $lastHwdec")
            appendLine("Action: $actionDesc")
            appendLine("RecentTrace:")
            append(MobilePlayTracer.dump())
        }
        TvCrashHistoryStore.recordCustomIncident(
            context = appCtx,
            kind = TvCrashKind.PLAYBACK_GUARD,
            reason = reason,
            detail = detail,
        )

        return TvPlaybackCrashRecovery(
            title = "已启用播放安全保护",
            message = "检测到上次播放《${lastTitle.ifBlank { "未知片源" }}》中途发生异常闪退，$actionDesc。你可以使用 AniBox 手机端扫码一键上报日志协助排查。",
            errorSummary = reason,
            updatedPrefs = recovered,
        )
    }
}
