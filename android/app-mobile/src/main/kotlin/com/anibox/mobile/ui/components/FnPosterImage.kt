package com.anibox.mobile.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.app.ImageMemoryCacheRegistry
import com.anibox.mobile.app.TrimmableImageCache
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 按字节大小（上限 32MB）管理的内存 LRU 图片缓存，配合采样解码与系统内存回收杜绝滑动掉帧与 OOM。
 */
object FnImageMemoryCache : TrimmableImageCache {
    private const val MAX_CACHE_BYTES = 32 * 1024 * 1024
    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    init {
        ImageMemoryCacheRegistry.register(this)
    }

    fun get(key: String): Bitmap? = cache.get(key)
    fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
    }

    override fun trimHalf() {
        cache.trimToSize(MAX_CACHE_BYTES / 2)
    }

    fun clear() {
        cache.evictAll()
    }

    override fun clearAll() = clear()
}

private val AMBIENT_CROSSFADE_EASING = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

private fun buildPosterCacheKey(
    session: FnSession?,
    path: String?,
    width: Int,
    blurRadiusPx: Int,
): String? {
    if (path.isNullOrBlank()) return null
    val isExternal = path.startsWith("http://") || path.startsWith("https://")
    val blurSuffix = if (blurRadiusPx > 0) "|b$blurRadiusPx" else ""
    return when {
        isExternal -> "$path|$width$blurSuffix"
        session != null -> "${session.accountCacheKey}|$path|$width$blurSuffix"
        else -> null
    }
}

/**
 * 同步读取内存缓存中已解码的剧照 Bitmap（0ms 命中，供轮播水波纹着色器首帧渲染使用）。
 */
fun peekCachedFnImage(
    session: FnSession?,
    path: String?,
    width: Int = 1280,
    blurRadiusPx: Int = 0,
): Bitmap? {
    val key = buildPosterCacheKey(session, path, width, blurRadiusPx) ?: return null
    return FnImageMemoryCache.get(key)
}

/**
 * 加载并解码指定路径的剧照 Bitmap（优先命中 FnImageMemoryCache，未命中时拉取并写入缓存）。
 */
suspend fun loadFnPosterBitmap(
    repository: FnMediaRepository?,
    session: FnSession?,
    path: String?,
    width: Int = 1280,
    blurRadiusPx: Int = 0,
): Bitmap? {
    if (repository == null || path.isNullOrBlank()) return null
    val isExternal = path.startsWith("http://") || path.startsWith("https://")
    if (!isExternal && session == null) return null
    val key = buildPosterCacheKey(session, path, width, blurRadiusPx) ?: return null
    FnImageMemoryCache.get(key)?.let { return it }
    val bytes = repository.fetchImageBytes(session, path, width) ?: return null
    val decoded = withContext(Dispatchers.Default) {
        val base = decodeSampledBitmap(bytes, targetWidth = width.coerceAtLeast(64))
        if (base != null && blurRadiusPx > 0) {
            fastBoxBlurBitmap(base, radius = blurRadiusPx.coerceIn(2, 24))
        } else {
            base
        }
    }
    if (decoded != null) {
        FnImageMemoryCache.put(key, decoded)
    }
    return decoded
}

/**
 * 后台静默预热并预模糊指定图片到内存 LRU（例如首页轮播全部 96px 氛围底图，8 张合计 < 0.3MB），
 * 确保切页瞬间 0ms 命中并直接进入平滑溶图过渡。
 */
suspend fun prefetchFnImage(
    repository: FnMediaRepository?,
    session: FnSession?,
    path: String?,
    width: Int = 96,
    blurRadiusPx: Int = 0,
) {
    loadFnPosterBitmap(
        repository = repository,
        session = session,
        path = path,
        width = width,
        blurRadiusPx = blurRadiusPx,
    )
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
    blurRadiusPx: Int = 0,
    crossfadeOnPathChange: Boolean = false,
) {
    val palette = AniBoxColors.palette
    val isTransparentFallback = fallbackColorA == Color.Transparent && fallbackColorB == Color.Transparent
    val isExternal = !path.isNullOrBlank() && (path.startsWith("http://") || path.startsWith("https://"))
    val cacheKey = buildPosterCacheKey(session, path, width, blurRadiusPx)

    val initialCached = remember(cacheKey) {
        if (cacheKey != null) FnImageMemoryCache.get(cacheKey) else null
    }
    var bitmap by if (crossfadeOnPathChange) {
        remember { mutableStateOf(initialCached) }
    } else {
        remember(cacheKey) { mutableStateOf(initialCached) }
    }
    var prevBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var crossfadeTick by remember { mutableStateOf(0) }
    var loadFailed by remember(cacheKey) { mutableStateOf(false) }
    val canFetch = cacheKey != null && repository != null && (isExternal || session != null) && !path.isNullOrBlank()

    LaunchedEffect(cacheKey) {
        if (crossfadeOnPathChange) {
            if (cacheKey == null) return@LaunchedEffect
            val memHit = FnImageMemoryCache.get(cacheKey)
            val resolved = if (memHit != null) {
                memHit
            } else if (canFetch) {
                val bytes = repository?.fetchImageBytes(session, path!!, width)
                if (bytes == null) {
                    loadFailed = true
                    null
                } else {
                    withContext(Dispatchers.Default) {
                        val base = decodeSampledBitmap(bytes, targetWidth = width.coerceAtLeast(64))
                        if (base != null && blurRadiusPx > 0) {
                            fastBoxBlurBitmap(base, radius = blurRadiusPx.coerceIn(2, 24))
                        } else {
                            base
                        }
                    }?.also { FnImageMemoryCache.put(cacheKey, it) }
                }
            } else {
                null
            }
            if (resolved != null && resolved !== bitmap) {
                prevBitmap = bitmap
                bitmap = resolved
                crossfadeTick++
                loadFailed = false
            }
            return@LaunchedEffect
        }
        if (!canFetch || bitmap != null) return@LaunchedEffect
        val bytes = repository?.fetchImageBytes(session, path!!, width)
        if (bytes == null) {
            loadFailed = true
            return@LaunchedEffect
        }
        val decoded = withContext(Dispatchers.Default) {
            val base = decodeSampledBitmap(bytes, targetWidth = width.coerceAtLeast(64))
            if (base != null && blurRadiusPx > 0) {
                fastBoxBlurBitmap(base, radius = blurRadiusPx.coerceIn(2, 24))
            } else {
                base
            }
        }
        if (decoded != null) {
            FnImageMemoryCache.put(cacheKey!!, decoded)
            bitmap = decoded
        } else {
            loadFailed = true
        }
    }

    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    val prevImageBitmap = remember(prevBitmap) { prevBitmap?.asImageBitmap() }
    // 关键：crossfadeTick 作为 remember key！确保与 bitmap 切换的「同一帧」alpha 出生即为 0f，
    // 彻底消除旧代码「第 N 帧先闪 1 帧新图(alpha=1f) → 第 N+1 帧 snapTo(0f) 跳回旧图 → 再淡入」的闪烁！
    val needCrossfade = crossfadeOnPathChange && crossfadeTick > 0 && prevImageBitmap != null
    val crossfadeAlpha = remember(crossfadeTick) {
        Animatable(if (needCrossfade) 0f else 1f)
    }
    LaunchedEffect(crossfadeTick) {
        if (needCrossfade) {
            crossfadeAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 750, easing = AMBIENT_CROSSFADE_EASING),
            )
            prevBitmap = null
        }
    }
    val imgAlphaState = animateFloatAsState(
        targetValue = if (imageBitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = if (initialCached != null) 0 else 180),
        label = "posterFadeIn",
    )

    if (crossfadeOnPathChange && imageBitmap != null) {
        Box(modifier = modifier) {
            if (prevImageBitmap != null && crossfadeAlpha.value < 0.999f) {
                Image(
                    bitmap = prevImageBitmap,
                    contentDescription = null,
                    contentScale = contentScale,
                    alignment = alignment,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = contentScale,
                alignment = alignment,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (prevImageBitmap != null) crossfadeAlpha.value else 1f
                    },
            )
        }
    } else if (imageBitmap != null) {
        Image(
            bitmap = imageBitmap,
            contentDescription = null,
            contentScale = contentScale,
            alignment = alignment,
            modifier = modifier.graphicsLayer {
                alpha = imgAlphaState.value
            },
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
 * 加载中：深浅主题自适应、零每帧重组的 Radix Slate 扫光骨架屏。
 */
@Composable
private fun PosterSkeletonPlaceholder(
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.skeletonShimmer(isDark = isDark))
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
    // 非透明 JPEG 海报使用 RGB_565 解码，显存与内存缓存占用直接减半，32MB LRU 缓存可容纳翻倍数量图片
    val isOpaqueJpeg = bounds.outMimeType.equals("image/jpeg", ignoreCase = true) ||
        (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte())
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = if (isOpaqueJpeg) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
    }
    return runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull()
}

/**
 * 后台一次性快速分离式 2-pass BoxBlur，替代整屏背景海报每帧 GPU RenderEffect 实时模糊。
 * 仅用于低分辨率（如 96px）氛围背景图，耗时 < 2ms，零每帧渲染负担且兼容 Android 8+。
 */
private fun fastBoxBlurBitmap(src: Bitmap, radius: Int): Bitmap {
    val w = src.width
    val h = src.height
    if (w <= 2 || h <= 2 || radius <= 0) return src
    val safeRadius = radius.coerceAtMost(minOf(w, h) / 2 - 1).coerceAtLeast(1)
    val pix = IntArray(w * h)
    src.getPixels(pix, 0, w, 0, 0, w, h)
    val tmp = IntArray(w * h)
    val window = safeRadius * 2 + 1

    repeat(2) {
        // 水平方向滑动窗口
        for (y in 0 until h) {
            val rowOffset = y * w
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (i in -safeRadius..safeRadius) {
                val p = pix[rowOffset + i.coerceIn(0, w - 1)]
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (x in 0 until w) {
                tmp[rowOffset + x] = (0xFF shl 24) or ((rSum / window) shl 16) or ((gSum / window) shl 8) or (bSum / window)
                val outIdx = (x - safeRadius).coerceIn(0, w - 1)
                val inIdx = (x + safeRadius + 1).coerceIn(0, w - 1)
                val pOut = pix[rowOffset + outIdx]
                val pIn = pix[rowOffset + inIdx]
                rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                bSum += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
        // 垂直方向滑动窗口
        for (x in 0 until w) {
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (i in -safeRadius..safeRadius) {
                val p = tmp[i.coerceIn(0, h - 1) * w + x]
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (y in 0 until h) {
                pix[y * w + x] = (0xFF shl 24) or ((rSum / window) shl 16) or ((gSum / window) shl 8) or (bSum / window)
                val outIdx = (y - safeRadius).coerceIn(0, h - 1)
                val inIdx = (y + safeRadius + 1).coerceIn(0, h - 1)
                val pOut = tmp[outIdx * w + x]
                val pIn = tmp[inIdx * w + x]
                rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                bSum += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }

    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(pix, 0, w, 0, 0, w, h)
    return out
}
