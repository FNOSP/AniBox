package com.anibox.mobile.music.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.anibox.mobile.app.ImageMemoryCacheRegistry
import com.anibox.mobile.app.TrimmableImageCache
import kotlin.math.max
import kotlin.math.min

/**
 * 封面取色结果（对齐 YumaPlayer `PlayerPaletteExtractor` 与 `PlayerGradientBackdrop` 语义）：
 * - `vibrantColor`：播放按钮/星尘进度条/心形收藏高亮色；
 * - `darkMutedColor`：全屏播放页四段背景渐变主基调与顶部悬浮歌词胶囊底色。
 */
data class MusicCoverPalette(
    val vibrantColor: Color = DEFAULT_VIBRANT,
    val darkMutedColor: Color = DEFAULT_DARK_MUTED,
) {
    companion object {
        val DEFAULT_VIBRANT = Color(0xFFF4A8B8)
        val DEFAULT_DARK_MUTED = Color(0xFF281822)
    }
}

/**
 * 音乐封面内存 LRU 缓存（上限 24MB，响应系统内存裁剪）+ 封面调色板缓存。
 */
object MusicCoverCache : TrimmableImageCache {
    private const val MAX_BYTES = 24 * 1024 * 1024
    private val bitmapCache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val paletteCache = LruCache<String, MusicCoverPalette>(96)

    init {
        ImageMemoryCacheRegistry.register(this)
    }

    fun getBitmap(key: String): Bitmap? = bitmapCache.get(key)
    fun putBitmap(key: String, bmp: Bitmap) {
        bitmapCache.put(key, bmp)
    }

    fun getPalette(key: String): MusicCoverPalette? = paletteCache.get(key)
    fun putPalette(key: String, palette: MusicCoverPalette) {
        paletteCache.put(key, palette)
    }

    override fun trimHalf() {
        bitmapCache.trimToSize(MAX_BYTES / 2)
    }

    override fun clearAll() {
        bitmapCache.evictAll()
        paletteCache.evictAll()
    }

    fun decodeSampled(bytes: ByteArray, targetPx: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        val maxDim = max(w, h)
        while (maxDim / (sample * 2) >= targetPx.coerceAtLeast(96)) {
            sample *= 2
        }
        val decOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decOpts) }.getOrNull()
    }

    /**
     * 轻量纯 Kotlin 封面主色提取：降采样 32×32 统计色相饱和度桶，生成鲜明点缀色 + 深邃暗基调色。
     */
    fun extractPalette(key: String, bitmap: Bitmap): MusicCoverPalette {
        paletteCache.get(key)?.let { return it }
        val scaled = if (bitmap.width > 32 || bitmap.height > 32) {
            Bitmap.createScaledBitmap(bitmap, 32, 32, true)
        } else {
            bitmap
        }
        val pixels = IntArray(scaled.width * scaled.height)
        scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
        if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()

        var bestVibrant = MusicCoverPalette.DEFAULT_VIBRANT
        var bestScore = -1f
        var rSum = 0.0
        var gSum = 0.0
        var bSum = 0.0
        var cnt = 0

        val hsv = FloatArray(3)
        for (argb in pixels) {
            val a = (argb ushr 24) and 0xFF
            if (a < 180) continue
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            rSum += r
            gSum += g
            bSum += b
            cnt++
            android.graphics.Color.RGBToHSV(r, g, b, hsv)
            val sat = hsv[1]
            val valLum = hsv[2]
            if (sat >= 0.18f && valLum in 0.22f..0.96f) {
                val score = sat * 1.4f + (1f - kotlin.math.abs(valLum - 0.68f)) * 0.8f
                if (score > bestScore) {
                    bestScore = score
                    bestVibrant = Color(r, g, b)
                }
            }
        }

        val avgColor = if (cnt > 0) {
            Color(
                red = (rSum / cnt).toInt().coerceIn(0, 255),
                green = (gSum / cnt).toInt().coerceIn(0, 255),
                blue = (bSum / cnt).toInt().coerceIn(0, 255),
            )
        } else {
            MusicCoverPalette.DEFAULT_DARK_MUTED
        }

        // 确保 vibrant 在深色播放页足够通透明亮（类似 YumaPlayer 粉/暖/冷亮色）
        val boostedVibrant = if (bestScore < 0f) {
            lerp(avgColor, Color.White, 0.42f)
        } else {
            lerp(bestVibrant, Color.White, 0.26f)
        }
        val darkBase = lerp(
            lerp(avgColor, bestVibrant, 0.45f),
            Color(0xFF0E0C12),
            0.62f,
        )

        val palette = MusicCoverPalette(
            vibrantColor = boostedVibrant,
            darkMutedColor = darkBase,
        )
        paletteCache.put(key, palette)
        return palette
    }
}
