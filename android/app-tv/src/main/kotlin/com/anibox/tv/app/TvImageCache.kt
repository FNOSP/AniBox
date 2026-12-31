package com.anibox.tv.app

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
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

    // 放映厅底层 160×90 预模糊氛围图缓存（最多 20 张，每张仅 ~57KB，0% 实时 blur GPU 抖动）
    private val blurHeroCache = object : LruCache<String, Bitmap>(20) {}

    private val logoMem = ConcurrentHashMap<String, String>()
    @Volatile
    private var logoHydrated = false

    private val backdropMem = ConcurrentHashMap<String, String>()
    @Volatile
    private var backdropHydrated = false

    private const val LOGO_PREFS = "anibox_tv_logo_cache_v1"
    private const val BACKDROP_PREFS = "anibox_tv_backdrop_cache_v1"

    fun initForDevice(context: Context) {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        val totalBytes = runCatching {
            am?.getMemoryInfo(info)
            info.totalMem
        }.getOrDefault(4L * 1024L * 1024L * 1024L)
        val totalGb = totalBytes / (1024f * 1024f * 1024f)
        val target = when {
            totalGb <= 1.5f -> 10 * 1024 * 1024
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
        blurHeroCache.evictAll()
    }

    /** 同步读取已预计算的 160×90 柔糊氛围底图。 */
    fun peekBlurredHero(session: FnSession?, path: String?): Bitmap? {
        val k = cacheKey(session, path, 1600) ?: return null
        return blurHeroCache.get(k)
    }

    /**
     * 对照桌面端 `heroBlurCache.ts`（160×90 预模糊小图 + center 22% 裁切 + saturate 1.22 / brightness 0.76）：
     * 在后台一次性软模糊成 160×90 极小位图，上屏交由 GPU 双线性硬件放大，
     * 兼容 Android 7.1+ 全系电视盒子，零实时 RenderEffect / 离屏频闪。
     */
    suspend fun loadBlurredHero(
        repository: FnMediaRepository?,
        session: FnSession?,
        path: String?,
    ): Bitmap? {
        if (repository == null || path.isNullOrBlank()) return null
        val key = cacheKey(session, path, 1600) ?: return null
        blurHeroCache.get(key)?.let { return it }
        val source = bitmapCache.get(key)
            ?: loadBitmap(repository, session, path, width = 360)
            ?: return null
        val blurred = withContext(Dispatchers.Default) {
            createPreblurredHeroBitmap(source)
        } ?: return null
        blurHeroCache.put(key, blurred)
        return blurred
    }

    private fun createPreblurredHeroBitmap(src: Bitmap): Bitmap? = runCatching {
        val outW = 160
        val outH = 90
        val sw = src.width.coerceAtLeast(1)
        val sh = src.height.coerceAtLeast(1)
        val imgAspect = sw.toFloat() / sh.toFloat()
        val boxAspect = outW.toFloat() / outH.toFloat()
        val cropW: Int
        val cropH: Int
        val cropX: Int
        val cropY: Int
        if (imgAspect > boxAspect) {
            cropH = sh
            cropW = (sh * boxAspect).toInt().coerceIn(1, sw)
            cropX = ((sw - cropW) * 0.5f).toInt()
            cropY = 0
        } else {
            cropW = sw
            cropH = (sw / boxAspect).toInt().coerceIn(1, sh)
            cropX = 0
            cropY = ((sh - cropH) * 0.22f).toInt().coerceIn(0, (sh - cropH).coerceAtLeast(0))
        }
        val scaled = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(scaled)
        val sat = ColorMatrix().apply { setSaturation(1.22f) }
        val bright = ColorMatrix(
            floatArrayOf(
                0.76f, 0f, 0f, 0f, 0f,
                0f, 0.76f, 0f, 0f, 0f,
                0f, 0f, 0.76f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        sat.postConcat(bright)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(sat)
        }
        canvas.drawBitmap(src, Rect(cropX, cropY, cropX + cropW, cropY + cropH), Rect(0, 0, outW, outH), paint)
        fastBoxBlurInPlace(scaled, radius = 6, passes = 3)
        scaled
    }.getOrNull()

    /** 三遍可分离均值滤波（等效高斯柔糊，160×90 耗时 < 2ms，边缘钳位零黑边）。 */
    private fun fastBoxBlurInPlace(bmp: Bitmap, radius: Int, passes: Int) {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        val temp = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val div = radius * 2 + 1
        repeat(passes) {
            // 横向 pass
            for (y in 0 until h) {
                val row = y * w
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -radius..radius) {
                    val p = pixels[row + i.coerceIn(0, w - 1)]
                    rSum += (p shr 16) and 0xFF
                    gSum += (p shr 8) and 0xFF
                    bSum += p and 0xFF
                }
                for (x in 0 until w) {
                    temp[row + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val oldP = pixels[row + (x - radius).coerceIn(0, w - 1)]
                    val newP = pixels[row + (x + radius + 1).coerceIn(0, w - 1)]
                    rSum += ((newP shr 16) and 0xFF) - ((oldP shr 16) and 0xFF)
                    gSum += ((newP shr 8) and 0xFF) - ((oldP shr 8) and 0xFF)
                    bSum += (newP and 0xFF) - (oldP and 0xFF)
                }
            }
            // 纵向 pass
            for (x in 0 until w) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -radius..radius) {
                    val p = temp[i.coerceIn(0, h - 1) * w + x]
                    rSum += (p shr 16) and 0xFF
                    gSum += (p shr 8) and 0xFF
                    bSum += p and 0xFF
                }
                for (y in 0 until h) {
                    pixels[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val oldP = temp[(y - radius).coerceIn(0, h - 1) * w + x]
                    val newP = temp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                    rSum += ((newP shr 16) and 0xFF) - ((oldP shr 16) and 0xFF)
                    gSum += ((newP shr 8) and 0xFF) - ((oldP shr 8) and 0xFF)
                    bSum += (newP and 0xFF) - (oldP and 0xFF)
                }
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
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

    /** 读取已持久化的 TMDB 16:9 横版高清剧照 URL，保证冷启动首帧零等待直出横版封面。 */
    fun getCachedBackdrop(
        context: Context,
        guid: String? = null,
        title: String? = null,
        isMovie: Boolean = false,
        year: String = "",
    ): String? {
        ensureBackdropHydrated(context)
        if (!guid.isNullOrBlank()) backdropMem["g:$guid"]?.let { return it }
        if (!title.isNullOrBlank()) {
            backdropMem[logoTitleKey(title, isMovie, year)]?.let { return it }
            if (year.isNotBlank()) backdropMem[logoTitleKey(title, isMovie, "")]?.let { return it }
        }
        return null
    }

    fun putCachedBackdrop(
        context: Context,
        backdropUrl: String?,
        guid: String? = null,
        title: String? = null,
        isMovie: Boolean = false,
        year: String = "",
    ) {
        if (backdropUrl.isNullOrBlank()) return
        ensureBackdropHydrated(context)
        val editor = context.applicationContext.getSharedPreferences(BACKDROP_PREFS, Context.MODE_PRIVATE).edit()
        var dirty = false
        if (!guid.isNullOrBlank() && backdropMem["g:$guid"] != backdropUrl) {
            backdropMem["g:$guid"] = backdropUrl
            editor.putString("g:$guid", backdropUrl)
            dirty = true
        }
        if (!title.isNullOrBlank()) {
            val k = logoTitleKey(title, isMovie, year)
            if (backdropMem[k] != backdropUrl) {
                backdropMem[k] = backdropUrl
                editor.putString(k, backdropUrl)
                dirty = true
            }
        }
        if (dirty) editor.apply()
    }

    private fun ensureBackdropHydrated(context: Context) {
        if (backdropHydrated) return
        synchronized(this) {
            if (backdropHydrated) return
            val prefs = context.applicationContext.getSharedPreferences(BACKDROP_PREFS, Context.MODE_PRIVATE)
            prefs.all.forEach { (k, v) ->
                if (v is String && v.isNotBlank()) backdropMem[k] = v
            }
            backdropHydrated = true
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
