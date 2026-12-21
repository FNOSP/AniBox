package com.anibox.mobile.ui.profile

import android.content.Context
import com.anibox.mobile.ui.components.FnImageMemoryCache
import java.io.File

/**
 * 海报缓存精准统计与清理工具：
 * 仅作用于海报磁盘目录（img_disk_7d、img_http_cache）与内存 LRU 缓存（FnImageMemoryCache），
 * 不误删诊断日志包（diagnostics/）与安装包缓存（updates/）。
 */
object PosterCacheManager {
    private val POSTER_CACHE_DIRS = listOf("img_disk_7d", "img_http_cache")

    fun computePosterCacheBytes(context: Context): Long {
        val base = context.applicationContext.cacheDir ?: return 0L
        return POSTER_CACHE_DIRS.sumOf { name ->
            computeDirSizeBytes(File(base, name))
        }
    }

    fun clearPosterCache(context: Context): Long {
        FnImageMemoryCache.clear()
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
