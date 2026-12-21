package com.anibox.mobile.ui.theme

import android.content.Context

enum class ThemeMode(val key: String, val displayName: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: DARK
    }
}

class ThemePreferenceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("anibox_theme_prefs", Context.MODE_PRIVATE)

    fun loadThemeMode(): ThemeMode {
        val raw = prefs.getString(KEY_THEME_MODE, null)
        if (raw != null) return ThemeMode.fromKey(raw)
        return if (prefs.getBoolean(KEY_DARK_THEME, true)) ThemeMode.DARK else ThemeMode.LIGHT
    }

    fun saveThemeMode(mode: ThemeMode) {
        prefs.edit()
            .putString(KEY_THEME_MODE, mode.key)
            .putBoolean(KEY_DARK_THEME, mode == ThemeMode.DARK)
            .apply()
    }

    fun loadDarkTheme(): Boolean = loadThemeMode() == ThemeMode.DARK

    fun saveDarkTheme(isDark: Boolean) {
        saveThemeMode(if (isDark) ThemeMode.DARK else ThemeMode.LIGHT)
    }

    private companion object {
        const val KEY_DARK_THEME = "is_dark_theme"
        const val KEY_THEME_MODE = "theme_mode"
    }
}
