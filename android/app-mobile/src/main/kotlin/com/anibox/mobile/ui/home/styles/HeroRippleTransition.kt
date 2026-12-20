package com.anibox.mobile.ui.home.styles

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.loadFnPosterBitmap
import com.anibox.mobile.ui.components.peekCachedFnImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 首页水波纹轮播状态机：
 * - 支持自动轮播（含首尾无限无缝循环）、点击指示点直达目标页、手指水平跟手拖拽；
 * - 着色器内部已自带三次 Hermite smoothstep 缓动，外部采用 LinearEasing 驱动以 1:1 还原原版节奏。
 */
@Stable
internal class HeroRippleCarouselState(
    pageCount: Int,
    initialPage: Int = 0,
) {
    var pageCount by mutableIntStateOf(pageCount.coerceAtLeast(1))
        internal set

    var currentPage by mutableIntStateOf(initialPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0)))
        private set

    var fromPage by mutableIntStateOf(currentPage)
        private set

    var toPage by mutableIntStateOf(currentPage)
        private set

    /** +1f 表示水波从右向左推进（下一张），-1f 表示水波从左向右推进（上一张） */
    var direction by mutableFloatStateOf(1f)
        private set

    var isDragging by mutableStateOf(false)
        private set

    var isTransitioning by mutableStateOf(false)
        private set

    internal val progressAnim = Animatable(0f)

    val progress: Float
        get() = progressAnim.value

    private var activeJob: Job? = null

    fun updatePageCount(count: Int) {
        val safeCount = count.coerceAtLeast(1)
        if (pageCount != safeCount) {
            pageCount = safeCount
            val clamped = currentPage.coerceIn(0, safeCount - 1)
            currentPage = clamped
            fromPage = clamped
            toPage = clamped
        }
    }

    fun jumpToPage(page: Int, scope: CoroutineScope) {
        val target = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        activeJob?.cancel()
        isDragging = false
        isTransitioning = false
        currentPage = target
        fromPage = target
        toPage = target
        scope.launch { progressAnim.snapTo(0f) }
    }

    /**
     * 执行一次完整的水波纹切页动画（支持显式指定方向，如末页 -> 首页依然从右向左推进）。
     */
    fun animateToPage(
        targetPage: Int,
        scope: CoroutineScope,
        explicitDirection: Float? = null,
        durationMs: Int = DEFAULT_RIPPLE_DURATION_MS,
    ) {
        if (pageCount < 2) return
        val normalizedTarget = ((targetPage % pageCount) + pageCount) % pageCount
        if (normalizedTarget == currentPage && !isTransitioning) return

        val dir = explicitDirection ?: if (normalizedTarget >= currentPage) 1f else -1f
        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                fromPage = currentPage
                toPage = normalizedTarget
                direction = dir
                isTransitioning = true
                progressAnim.snapTo(0f)
                progressAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = durationMs, easing = LinearEasing),
                )
                currentPage = normalizedTarget
                fromPage = normalizedTarget
                toPage = normalizedTarget
                progressAnim.snapTo(0f)
            } catch (e: CancellationException) {
                throw e
            } finally {
                isTransitioning = false
            }
        }
    }

    fun animateNext(scope: CoroutineScope, durationMs: Int = DEFAULT_RIPPLE_DURATION_MS) {
        if (pageCount < 2) return
        val next = (currentPage + 1) % pageCount
        animateToPage(
            targetPage = next,
            scope = scope,
            explicitDirection = 1f,
            durationMs = durationMs,
        )
    }

    /**
     * 手指跟手水平拖拽更新水波纹进度。
     */
    internal fun onDragDelta(
        cumulativeDragPx: Float,
        viewportWidthPx: Float,
        scope: CoroutineScope,
    ) {
        if (pageCount < 2 || viewportWidthPx <= 1f) return
        if (!isDragging) {
            activeJob?.cancel()
            isDragging = true
            isTransitioning = true
            fromPage = currentPage
        }
        val goingNext = cumulativeDragPx <= 0f
        direction = if (goingNext) 1f else -1f
        toPage = if (goingNext) {
            (fromPage + 1) % pageCount
        } else {
            (fromPage - 1 + pageCount) % pageCount
        }
        // 拖拽距离映射为 0..1 水波推进进度（拉过 78% 屏宽即完全揭开）
        val fraction = (abs(cumulativeDragPx) / (viewportWidthPx * 0.78f)).coerceIn(0f, 1f)
        scope.launch {
            progressAnim.snapTo(fraction)
        }
    }

    /**
     * 松手结算：超过阈值则顺滑完成剩余水波，否则回弹恢复原页。
     */
    internal fun onDragEnd(
        cumulativeDragPx: Float,
        viewportWidthPx: Float,
        scope: CoroutineScope,
    ) {
        if (!isDragging) return
        isDragging = false
        if (pageCount < 2) {
            isTransitioning = false
            return
        }
        val curProgress = progressAnim.value
        val shouldCommit = curProgress >= 0.18f || abs(cumulativeDragPx) >= viewportWidthPx * 0.14f
        val target = toPage
        val origin = fromPage

        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                if (shouldCommit && target != origin) {
                    val remainMs = ((1f - curProgress) * 620f).toInt().coerceIn(180, 620)
                    progressAnim.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = remainMs, easing = LinearEasing),
                    )
                    currentPage = target
                    fromPage = target
                    toPage = target
                    progressAnim.snapTo(0f)
                } else {
                    val backMs = (curProgress * 380f).toInt().coerceIn(140, 380)
                    progressAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = backMs, easing = LinearEasing),
                    )
                    toPage = origin
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                isTransitioning = false
            }
        }
    }

    companion object {
        const val DEFAULT_RIPPLE_DURATION_MS = 900
    }
}

@Composable
internal fun rememberHeroRippleCarouselState(
    pageCount: Int,
    initialPage: Int = 0,
): HeroRippleCarouselState {
    val state = remember { HeroRippleCarouselState(pageCount = pageCount, initialPage = initialPage) }
    state.updatePageCount(pageCount)
    return state
}

/**
 * 为首页轮播附加水平跟手拖拽手势（实时驱动水波纹幕布推进）。
 */
internal fun Modifier.heroRippleDragGesture(
    state: HeroRippleCarouselState,
    scope: CoroutineScope,
): Modifier = pointerInput(state, state.pageCount) {
    if (state.pageCount < 2) return@pointerInput
    var cumulativeDrag = 0f
    detectHorizontalDragGestures(
        onDragStart = {
            cumulativeDrag = 0f
        },
        onHorizontalDrag = { change, dragAmount ->
            change.consume()
            cumulativeDrag += dragAmount
            state.onDragDelta(
                cumulativeDragPx = cumulativeDrag,
                viewportWidthPx = size.width.toFloat(),
                scope = scope,
            )
        },
        onDragEnd = {
            state.onDragEnd(
                cumulativeDragPx = cumulativeDrag,
                viewportWidthPx = size.width.toFloat(),
                scope = scope,
            )
            cumulativeDrag = 0f
        },
        onDragCancel = {
            state.onDragEnd(
                cumulativeDragPx = 0f,
                viewportWidthPx = size.width.toFloat(),
                scope = scope,
            )
            cumulativeDrag = 0f
        },
    )
}

/**
 * 水波纹轮播背景画布：
 * - 自动加载并预热当前页与相邻页的高清剧照 Bitmap；
 * - API 33+ 使用 AGSL RuntimeShader 直接在 Compose Canvas 硬件渲染；
 * - API 26–32 使用 OpenGL ES 2.0 TextureView 运行同等 GLSL 着色器，确保全版本视觉一致。
 */
@Composable
internal fun HeroRippleBackdrop(
    slides: List<ShowcaseSlide>,
    state: HeroRippleCarouselState,
    repository: FnMediaRepository?,
    session: FnSession?,
    imageWidth: Int = 1280,
    bottomFadeStart: Float = 1f,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val bitmaps = remember(session?.accountCacheKey, imageWidth) { mutableStateMapOf<String, Bitmap>() }

    val fromIndex = state.fromPage.coerceIn(0, slides.lastIndex.coerceAtLeast(0))
    val toIndex = state.toPage.coerceIn(0, slides.lastIndex.coerceAtLeast(0))
    val fromSlide = slides.getOrNull(fromIndex)
    val toSlide = slides.getOrNull(toIndex)

    // 同步探测内存缓存，避免首帧闪烁
    val fromPath = fromSlide?.let { it.imagePath ?: it.posterPath }
    val toPath = toSlide?.let { it.imagePath ?: it.posterPath }

    val fromBitmap = fromPath?.let { path ->
        bitmaps[path] ?: peekCachedFnImage(session, path, width = imageWidth)?.also { bitmaps[path] = it }
    }
    val toBitmap = toPath?.let { path ->
        bitmaps[path] ?: peekCachedFnImage(session, path, width = imageWidth)?.also { bitmaps[path] = it }
    }

    // 优先加载当前页与目标页，再后台预热相邻页，确保水波切页 0ms 命中
    LaunchedEffect(slides, state.currentPage, state.toPage, session?.accountCacheKey, imageWidth) {
        if (slides.isEmpty() || repository == null) return@LaunchedEffect
        val priorityIndices = linkedSetOf(
            state.fromPage.coerceIn(0, slides.lastIndex),
            state.toPage.coerceIn(0, slides.lastIndex),
            state.currentPage.coerceIn(0, slides.lastIndex),
            (state.currentPage + 1) % slides.size,
            (state.currentPage - 1 + slides.size) % slides.size,
        )
        priorityIndices.forEach { idx ->
            val path = slides[idx].let { it.imagePath ?: it.posterPath } ?: return@forEach
            if (bitmaps[path] == null) {
                launch {
                    val bmp = loadFnPosterBitmap(
                        repository = repository,
                        session = session,
                        path = path,
                        width = imageWidth,
                    )
                    if (bmp != null) {
                        bitmaps[path] = bmp
                    }
                }
            }
        }
    }

    val activeSlide = if (state.progress >= 0.5f) (toSlide ?: fromSlide) else (fromSlide ?: toSlide)
    val fallbackA = activeSlide?.dominant ?: Color(0xFF1A2233)
    val fallbackB = activeSlide?.deep ?: Color(0xFF0E131D)

    Box(
        modifier = modifier.then(
            if (bottomFadeStart >= 0.999f) {
                Modifier.background(Brush.linearGradient(listOf(fallbackA, fallbackB)))
            } else {
                Modifier
            },
        ),
    ) {
        val safeFrom = fromBitmap ?: toBitmap
        val safeTo = toBitmap ?: fromBitmap
        val progress = state.progress.coerceIn(0f, 1f)
        val isRippling = state.isTransitioning && progress > 0.0005f && progress < 0.9995f && safeFrom != null && safeTo != null

        if (safeFrom != null && safeTo != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (isRippling || bottomFadeStart < 0.999f) {
                    HeroRippleAgslCanvas(
                        fromBitmap = safeFrom,
                        toBitmap = safeTo,
                        progress = if (isRippling) progress else if (progress >= 0.5f) 1f else 0f,
                        direction = state.direction,
                        bottomFadeStart = bottomFadeStart,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    val staticBmp = if (progress >= 0.5f) safeTo else safeFrom
                    val imageBitmap = remember(staticBmp) { staticBmp.asImageBitmap() }
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                // API 26–32：全程由轻量级按需渲染 GLES20 TextureView 承担（静止时不重绘，切换无 View 替换闪烁）
                AndroidView(
                    factory = { ctx ->
                        HeroRippleGlView(ctx).apply {
                            updateFrame(
                                fromBitmap = safeFrom,
                                toBitmap = safeTo,
                                progress = progress,
                                direction = state.direction,
                                bottomFadeStart = bottomFadeStart,
                            )
                        }
                    },
                    update = { view ->
                        view.updateFrame(
                            fromBitmap = safeFrom,
                            toBitmap = safeTo,
                            progress = progress,
                            direction = state.direction,
                            bottomFadeStart = bottomFadeStart,
                        )
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun HeroRippleAgslCanvas(
    fromBitmap: Bitmap,
    toBitmap: Bitmap,
    progress: Float,
    direction: Float,
    bottomFadeStart: Float,
    modifier: Modifier = Modifier,
) {
    val runtimeShader = remember { RuntimeShader(HeroRippleShaderSource.BANNER_RIPPLE_AGSL) }
    val fromShader = remember(fromBitmap) {
        BitmapShader(fromBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    val toShader = remember(toBitmap) {
        BitmapShader(toBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    val shaderBrush = remember(runtimeShader) { ShaderBrush(runtimeShader) }

    Canvas(modifier = modifier) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        runtimeShader.setFloatUniform("uSize", size.width, size.height)
        runtimeShader.setFloatUniform("uFromSize", fromBitmap.width.toFloat(), fromBitmap.height.toFloat())
        runtimeShader.setFloatUniform("uToSize", toBitmap.width.toFloat(), toBitmap.height.toFloat())
        runtimeShader.setFloatUniform("uProgress", progress.coerceIn(0f, 1f))
        runtimeShader.setFloatUniform("uDirection", direction)
        runtimeShader.setFloatUniform("uBottomFadeStart", bottomFadeStart.coerceIn(0f, 1f))
        runtimeShader.setInputShader("uFromImage", fromShader)
        runtimeShader.setInputShader("uToImage", toShader)
        drawRect(brush = shaderBrush)
    }
}
