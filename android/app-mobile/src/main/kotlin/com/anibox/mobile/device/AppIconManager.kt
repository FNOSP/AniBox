package com.anibox.mobile.device

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * 动态桌面应用图标变体：通过 activity-alias 切换，主 MainActivity 始终保持启用以防 DeepLink 失效。
 */
enum class AppIconVariant(
    val key: String,
    val displayName: String,
    val aliasSuffix: String,
) {
    DEFAULT("default", "薄荷经典", "com.anibox.mobile.LauncherDefault"),
    DARK("dark", "液态暗夜", "com.anibox.mobile.LauncherDark"),
    LIGHT("light", "樱花琉璃", "com.anibox.mobile.LauncherLight"),
    MONOCHROME("monochrome", "钛金工业", "com.anibox.mobile.LauncherMonochrome");

    companion object {
        fun fromKey(key: String?): AppIconVariant =
            entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

object AppIconManager {
    private const val PREFS_NAME = "anibox_app_icon_prefs"
    private const val KEY_VARIANT = "icon_variant"

    @Volatile
    private var switching = false

    fun currentVariant(context: Context): AppIconVariant {
        val pm = context.packageManager
        val pkg = context.packageName
        for (variant in AppIconVariant.entries) {
            if (isAliasActive(pm, pkg, variant)) return variant
        }
        val saved = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_VARIANT, null)
        return AppIconVariant.fromKey(saved)
    }

    /**
     * 原子切换桌面图标：
     * 1) 先启用目标 alias，再禁用其余 alias，避免瞬间无启动入口；
     * 2) 校验结果：必须且仅有一个 alias 生效，否则按快照回滚并保底恢复默认图标。
     */
    fun switchVariant(context: Context, target: AppIconVariant): Result<AppIconVariant> {
        if (switching) return Result.failure(IllegalStateException("正在切换桌面图标，请稍候"))
        switching = true
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val pkg = appCtx.packageName
        val previousStates = AppIconVariant.entries.associateWith { variant ->
            pm.getComponentEnabledSetting(ComponentName(pkg, variant.aliasSuffix))
        }
        return try {
            // 先启用目标，再关闭其它
            pm.setComponentEnabledSetting(
                ComponentName(pkg, target.aliasSuffix),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            for (variant in AppIconVariant.entries) {
                if (variant != target) {
                    pm.setComponentEnabledSetting(
                        ComponentName(pkg, variant.aliasSuffix),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP,
                    )
                }
            }
            val activeCount = AppIconVariant.entries.count { isAliasActive(pm, pkg, it) }
            if (activeCount != 1 || !isAliasActive(pm, pkg, target)) {
                throw IllegalStateException("系统桌面未确认图标切换")
            }
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_VARIANT, target.key)
                .apply()
            Result.success(target)
        } catch (err: Throwable) {
            // 回滚到切换前状态
            runCatching {
                for ((variant, state) in previousStates) {
                    if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                        (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && variant == AppIconVariant.DEFAULT)
                    ) {
                        pm.setComponentEnabledSetting(
                            ComponentName(pkg, variant.aliasSuffix),
                            state,
                            PackageManager.DONT_KILL_APP,
                        )
                    }
                }
                for ((variant, state) in previousStates) {
                    pm.setComponentEnabledSetting(
                        ComponentName(pkg, variant.aliasSuffix),
                        state,
                        PackageManager.DONT_KILL_APP,
                    )
                }
            }.onFailure {
                runCatching {
                    pm.setComponentEnabledSetting(
                        ComponentName(pkg, AppIconVariant.DEFAULT.aliasSuffix),
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP,
                    )
                }
            }
            Result.failure(err)
        } finally {
            switching = false
        }
    }

    private fun isAliasActive(pm: PackageManager, pkg: String, variant: AppIconVariant): Boolean {
        val state = pm.getComponentEnabledSetting(ComponentName(pkg, variant.aliasSuffix))
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && variant == AppIconVariant.DEFAULT)
    }
}
