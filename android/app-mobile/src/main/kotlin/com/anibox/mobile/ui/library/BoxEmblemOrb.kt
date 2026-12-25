package com.anibox.mobile.ui.library

import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.anibox.mobile.ui.components.rememberAppStarted
import kotlinx.coroutines.delay
import kotlin.random.Random

private object BoxEmblemCache {
    var body: ImageBitmap? = null
    var eye0: ImageBitmap? = null
    var eye1: ImageBitmap? = null
    var mouth: ImageBitmap? = null
    var ouch: ImageBitmap? = null
    var sweat: ImageBitmap? = null
}

/**
 * 1:1 复刻桌面端盲盒卡包中央的 6 层活体小怪物（orbFace.ts + BlindBoxPackTile.tsx:176-208）：
 * - body + shade 体积感叠放
 * - 每 2.2~5.5s 自然眨眼（25% 概率连眨两下）
 * - gazeOffset 驱动瞳孔随触点/倾角柔和位移
 * - stressed = true 时切换闭眼哭脸 + 流汗 + 90ms 抖动
 */
@Composable
fun BoxEmblemOrb(
    modifier: Modifier = Modifier,
    stressed: Boolean = false,
    gazeOffset: Offset = Offset.Zero,
) {
    val context = LocalContext.current
    var assetsReady by remember { mutableStateOf(BoxEmblemCache.body != null) }
    LaunchedEffect(context) {
        if (BoxEmblemCache.body != null) {
            assetsReady = true
            return@LaunchedEffect
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            fun load(name: String): ImageBitmap? = runCatching {
                context.assets.open("box-emblem/$name").use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            }.getOrNull()

            BoxEmblemCache.apply {
                if (body == null) body = load("body.webp")
                if (eye0 == null) eye0 = load("eye0.webp")
                if (eye1 == null) eye1 = load("eye1.webp")
                if (mouth == null) mouth = load("mouth.webp")
                if (ouch == null) ouch = load("ouch.webp")
                if (sweat == null) sweat = load("sweat.webp")
            }
        }
        assetsReady = true
    }
    val assets = remember(assetsReady) { BoxEmblemCache }

    val isAppStarted = rememberAppStarted()
    // 退至后台或非对应状态时自动停机：正常态不空转 90ms 高频颤抖，受压态不空转漂浮动画
    val floatY = if (!stressed && isAppStarted) {
        rememberInfiniteTransition(label = "orb_idle").animateFloat(
            initialValue = -2.2f,
            targetValue = 2.2f,
            animationSpec = infiniteRepeatable(
                animation = tween(1800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "orb_float",
        )
    } else {
        null
    }
    val winceJitter = if (stressed && isAppStarted) {
        rememberInfiniteTransition(label = "orb_wince_group").animateFloat(
            initialValue = -1.6f,
            targetValue = 1.6f,
            animationSpec = infiniteRepeatable(
                animation = tween(90),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "orb_wince",
        )
    } else {
        null
    }

    // 2.2~5.5s 随机眨眼，25% 概率连眨两下（对齐 orbFace.ts；退至后台自动停机）
    val blinkScale = remember { Animatable(1f) }
    LaunchedEffect(stressed, isAppStarted) {
        if (stressed || !isAppStarted) {
            blinkScale.snapTo(1f)
            return@LaunchedEffect
        }
        while (true) {
            delay(Random.nextLong(2200L, 5500L))
            val times = if (Random.nextFloat() < 0.25f) 2 else 1
            repeat(times) {
                blinkScale.animateTo(0.08f, tween(80))
                blinkScale.animateTo(1f, tween(90))
            }
        }
    }

    // 体积感暗底滤镜
    val shadeFilter = remember {
        ColorFilter.colorMatrix(
            ColorMatrix().apply {
                setToScale(0.68f, 0.72f, 0.84f, 0.35f)
            }
        )
    }

    BoxWithConstraints(
        modifier = modifier.graphicsLayer {
            translationY = if (stressed) 0f else (floatY?.value ?: 0f)
            translationX = if (stressed) (winceJitter?.value ?: 0f) else 0f
            scaleX = if (stressed) 1.03f else 1f
            scaleY = if (stressed) 0.96f else 1f
        },
    ) {
        val w = maxWidth
        val h = maxHeight
        val maxGazePx = (w.value * 0.038f).coerceAtLeast(1.2f)
        val px = (gazeOffset.x * maxGazePx).coerceIn(-maxGazePx, maxGazePx)
        val py = (gazeOffset.y * maxGazePx).coerceIn(-maxGazePx, maxGazePx)

        assets.body?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                colorFilter = shadeFilter,
                modifier = Modifier
                    .fillMaxSize()
                    .offset(y = 2.dp),
            )
            Image(
                bitmap = it,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (stressed) {
            // left: 34.01%, top: 44.62%, width: 32.03%
            assets.ouch?.let {
                Image(
                    bitmap = it,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .offset(x = w * 0.3401f, y = h * 0.4462f)
                        .size(w * 0.3203f),
                )
            }
            // left: 60.12%, top: 29.9%, width: 14.84%
            assets.sweat?.let {
                Image(
                    bitmap = it,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .offset(x = w * 0.6012f, y = h * 0.299f)
                        .size(w * 0.1484f),
                )
            }
        } else {
            // left: 33.05%, top: 45.52%, width: 13.91%
            assets.eye0?.let {
                Image(
                    bitmap = it,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .offset(x = w * 0.3305f + px.dp, y = h * 0.4552f + py.dp)
                        .size(w * 0.1391f)
                        .graphicsLayer { scaleY = blinkScale.value },
                )
            }
            // left: 52.94%, top: 42.95%, width: 14.37%
            assets.eye1?.let {
                Image(
                    bitmap = it,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .offset(x = w * 0.5294f + px.dp, y = h * 0.4295f + py.dp)
                        .size(w * 0.1437f)
                        .graphicsLayer { scaleY = blinkScale.value },
                )
            }
            // left: 45.79%, top: 55.74%, width: 10%
            assets.mouth?.let {
                Image(
                    bitmap = it,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .offset(x = w * 0.4579f + (px * 0.45f).dp, y = h * 0.5574f + (py * 0.45f).dp)
                        .size(w * 0.10f),
                )
            }
        }
    }
}
