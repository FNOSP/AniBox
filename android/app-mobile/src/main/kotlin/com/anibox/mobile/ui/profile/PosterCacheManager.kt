package com.anibox.mobile.ui.profile

import android.content.Context
import com.anibox.mobile.app.ImageMemoryCacheRegistry
import com.anibox.mobile.ui.components.FnImageMemoryCache
import java.io.File

/**
 * 海报与台标缓存精准统计与清理工具：
 * 统一作用于海报与台标磁盘目录（img_disk_7d、img_http_cache、iptv-logos）与全部注册内存 LRU 缓存，
 * 不误删诊断日志包（diagnostics/）与安装包缓存（updates/）。
 */
object PosterCacheManager {
    private val POSTER_CACHE_DIRS = listOf("img_disk_7d", "img_http_cache", "iptv-logos")

    fun computePosterCacheBytes(context: Context): Long {
        val base = context.applicationContext.cacheDir ?: return 0L
        return POSTER_CACHE_DIRS.sumOf { name ->
            computeDirSizeBytes(File(base, name))
        }
    }

    fun clearPosterCache(context: Context): Long {
        FnImageMemoryCache.clear()
        ImageMemoryCacheRegistry.clearAll()
        val base = context.applicationContext.cacheDir ?: return 0L
        val before = computePosterCacheBytes(context)
        POSTER_CACHE_DIRS.forEach { name ->
            val dir = File(base, name)
            if (dir.exists()) {
                dir.listFiles()?.forEach { child ->
                    runCatching { child.deleteRecursively() }
                }
            }
        }
        val after = computePosterCacheBytes(context)
        return (before - after).coerceAtLeast(0L)
    }
}
