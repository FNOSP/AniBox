package com.anibox.core.network

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * 发现页 7 天磁盘持久化缓存（对齐桌面端 discoverCache.ts / disk_cache.rs）：
 * - 7 天内冷启动或切页直接本地秒出，不再全量重新拉取；
 * - 仅在超过 7 天或用户点击手动刷新按钮时回源更新。
 */
class DiscoverDiskCache(
    cacheRoot: File,
    val ttlMs: Long = SEVEN_DAYS_MS,
) {
    val dir = File(cacheRoot, "discover_cache_7d").apply { mkdirs() }
    val json = Json { ignoreUnknownKeys = true }

    inline fun <reified T> read(key: String, ignoreTtl: Boolean = false): T? {
        val file = fileForKey(key)
        if (!file.isFile) return null
        if (!ignoreTtl && (System.currentTimeMillis() - file.lastModified()) > ttlMs) {
            return null
        }
        return runCatching {
            json.decodeFromString<T>(file.readText())
        }.getOrNull()
    }

    inline fun <reified T> write(key: String, value: T) {
        runCatching {
            val file = fileForKey(key)
            file.writeText(json.encodeToString(value))
        }
    }

    fun fileForKey(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(32)
        return File(dir, "$digest.json")
    }

    companion object {
        const val SEVEN_DAYS_MS = 7L * 24L * 3600L * 1000L
    }
}
