package com.anibox.mobile.app

import java.util.concurrent.CopyOnWriteArrayList

/**
 * 统一图片内存缓存注册表：
 * 让各图片加载器（飞牛海报 / 短剧封面 / IPTV 台标等）统一响应系统的 `onTrimMemory` 与设置页手动清缓存，
 * 避免单个模块孤立持有大块 Bitmap LruCache 在低内存时无法回收。
 */
interface TrimmableImageCache {
    fun trimHalf()
    fun clearAll()
}

object ImageMemoryCacheRegistry {
    private val caches = CopyOnWriteArrayList<TrimmableImageCache>()

    fun register(cache: TrimmableImageCache) {
        if (!caches.contains(cache)) {
            caches.add(cache)
        }
    }

    fun trimHalfAll() {
        caches.forEach { runCatching { it.trimHalf() } }
    }

    fun clearAll() {
        caches.forEach { runCatching { it.clearAll() } }
    }
}
