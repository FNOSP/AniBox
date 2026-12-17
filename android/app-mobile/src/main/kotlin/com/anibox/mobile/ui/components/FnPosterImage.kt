package com.anibox.mobile.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.theme.AniBoxColors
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
    fallbackColorA: Color = Color.Unspecified,
    fallbackColorB: Color = Color.Unspecified,
) {
    val palette = AniBoxColors.palette
    val isTransparentFallback = fallbackColorA == Color.Transparent && fallbackColorB == Color.Transparent
    val isExternal = !path.isNullOrBlank() && (path.startsWith("http://") || path.startsWith("https://"))
    val cacheKey = when {
        path.isNullOrBlank() -> null
        isExternal -> "$path|$width"
        session != null -> "${session.server}|$path|$width"
        else -> null
    }

    val initialCached = remember(cacheKey) {
        if (cacheKey != null) FnImageMemoryCache.get(cacheKey) else null
    }
    var bitmap by remember(cacheKey) { mutableStateOf(initialCached) }
    var loadFailed by remember(cacheKey) { mutableStateOf(false) }
    val canFetch = cacheKey != null && repository != null && (isExternal || session != null) && !path.isNullOrBlank()

    LaunchedEffect(cacheKey) {
        if (!canFetch || bitmap != null) return@LaunchedEffect
        val bytes = repository?.fetchImageBytes(session, path!!, width)
        if (bytes == null) {
            loadFailed = true
            return@LaunchedEffect
        }
        val decoded = withContext(Dispatchers.Default) {
            decodeSampledBitmap(bytes, targetWidth = width.coerceAtLeast(64))
        }
        if (decoded != null) {
            FnImageMemoryCache.put(cacheKey!!, decoded)
            bitmap = decoded
        } else {
            loadFailed = true
        }
    }

    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    val imgAlpha by animateFloatAsState(
        targetValue = if (imageBitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = if (initialCached != null) 0 else 180),
        label = "posterFadeIn",
    )

    if (imageBitmap != null) {
        Image(
            bitmap = imageBitmap,
            contentDescription = null,
            contentScale = contentScale,
            alignment = alignment,
            modifier = modifier.alpha(imgAlpha),
        )
    } else if (isTransparentFallback) {
        Box(modifier = modifier)
    } else if (canFetch && !loadFailed) {
        PosterSkeletonPlaceholder(isDark = palette.isDark, modifier = modifier)
    } else {
        PosterEmptyArtworkPlaceholder(isDark = palette.isDark, modifier = modifier)
    }
}

/**
 * 加载中：深浅主题自适应的 Radix Slate 扫光骨架屏。
 */
@Composable
private fun PosterSkeletonPlaceholder(
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val baseColor = if (isDark) Color(0xFF1E2738) else Color(0xFFE3E8F2)
    val highlightColor = if (isDark) Color(0xFF2B374E) else Color(0xFFF3F6FC)
    val transition = rememberInfiniteTransition(label = "posterSkeletonShimmer")
    val progress by transition.animateFloat(
        initialValue = -0.6f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1280, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerOffset",
    )
    BoxWithConstraints(modifier = modifier) {
        val w = constraints.maxWidth.coerceAtLeast(120).toFloat()
        val h = constraints.maxHeight.coerceAtLeast(120).toFloat()
        val startX = w * progress
        val brush = Brush.linearGradient(
            colors = listOf(baseColor, highlightColor, baseColor),
            start = Offset(startX - w * 0.45f, 0f),
            end = Offset(startX + w * 0.45f, h * 0.35f),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(brush),
        )
    }
}

/**
 * 无封面 / 加载失败：深浅自适应的中性微纹理空封面 + 极简居中胶片徽标。
 */
@Composable
private fun PosterEmptyArtworkPlaceholder(
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val bgStart = if (isDark) Color(0xFF222C3F) else Color(0xFFEDF2FA)
    val bgEnd = if (isDark) Color(0xFF151C2A) else Color(0xFFDEE5F2)
    val radialGlow = if (isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.65f)
    val badgeBg = if (isDark) Color.White.copy(alpha = 0.07f) else Color(0xFF151B26).copy(alpha = 0.055f)
    val badgeBorder = if (isDark) Color.White.copy(alpha = 0.10f) else Color(0xFF151B26).copy(alpha = 0.08f)
    val iconTint = if (isDark) Color(0xFF8C97AB).copy(alpha = 0.72f) else Color(0xFF6E788B).copy(alpha = 0.78f)

    BoxWithConstraints(
        modifier = modifier.background(
            Brush.linearGradient(colors = listOf(bgStart, bgEnd)),
        ),
        contentAlignment = Alignment.Center,
    ) {
        val minSide = minOf(maxWidth, maxHeight)
        // 中心极淡径向柔光，打破纯色沉闷感
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(radialGlow, Color.Transparent),
                    ),
                ),
        )
        if (minSide >= 56.dp) {
            val badgeSize = if (minSide >= 120.dp) 44.dp else 34.dp
            val iconSize = if (minSide >= 120.dp) 22.dp else 17.dp
            Box(
                modifier = Modifier
                    .size(badgeSize)
                    .clip(CircleShape)
                    .background(badgeBg)
                    .border(0.75.dp, badgeBorder, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(iconSize),
                )
            }
        } else if (minSide >= 28.dp) {
            Icon(
                imageVector = Icons.Rounded.Movie,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(16.dp),
            )
        }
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
