package com.anibox.mobile.security

import android.content.Context
import android.net.Uri
import org.json.JSONObject

data class CfClearanceEntry(
    val host: String,
    val cookieHeader: String,
    val userAgent: String,
    val savedAtMs: Long,
)

/**
 * 本地 Cloudflare 通行凭证（cf_clearance Cookie + User-Agent）缓存：
 * 供在线规则源与 OkHttp 请求直接复用，避免重复触发验证。
 */
object CfCookieStore {
    private const val PREFS_NAME = "anibox_cf_clearance_store"
    private const val MAX_AGE_MS = 24 * 60 * 60 * 1000L

    fun save(context: Context, urlOrHost: String, cookieHeader: String, userAgent: String) {
        val host = extractHost(urlOrHost) ?: return
        if (cookieHeader.isBlank()) return
        val json = JSONObject().apply {
            put("cookie", cookieHeader)
            put("ua", userAgent)
            put("ts", System.currentTimeMillis())
        }.toString()
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(host, json)
            .apply()
    }

    fun load(context: Context, urlOrHost: String): CfClearanceEntry? {
        val host = extractHost(urlOrHost) ?: return null
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(host, null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val ts = obj.optLong("ts", 0L)
            if (ts <= 0L || System.currentTimeMillis() - ts > MAX_AGE_MS) {
                prefs.edit().remove(host).apply()
                return null
            }
            val cookie = obj.optString("cookie", "")
            val ua = obj.optString("ua", "")
            if (cookie.isBlank()) null else CfClearanceEntry(host, cookie, ua, ts)
        }.getOrNull()
    }

    fun clear(context: Context, urlOrHost: String? = null) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (urlOrHost == null) {
            prefs.edit().clear().apply()
        } else {
            val host = extractHost(urlOrHost) ?: return
            prefs.edit().remove(host).apply()
        }
    }

    private fun extractHost(urlOrHost: String): String? {
        val trimmed = urlOrHost.trim()
        if (trimmed.isBlank()) return null
        val host = if (trimmed.contains("://")) {
            runCatching { Uri.parse(trimmed).host }.getOrNull()
        } else {
            trimmed.substringBefore('/').substringBefore(':')
        }
        return host?.lowercase()?.takeIf { it.isNotBlank() }
    }
}
