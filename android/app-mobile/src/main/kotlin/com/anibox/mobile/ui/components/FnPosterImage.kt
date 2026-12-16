package com.anibox.mobile.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 按字节大小（上限 32MB）管理的内存 LRU 图片缓存，配合采样解码与系统内存回收杜绝滑动掉帧与 OOM。
 */
object FnImageMemoryCache {
    private const val MAX_CACHE_BYTES = 32 * 1024 * 1024
    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    fun get(key: String): Bitmap? = cache.get(key)
    fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
    }

    fun trimHalf() {
        cache.trimToSize(MAX_CACHE_BYTES / 2)
    }

    fun clear() {
        cache.evictAll()
    }
}

@Composable
fun FnPosterImage(
    repository: FnMediaRepository?,
    session: FnSession?,
    path: String?,
    modifier: Modifier = Modifier,
    width: Int = 500,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    fallbackColorA: Color = Color(0xFF283A63),
    fallbackColorB: Color = Color(0xFF141B29),
) {
    val isExternal = !path.isNullOrBlank() && (path.startsWith("http://") || path.startsWith("https://"))
    val cacheKey = when {
        path.isNullOrBlank() -> null
        isExternal -> "$path|$width"
        session != null -> "${session.server}|$path|$width"
        else -> null
    }

    var bitmap by remember(cacheKey) {
        mutableStateOf(if (cacheKey != null) FnImageMemoryCache.get(cacheKey) else null)
    }

    LaunchedEffect(cacheKey) {
        if (cacheKey == null || bitmap != null || repository == null || (!isExternal && session == null) || path.isNullOrBlank()) {
            return@LaunchedEffect
        }
        val bytes = repository.fetchImageBytes(session, path, width) ?: return@LaunchedEffect
        val decoded = withContext(Dispatchers.Default) {
            decodeSampledBitmap(bytes, targetWidth = width.coerceAtLeast(64))
        }
        if (decoded != null) {
            FnImageMemoryCache.put(cacheKey, decoded)
            bitmap = decoded
        }
    }

    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    if (imageBitmap != null) {
        Image(
            bitmap = imageBitmap,
            contentDescription = null,
            contentScale = contentScale,
            alignment = alignment,
            modifier = modifier,
        )
    } else {
        Box(
            modifier = modifier.background(Brush.verticalGradient(listOf(fallbackColorA, fallbackColorB))),
        )
    }
}

private fun decodeSampledBitmap(bytes: ByteArray, targetWidth: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val rawW = bounds.outWidth
    if (rawW <= 0) return null

    var sample = 1
    while (rawW / (sample * 2) >= targetWidth) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull()
}
