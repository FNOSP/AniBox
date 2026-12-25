package com.anibox.mobile.ui.iptv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.anibox.core.network.SharedHttpClient
import com.anibox.mobile.app.ImageMemoryCacheRegistry
import com.anibox.mobile.app.TrimmableImageCache
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 独立于飞牛会话的轻量 IPTV 台标图片缓存与加载器：
 * - 12MB 内存 LRU + 应用 cacheDir/iptv-logos 磁盘缓存，滑动 800+ 台零卡顿；
 * - 即使未登录飞牛账号、仅配对 NAS 增强服务也能顺畅显示局域网/公网台标；
 * - 不携带 Referer，兼容国内常见台标图床防盗链策略。
 */
private object IptvLogoCache : TrimmableImageCache {
    private const val MAX_MEM_BYTES = 12 * 1024 * 1024
    private const val DISK_DIR_NAME = "iptv-logos"

    private val mem = object : LruCache<String, Bitmap>(MAX_MEM_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    init {
        ImageMemoryCacheRegistry.register(this)
    }

    override fun trimHalf() {
        mem.trimToSize(MAX_MEM_BYTES / 2)
    }

    override fun clearAll() {
        mem.evictAll()
    }

    private val failedUrls = object : LruCache<String, Long>(256) {}
    private const val RETRY_FAILED_AFTER_MS = 10 * 60 * 1000L

    private val httpClient: OkHttpClient by lazy {
        SharedHttpClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun peek(url: String): Bitmap? = mem.get(url)

    suspend fun load(context: Context, url: String, maxEdgePx: Int = 220): Bitmap? {
        if (url.isBlank()) return null
        mem.get(url)?.let { return it }
        val lastFail = failedUrls.get(url)
        if (lastFail != null && (System.currentTimeMillis() - lastFail) < RETRY_FAILED_AFTER_MS) {
            return null
        }

        return withContext(Dispatchers.IO) {
            val cacheDir = File(context.applicationContext.cacheDir, DISK_DIR_NAME).apply {
                if (!exists()) mkdirs()
            }
            val diskFile = File(cacheDir, sha1Hex(url) + ".img")
            val bytes = if (diskFile.isFile && diskFile.length() in 32..(2 * 1024 * 1024)) {
                runCatching { diskFile.readBytes() }.getOrNull()
            } else {
                null
            } ?: fetchRemote(url)?.also { downloaded ->
                runCatching { diskFile.writeBytes(downloaded) }
            }

            if (bytes == null) {
                failedUrls.put(url, System.currentTimeMillis())
                return@withContext null
            }

            val bmp = decodeBounded(bytes, maxEdgePx)
            if (bmp != null) {
                mem.put(url, bmp)
                failedUrls.remove(url)
            } else {
                runCatching { diskFile.delete() }
                failedUrls.put(url, System.currentTimeMillis())
            }
            bmp
        }
    }

    private fun fetchRemote(url: String): ByteArray? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "AniBox/1.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body ?: return null
                val data = body.bytes()
                if (data.size in 32..(2 * 1024 * 1024)) data else null
            }
        }.getOrNull()
    }

    private fun decodeBounded(bytes: ByteArray, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (maxOf(w, h) / (sample * 2) >= maxEdge) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }

    private fun sha1Hex(s: String): String {
        val md = MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
        return md.joinToString("") { "%02x".format(it) }
    }
}

/**
 * IPTV 频道台标舞台：
 * - 深浅主题均提供柔光中性衬底（避免透明白台标在浅色背景消失，也避免深色台标在暗夜背景糊成一团）；
 * - 无台标或图床失效时自动优雅退化为带分组光晕的 LiveTv / Radio 动态图标。
 */
@Composable
fun IptvLogoStage(
    logoUrl: String,
    groupName: String,
    isRadio: Boolean,
    modifier: Modifier = Modifier,
    logoPadding: Dp = 10.dp,
    fallbackIconSize: Dp = 26.dp,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val accent = remember(groupName, isRadio) { IptvGroupAccent.colorFor(groupName, isRadio) }

    val initialHit = remember(logoUrl) { if (logoUrl.isNotBlank()) IptvLogoCache.peek(logoUrl) else null }
    var bitmap by remember(logoUrl) { mutableStateOf(initialHit) }

    LaunchedEffect(logoUrl) {
        if (logoUrl.isNotBlank() && bitmap == null) {
            bitmap = IptvLogoCache.load(context, logoUrl)
        }
    }

    val imgBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    val fadeAlphaState = animateFloatAsState(
        targetValue = if (imgBitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = if (initialHit != null) 0 else 180),
        label = "iptv_logo_fade",
    )

    // 浅色采用近纯白通透柔光底（令白底矩形台标自然融边），深色采用轻云雾底（深浅色 PNG 皆清晰）
    val stageBg = if (palette.isDark) {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.14f),
                accent.copy(alpha = 0.10f),
            ),
        )
    } else {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.88f),
                accent.copy(alpha = 0.05f),
            ),
        )
    }

    Box(
        modifier = modifier.background(stageBg),
        contentAlignment = Alignment.Center,
    ) {
        if (imgBitmap != null) {
            Image(
                bitmap = imgBitmap,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(logoPadding)
                    .clip(RoundedCornerShape(8.dp))
                    .graphicsLayer { alpha = fadeAlphaState.value },
            )
        } else {
            AniBoxAnimatedIcon(
                imageVector = if (isRadio) Icons.Rounded.Radio else Icons.Rounded.LiveTv,
                contentDescription = null,
                tint = accent.copy(alpha = if (palette.isDark) 0.90f else 0.82f),
                modifier = Modifier.size(fallbackIconSize),
            )
        }
    }
}
