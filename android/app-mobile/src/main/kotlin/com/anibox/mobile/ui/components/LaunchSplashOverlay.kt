package com.anibox.mobile.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.R
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 优雅品牌启动过渡层（承接 Android 12+ 系统冷启动首帧，0ms 无缝衔接）：
 * - 入场：Logo 带 Apple 轻微回弹 Spring 浮现 + 径向光晕扩散 + 品牌文字轻移淡入；
 * - 退场：约 680ms 后启动层以穿透式微放大淡出（340ms ease-out），底层主界面同步轻推入场。
 */
@Composable
fun LaunchSplashOverlay(
    onExitStarted: () -> Unit,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val logoScale = remember { Animatable(0.84f) }
    val logoAlpha = remember { Animatable(0f) }
    val textAlpha = remember { Animatable(0f) }
    val textOffsetY = remember { Animatable(18f) }
    val haloScale = remember { Animatable(0.75f) }
    val overlayAlpha = remember { Animatable(1f) }
    val overlayScale = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        // 1. 入场：Logo Spring + 光晕扩散 + 文字错峰上移淡入
        launch { logoAlpha.animateTo(1f, tween(240, easing = FastOutSlowInEasing)) }
        launch { logoScale.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 360f)) }
        launch { haloScale.animateTo(1.18f, tween(620, easing = FastOutSlowInEasing)) }
        delay(110L)
        launch { textAlpha.animateTo(1f, tween(280, easing = FastOutSlowInEasing)) }
        launch { textOffsetY.animateTo(0f, tween(300, easing = FastOutSlowInEasing)) }

        // 2. 停留展示
        delay(560L)
        onExitStarted()

        // 3. 穿透式微放大平滑淡出
        launch { overlayScale.animateTo(1.06f, tween(340, easing = FastOutSlowInEasing)) }
        overlayAlpha.animateTo(0f, tween(340, easing = FastOutSlowInEasing))
        onFinished()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = overlayAlpha.value
                scaleX = overlayScale.value
                scaleY = overlayScale.value
            },
    ) {
        AtmosphereBackground {
            Box(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            modifier = Modifier
                                .size(156.dp)
                                .graphicsLayer {
                                    scaleX = haloScale.value
                                    scaleY = haloScale.value
                                    alpha = logoAlpha.value
                                }
                                .background(
                                    Brush.radialGradient(
                                        listOf(
                                            palette.primary.copy(alpha = if (palette.isDark) 0.36f else 0.24f),
                                            Color.Transparent,
                                        )
                                    )
                                ),
                        )
                        Image(
                            painter = painterResource(id = R.drawable.anibox_logo),
                            contentDescription = "AniBox",
                            modifier = Modifier
                                .size(84.dp)
                                .graphicsLayer {
                                    alpha = logoAlpha.value
                                    scaleX = logoScale.value
                                    scaleY = logoScale.value
                                }
                                .shadow(18.dp, RoundedCornerShape(24.dp))
                                .clip(RoundedCornerShape(24.dp)),
                        )
                    }

                    Column(
                        modifier = Modifier.graphicsLayer {
                            alpha = textAlpha.value
                            translationY = textOffsetY.value
                        },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "AniBox",
                            fontSize = 26.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = palette.text0,
                            letterSpacing = 0.5.sp,
                        )
                        Text(
                            text = "连接飞牛影视，开启你的私人影院",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text2,
                        )
                    }
                }

                Text(
                    text = "v${BuildConfig.VERSION_NAME}",
                    fontSize = 11.sp,
                    color = palette.text3,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 36.dp)
                        .graphicsLayer { alpha = textAlpha.value * 0.85f },
                )
            }
        }
    }
}
