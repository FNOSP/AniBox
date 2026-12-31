package com.anibox.core.network

import java.util.concurrent.ConcurrentHashMap

/**
 * 自建 / NAS 弹幕源短时熔断护栏（纯领域模块）：
 * - 当某个非官方弹幕源返回 HTTP 5xx（如 502 Bad Gateway）、连接超时或不可达时，
 *   将其标记为短时冷却（默认 60 秒），后续自动匹配直接跳过，避免每切一集都白撞多次超时；
 * - 官方 `api.dandanplay.net` 永不进入熔断；
 * - 用户手动搜索或点击「自动重匹配」时可传 `bypassCircuitBreaker = true` 强制重试，
 *   一旦成功响应立即恢复健康态。
 */
object DanmakuSourceHealthGuard {
    const val DEFAULT_COOLDOWN_MS: Long = 60_000L

    private data class FailureEntry(
        val failedAtMs: Long,
        val reason: String,
    )

    private val failures = ConcurrentHashMap<String, FailureEntry>()

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    fun normalizeKey(baseUrl: String): String =
        baseUrl.trim().trimEnd('/').lowercase()

    fun isOfficialDandanplay(baseUrl: String): Boolean =
        baseUrl.contains("api.dandanplay.net", ignoreCase = true)

    fun isInCooldown(
        baseUrl: String,
        cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    ): Boolean {
        val key = normalizeKey(baseUrl)
        if (key.isEmpty() || isOfficialDandanplay(key)) return false
        val entry = failures[key] ?: return false
        val elapsed = clockMs() - entry.failedAtMs
        if (elapsed >= cooldownMs || elapsed < 0L) {
            failures.remove(key, entry)
            return false
        }
        return true
    }

    fun markUnhealthy(baseUrl: String, reason: String) {
        val key = normalizeKey(baseUrl)
        if (key.isEmpty() || isOfficialDandanplay(key)) return
        failures[key] = FailureEntry(failedAtMs = clockMs(), reason = reason)
    }

    fun markHealthy(baseUrl: String) {
        val key = normalizeKey(baseUrl)
        if (key.isEmpty()) return
        failures.remove(key)
    }

    fun lastFailureReason(baseUrl: String): String? =
        failures[normalizeKey(baseUrl)]?.reason

    fun resetForTest() {
        failures.clear()
        clockMs = { System.currentTimeMillis() }
    }
}
