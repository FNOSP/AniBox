package com.anibox.tv.app

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * TV 端按设备物理内存分级控制的图像 LRU 缓存与采样解码器：
 * - 2GB 低内存电视盒限制在 16MB，4GB+ 盒子 28MB，防止 4K 剧照与海报墙触发 LMK；
 * - 透明 Logo URL 额外维护轻量内存+磁盘索引，确保首页/详情页首帧即出 Logo。
 */
object TvImageCache {
    @Volatile
    private var maxBytes: Int = 24 * 1024 * 1024

    @Volatile
    private var liteMode: Boolean = false

    @Volatile
    private var bitmapCache: LruCache<String, Bitmap> = createCache(maxBytes)

    private val logoMem = ConcurrentHashMap<String, String>()
    @Volatile
    private var logoHydrated = false

    private const val LOGO_PREFS = "anibox_tv_logo_cache_v1"

    fun initForDevice(context: Context) {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        val totalBytes = runCatching {
            am?.getMemoryInfo(info)
            info.totalMem
        }.getOrDefault(4L * 1024L * 1024L * 1024L)
        val totalGb = totalBytes / (1024f * 1024f * 1024f)
        val target = when {
            totalGb <= 2.5f -> 16 * 1024 * 1024
            totalGb <= 4.5f -> 24 * 1024 * 1024
            else -> 36 * 1024 * 1024
        }
        if (target != maxBytes) {
            maxBytes = target
            bitmapCache = createCache(target)
        }
    }

    private fun createCache(limitBytes: Int): LruCache<String, Bitmap> {
        return object : LruCache<String, Bitmap>(limitBytes) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
        }
    }

    fun setLiteMode(enabled: Boolean) {
        if (liteMode == enabled) return
        liteMode = enabled
        val limit = if (enabled) minOf(maxBytes, 14 * 1024 * 1024) else maxBytes
        bitmapCache.trimToSize(limit)
    }

    fun cacheKey(session: FnSession?, path: String?, width: Int): String? {
        if (path.isNullOrBlank()) return null
        val effW = if (liteMode) (width * 3 / 4).coerceAtLeast(160) else width
        val isExternal = path.startsWith("http://") || path.startsWith("https://")
        return when {
            isExternal -> "$path|$effW"
            session != null -> "${session.accountCacheKey}|$path|$effW"
            else -> null
        }
    }

    fun peek(key: String?): Bitmap? = if (key != null) bitmapCache.get(key) else null

    suspend fun loadBitmap(
        repository: FnMediaRepository?,
        session: FnSession?,
        path: String?,
        width: Int = 520,
    ): Bitmap? {
        if (repository == null || path.isNullOrBlank()) return null
        val effW = if (liteMode) (width * 3 / 4).coerceAtLeast(160) else width
        val key = cacheKey(session, path, width) ?: return null
        bitmapCache.get(key)?.let { return it }
        val bytes = repository.fetchImageBytes(session, path, effW) ?: return null
        val decoded = withContext(Dispatchers.Default) {
            decodeSampled(bytes, targetWidth = effW.coerceAtLeast(96))
        }
        if (decoded != null) {
            bitmapCache.put(key, decoded)
        }
        return decoded
    }

    fun trimHalf() {
        bitmapCache.trimToSize(maxBytes / 2)
    }

    fun clearAll() {
        bitmapCache.evictAll()
    }

    fun getCachedLogo(
        context: Context,
        guid: String? = null,
        title: String? = null,
        isMovie: Boolean = false,
        year: String = "",
    ): String? {
        ensureLogoHydrated(context)
        if (!guid.isNullOrBlank()) logoMem["g:$guid"]?.let { return it }
        if (!title.isNullOrBlank()) {
            logoMem[logoTitleKey(title, isMovie, year)]?.let { return it }
            if (year.isNotBlank()) logoMem[logoTitleKey(title, isMovie, "")]?.let { return it }
        }
        return null
    }

    fun putCachedLogo(
        context: Context,
        logoUrl: String?,
        guid: String? = null,
        title: String? = null,
        isMovie: Boolean = false,
        year: String = "",
    ) {
        if (logoUrl.isNullOrBlank()) return
        ensureLogoHydrated(context)
        val editor = context.applicationContext.getSharedPreferences(LOGO_PREFS, Context.MODE_PRIVATE).edit()
        var dirty = false
        if (!guid.isNullOrBlank() && logoMem["g:$guid"] != logoUrl) {
            logoMem["g:$guid"] = logoUrl
            editor.putString("g:$guid", logoUrl)
            dirty = true
        }
        if (!title.isNullOrBlank()) {
            val k = logoTitleKey(title, isMovie, year)
            if (logoMem[k] != logoUrl) {
                logoMem[k] = logoUrl
                editor.putString(k, logoUrl)
                dirty = true
            }
        }
        if (dirty) editor.apply()
    }

    private fun ensureLogoHydrated(context: Context) {
        if (logoHydrated) return
        synchronized(this) {
            if (logoHydrated) return
            val prefs = context.applicationContext.getSharedPreferences(LOGO_PREFS, Context.MODE_PRIVATE)
            prefs.all.forEach { (k, v) ->
                if (v is String && v.isNotBlank()) logoMem[k] = v
            }
            logoHydrated = true
        }
    }

    private fun logoTitleKey(title: String, isMovie: Boolean, year: String): String =
        "t:${if (isMovie) "m" else "t"}:${year.trim()}:${title.trim().lowercase()}"

    private fun decodeSampled(bytes: ByteArray, targetWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetWidth) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }
}
