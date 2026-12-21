package com.anibox.mobile.ui.profile

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

enum class SubtitlePreferredLanguage(val code: String, val displayName: String) {
    ZH_CN_EN("zh-cn,en", "简中 / 英文"),
    ZH_CN("zh-cn", "简体中文"),
    ZH_TW("zh-tw", "繁体中文"),
    EN("en", "英文"),
    JA("ja", "日文"),
    KO("ko", "韩文"),
    ALL("", "全部语言");

    companion object {
        fun fromCode(code: String?): SubtitlePreferredLanguage =
            entries.firstOrNull { it.code == code } ?: ZH_CN_EN
    }
}

data class SubtitleApiConfig(
    val preferredLanguage: SubtitlePreferredLanguage = SubtitlePreferredLanguage.ZH_CN_EN,
    val openSubtitlesEnabled: Boolean = false,
    val openSubtitlesApiKey: String = "",
    val subdlEnabled: Boolean = false,
    val subdlApiKey: String = "",
) {
    fun summaryText(): String {
        val active = buildList {
            if (openSubtitlesEnabled && openSubtitlesApiKey.isNotBlank()) add("OpenSubtitles")
            if (subdlEnabled && subdlApiKey.isNotBlank()) add("SubDL")
        }
        return if (active.isEmpty()) "未配置" else active.joinToString(" / ")
    }
}

/**
 * 在线字幕 / 字幕 API 配置持久化与连通性实测工具（支持 OpenSubtitles 与 SubDL）。
 * 密钥仅保存在当前设备本地 SharedPreferences，不上传、不随备份码导出。
 */
class SubtitleApiStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): SubtitleApiConfig {
        val osKey = prefs.getString("os_api_key", "").orEmpty().trim()
        val subdlKey = prefs.getString("subdl_api_key", "").orEmpty().trim()
        return SubtitleApiConfig(
            preferredLanguage = SubtitlePreferredLanguage.fromCode(
                prefs.getString("preferred_lang", SubtitlePreferredLanguage.ZH_CN_EN.code)
            ),
            openSubtitlesEnabled = osKey.isNotEmpty() && prefs.getBoolean("os_enabled", true),
            openSubtitlesApiKey = osKey,
            subdlEnabled = subdlKey.isNotEmpty() && prefs.getBoolean("subdl_enabled", true),
            subdlApiKey = subdlKey,
        )
    }

    fun save(config: SubtitleApiConfig) {
        val osKey = config.openSubtitlesApiKey.trim()
        val subdlKey = config.subdlApiKey.trim()
        prefs.edit()
            .putString("preferred_lang", config.preferredLanguage.code)
            .putBoolean("os_enabled", osKey.isNotEmpty() && config.openSubtitlesEnabled)
            .putString("os_api_key", osKey)
            .putBoolean("subdl_enabled", subdlKey.isNotEmpty() && config.subdlEnabled)
            .putString("subdl_api_key", subdlKey)
            .apply()
    }

    suspend fun testOpenSubtitles(apiKey: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val key = apiKey.trim()
            require(key.isNotEmpty()) { "请先填写 OpenSubtitles API Key" }
            val conn = (URL("https://api.opensubtitles.com/api/v1/infos/formats").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Api-Key", key)
                setRequestProperty("User-Agent", "AniBox/1.0")
            }
            try {
                val code = conn.responseCode
                when (code) {
                    in 200..299 -> "OpenSubtitles 连接成功"
                    401, 403 -> error("OpenSubtitles API Key 无效或无权限")
                    402 -> error("OpenSubtitles 套餐配额不足（HTTP 402）")
                    429 -> error("OpenSubtitles 请求次数已达上限")
                    else -> error("OpenSubtitles 连接失败（HTTP $code）")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun testSubdl(apiKey: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val key = apiKey.trim()
            require(key.isNotEmpty()) { "请先填写 SubDL API Key" }
            val encodedKey = URLEncoder.encode(key, "UTF-8")
            val url = "https://api.subdl.com/api/v1/subtitles?api_key=$encodedKey&film_name=Inception&languages=ZH"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "AniBox/1.0")
            }
            try {
                val code = conn.responseCode
                val body = runCatching {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
                when (code) {
                    in 200..299 -> {
                        val json = runCatching { JSONObject(body) }.getOrNull()
                        if (json != null && json.has("status") && !json.optBoolean("status", true)) {
                            val err = json.optString("error", "").ifBlank { "API Key 无效" }
                            error("SubDL 校验失败：$err")
                        }
                        "SubDL 连接成功"
                    }
                    401, 403 -> error("SubDL API Key 无效或无权限")
                    429 -> error("SubDL 请求次数已达上限")
                    else -> error("SubDL 连接失败（HTTP $code）")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    private companion object {
        const val PREFS_NAME = "anibox_subtitle_api_v1"
    }
}
