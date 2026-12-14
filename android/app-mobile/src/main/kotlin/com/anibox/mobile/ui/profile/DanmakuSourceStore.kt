package com.anibox.mobile.ui.profile

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class CustomDanmakuSource(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val baseUrl: String,
    val token: String = "",
    val enabled: Boolean = true,
)

data class DanmakuSourceSettings(
    // B 站弹幕账号
    val biliCookie: String = "",
    val biliUsername: String = "",
    val biliUid: String = "",
    val biliSearchEnabled: Boolean = true,
    // 弹弹play（默认 false 使用 AniBox 内置自带应用）
    val useCustomDandanplay: Boolean = false,
    val customDandanBaseUrl: String = "",
    val customDandanAppId: String = "",
    val customDandanAppSecret: String = "",
    // 自定义第三方/自建弹幕源列表
    val customSources: List<CustomDanmakuSource> = emptyList(),
) {
    val biliLoggedIn: Boolean get() = biliCookie.isNotBlank()
}

/**
 * 弹幕源与 B 站弹幕账号持久化存储 + 连通/登录校验工具。
 */
class DanmakuSourceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): DanmakuSourceSettings = DanmakuSourceSettings(
        biliCookie = prefs.getString("bili_cookie", "").orEmpty(),
        biliUsername = prefs.getString("bili_username", "").orEmpty(),
        biliUid = prefs.getString("bili_uid", "").orEmpty(),
        biliSearchEnabled = prefs.getBoolean("bili_search_enabled", true),
        useCustomDandanplay = prefs.getBoolean("use_custom_dandanplay", false),
        customDandanBaseUrl = prefs.getString("custom_dandan_base_url", "").orEmpty(),
        customDandanAppId = prefs.getString("custom_dandan_app_id", "").orEmpty(),
        customDandanAppSecret = prefs.getString("custom_dandan_app_secret", "").orEmpty(),
        customSources = parseCustomSources(prefs.getString("custom_sources_json", null)),
    )

    fun save(settings: DanmakuSourceSettings) {
        val arr = JSONArray()
        settings.customSources.forEach { src ->
            arr.put(
                JSONObject().apply {
                    put("id", src.id)
                    put("name", src.name)
                    put("baseUrl", src.baseUrl)
                    put("token", src.token)
                    put("enabled", src.enabled)
                }
            )
        }
        prefs.edit()
            .putString("bili_cookie", settings.biliCookie)
            .putString("bili_username", settings.biliUsername)
            .putString("bili_uid", settings.biliUid)
            .putBoolean("bili_search_enabled", settings.biliSearchEnabled)
            .putBoolean("use_custom_dandanplay", settings.useCustomDandanplay)
            .putString("custom_dandan_base_url", settings.customDandanBaseUrl)
            .putString("custom_dandan_app_id", settings.customDandanAppId)
            .putString("custom_dandan_app_secret", settings.customDandanAppSecret)
            .putString("custom_sources_json", arr.toString())
            .apply()
    }

    /** 校验 B 站 Cookie / SESSDATA 是否有效并返回 (昵称, UID) */
    suspend fun verifyBiliCookie(rawCookie: String): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = rawCookie.trim()
            if (trimmed.isEmpty()) error("请输入 B 站 Cookie 或 SESSDATA")
            val cookieHeader = if (trimmed.contains("=")) trimmed else "SESSDATA=$trimmed"
            val conn = (URL("https://api.bilibili.com/x/web-interface/nav").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 12000
                setRequestProperty("Cookie", cookieHeader)
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AniBoxMobile/0.1")
                setRequestProperty("Referer", "https://www.bilibili.com")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) error("请求 B 站接口失败（HTTP $code）")
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val root = JSONObject(body)
                val data = root.optJSONObject("data")
                val isLogin = data?.optBoolean("isLogin", false) == true
                if (!isLogin) error("Cookie 无效或已过期，请重新登录")
                val uname = data?.optString("uname").orEmpty().ifBlank { "B站用户" }
                val mid = data?.optLong("mid", 0L)?.takeIf { it > 0L }?.toString().orEmpty()
                uname to mid
            } finally {
                conn.disconnect()
            }
        }
    }

    /** 探测自定义弹幕源连通性 */
    suspend fun probeCustomSource(rawUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeBaseUrl(rawUrl)
            if (base.isEmpty()) error("请输入有效地址")
            val t0 = System.currentTimeMillis()
            val conn = (URL("$base/api/v2/search/episodes?anime=test").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 12000
                setRequestProperty("User-Agent", "AniBoxMobile/0.1")
            }
            try {
                val code = conn.responseCode
                val ms = System.currentTimeMillis() - t0
                if (code in 200..499) {
                    "连接正常（HTTP $code，${ms}ms）"
                } else {
                    error("服务异常（HTTP $code）")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun parseCustomSources(raw: String?): List<CustomDanmakuSource> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name").trim()
                    val url = o.optString("baseUrl").trim()
                    if (name.isEmpty() || url.isEmpty()) continue
                    add(
                        CustomDanmakuSource(
                            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                            name = name,
                            baseUrl = url,
                            token = o.optString("token"),
                            enabled = o.optBoolean("enabled", true),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val PREFS_NAME = "anibox_danmaku_sources"

        fun normalizeBaseUrl(raw: String): String {
            val s = raw.trim().trimEnd('/')
            if (s.isEmpty()) return ""
            return if (s.startsWith("http://") || s.startsWith("https://")) s else "https://$s"
        }
    }
}
