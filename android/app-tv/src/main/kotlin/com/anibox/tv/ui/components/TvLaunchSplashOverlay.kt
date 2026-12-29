package com.anibox.tv.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.tv.R
import com.anibox.tv.ui.theme.TvMotion
import com.anibox.tv.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SPLASH_TOTAL_DURATION_MS = 2000L
private const val SPLASH_WORD_STAGGER_MS = 90L
private const val SPLASH_EXIT_DURATION_MS = 320L
private const val SPLASH_HOLD_BEFORE_EXIT_MS =
    SPLASH_TOTAL_DURATION_MS - SPLASH_WORD_STAGGER_MS - SPLASH_EXIT_DURATION_MS

private val SplashBrandFont = FontFamily(
    Font(R.font.baloo2_extrabold, FontWeight.ExtraBold),
)

private val SplashBrandBrush = Brush.horizontalGradient(
    colorStops = arrayOf(
        0.00f to Color(0xFF5EC8E8),
        0.33f to Color(0xFF7B8FE8),
        0.66f to Color(0xFFC77BD8),
        1.00f to Color(0xFFF58EB5),
    ),
)

/**
 * AniBox TV 唯一品牌启动页（零双闪屏、总展示时长精确 2 秒）：
 * - 系统冷启动首帧仅铺设同色云雾浅蓝基底 `#EAF1FC`（不提前绘制第二套图标），交由本页一次性呈现；
 * - 居中嵌入 512×512 纯透明 PNG Logo（无黑底、无白框）+ 下方四色渐变 `AniBox` 标志 + 底部 `Design by 彩奈`；
 * - 展示满 2 秒后以穿透式微放大平滑淡出，无缝唤醒首页影院主舞台。
 */
@Composable
fun TvLaunchSplashOverlay(
    onExitStarted: () -> Unit,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduced = rememberReducedMotion()
    val auraAlpha = remember { Animatable(if (reduced) 1f else 0f) }
    val logoScale = remember { Animatable(if (reduced) 1f else 0.90f) }
    val logoAlpha = remember { Animatable(if (reduced) 1f else 0f) }
    val haloScale = remember { Animatable(if (reduced) 1.10f else 0.80f) }
    val wordAlpha = remember { Animatable(if (reduced) 1f else 0f) }
    val wordOffsetY = remember { Animatable(if (reduced) 0f else 16f) }
    val overlayAlpha = remember { Animatable(1f) }
    val overlayScale = remember { Animatable(1f) }

    LaunchedEffect(reduced) {
        if (reduced) {
            delay(SPLASH_TOTAL_DURATION_MS - 140L)
            onExitStarted()
            overlayAlpha.animateTo(0f, tween(140, easing = TvMotion.EaseOutApple))
            onFinished()
            return@LaunchedEffect
        }

        // 1. 单页丝滑浮现：四色柔雾与透明 PNG Logo 同步入场，下方 AniBox 标志与底部署名错峰淡入
        launch { auraAlpha.animateTo(1f, tween(280, easing = TvMotion.EaseOutApple)) }
        launch { logoAlpha.animateTo(1f, tween(260, easing = TvMotion.EaseOutApple)) }
        launch { logoScale.animateTo(1f, spring(dampingRatio = 0.80f, stiffness = 340f)) }
        launch { haloScale.animateTo(1.14f, tween(680, easing = TvMotion.EaseOutApple)) }
        delay(SPLASH_WORD_STAGGER_MS)
        launch { wordAlpha.animateTo(1f, tween(280, easing = TvMotion.EaseOutApple)) }
        launch { wordOffsetY.animateTo(0f, tween(300, easing = TvMotion.EaseOutApple)) }

        // 2. 完整定格展示，使整段启动流程精确满 2.0 秒
        delay(SPLASH_HOLD_BEFORE_EXIT_MS)
        onExitStarted()

        // 3. 穿透式微放大平滑淡出进入首页
        launch { overlayScale.animateTo(1.04f, tween(SPLASH_EXIT_DURATION_MS.toInt(), easing = TvMotion.EaseOutApple)) }
        overlayAlpha.animateTo(0f, tween(SPLASH_EXIT_DURATION_MS.toInt(), easing = TvMotion.EaseOutApple))
        onFinished()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = overlayAlpha.value
                scaleX = overlayScale.value
                scaleY = overlayScale.value
            }
            .background(Color(0xFFEAF1FC)),
    ) {
        // 品牌四色大半径柔雾极光（渐入与纯色冷启动底零突变衔接）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = auraAlpha.value }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val c1 = Offset(w * 0.22f, h * 0.20f)
                    val r1 = w * 0.58f
                    val b1 = Brush.radialGradient(
                        colors = listOf(Color(0x525EC8E8), Color.Transparent),
                        center = c1,
                        radius = r1,
                    )
                    val c2 = Offset(w * 0.78f, h * 0.24f)
                    val r2 = w * 0.62f
                    val b2 = Brush.radialGradient(
                        colors = listOf(Color(0x477B8FE8), Color.Transparent),
                        center = c2,
                        radius = r2,
                    )
                    val c3 = Offset(w * 0.34f, h * 0.78f)
                    val r3 = w * 0.56f
                    val b3 = Brush.radialGradient(
                        colors = listOf(Color(0x38C77BD8), Color.Transparent),
                        center = c3,
                        radius = r3,
                    )
                    val c4 = Offset(w * 0.76f, h * 0.80f)
                    val r4 = w * 0.54f
                    val b4 = Brush.radialGradient(
                        colors = listOf(Color(0x36F58EB5), Color.Transparent),
                        center = c4,
                        radius = r4,
                    )
                    val softVeil = Brush.verticalGradient(
                        0.00f to Color(0x5CEFF5FE),
                        0.50f to Color(0x7AEAF1FC),
                        1.00f to Color(0x96E5EEFA),
                    )
                    onDrawBehind {
                        drawCircle(brush = b1, radius = r1, center = c1)
                        drawCircle(brush = b2, radius = r2, center = c2)
                        drawCircle(brush = b3, radius = r3, center = c3)
                        drawCircle(brush = b4, radius = r4, center = c4)
                        drawRect(brush = softVeil)
                    }
                },
        )

        // 中央：纯透明 PNG Logo + 下方 AniBox 品牌标志
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(228.dp)
                        .graphicsLayer {
                            scaleX = haloScale.value
                            scaleY = haloScale.value
                            alpha = logoAlpha.value
                        }
                        .background(
                            Brush.radialGradient(
                                0.00f to Color(0x427B8FE8),
                                0.50f to Color(0x1F5EC8E8),
                                1.00f to Color.Transparent,
                            ),
                        ),
                )
                Image(
                    painter = painterResource(id = R.drawable.anibox_splash_logo),
                    contentDescription = "AniBox",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .size(144.dp)
                        .graphicsLayer {
                            alpha = logoAlpha.value
                            scaleX = logoScale.value
                            scaleY = logoScale.value
                        },
                )
            }

            Row(
                modifier = Modifier.graphicsLayer {
                    alpha = wordAlpha.value
                    translationY = wordOffsetY.value
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "AniBox",
                    style = TextStyle(
                        brush = SplashBrandBrush,
                        fontFamily = SplashBrandFont,
                        fontSize = 44.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.6.sp,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                    ),
                )
                val badgeShape = RoundedCornerShape(10.dp)
                Text(
                    text = "TV",
                    style = TextStyle(
                        color = Color(0xFF33415C),
                        fontFamily = SplashBrandFont,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                    ),
                    modifier = Modifier
                        .clip(badgeShape)
                        .background(Color(0x88FFFFFF))
                        .border(1.dp, Color(0xB8FFFFFF), badgeShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        // 最底部品牌设计署名
        Text(
            text = "Design by 彩奈",
            color = Color(0xFF55647E),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.6.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 40.dp)
                .graphicsLayer { alpha = wordAlpha.value * 0.90f },
        )
    }
}
