package com.anibox.mobile.ui.profile

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RatingDisplayConfig(
    val showOnHomeBanner: Boolean = true,
    val enabledSources: Set<String> = ALL_RATING_SOURCES.toSet(),
) {
    fun summaryText(): String {
        if (enabledSources.isEmpty()) return "已关闭"
        return "${enabledSources.size} / ${ALL_RATING_SOURCES.size} 项"
    }
}

val ALL_RATING_SOURCES: List<String> = listOf(
    "tmdb",
    "imdb",
    "tomatoes",
    "letterboxd",
    "trakt",
)

/**
 * 多平台评分显示偏好持久化 + 进程级实时 StateFlow：
 * 修改设置后，首页横幅海报与详情页立即同步刷新，无需重启。
 */
object RatingDisplayPrefStore {
    private const val PREFS_NAME = "anibox_rating_display_prefs"
    private const val KEY_HOME_BANNER = "show_on_home_banner"
    private const val KEY_ENABLED_SOURCES = "enabled_sources"

    @Volatile
    private var initialized = false
    private val _state = MutableStateFlow(RatingDisplayConfig())

    fun observe(context: Context): StateFlow<RatingDisplayConfig> {
        ensureLoaded(context)
        return _state.asStateFlow()
    }

    fun current(context: Context): RatingDisplayConfig {
        ensureLoaded(context)
        return _state.value
    }

    fun update(context: Context, transform: (RatingDisplayConfig) -> RatingDisplayConfig) {
        ensureLoaded(context)
        val next = transform(_state.value)
        _state.value = next
        saveToDisk(context, next)
    }

    private fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val showHome = prefs.getBoolean(KEY_HOME_BANNER, true)
            val rawSources = prefs.getString(KEY_ENABLED_SOURCES, null)
            val enabled = if (rawSources == null) {
                ALL_RATING_SOURCES.toSet()
            } else {
                rawSources
                    .split(',')
                    .map { it.trim() }
                    .filter { it in ALL_RATING_SOURCES }
                    .toSet()
            }
            _state.value = RatingDisplayConfig(
                showOnHomeBanner = showHome,
                enabledSources = enabled,
            )
            initialized = true
        }
    }

    private fun saveToDisk(context: Context, config: RatingDisplayConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ordered = ALL_RATING_SOURCES.filter { it in config.enabledSources }.joinToString(",")
        prefs.edit()
            .putBoolean(KEY_HOME_BANNER, config.showOnHomeBanner)
            .putString(KEY_ENABLED_SOURCES, ordered)
            .apply()
    }
}
