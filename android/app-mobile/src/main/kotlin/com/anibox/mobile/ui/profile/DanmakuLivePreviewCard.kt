package com.anibox.mobile.ui.profile

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.player.DanmakuConfig
import kotlin.math.roundToInt

private data class PreviewBullet(
    val text: String,
    val color: Color,
    val laneFraction: Float,
    val phaseOffset: Float,
)

private val PREVIEW_SCROLL_BULLETS = listOf(
    PreviewBullet("前方高能名场面预警", Color.White, 0.14f, 0.0f),
    PreviewBullet("这段作画和配乐太顶了", Color(0xFF7DD3FC), 0.36f, 0.33f),
    PreviewBullet("梦开始的地方，二刷打卡", Color(0xFFFDE047), 0.58f, 0.62f),
    PreviewBullet("每一帧都可以直接当壁纸", Color(0xFFFDA4AF), 0.80f, 0.18f),
)

/**
 * 弹幕设置页顶部实时预览窗：
 * 即时反映开关、字号、不透明度、滚动速度、显示区域、描边与屏蔽规则变化。
 */
@Composable
fun DanmakuLivePreviewCard(
    config: DanmakuConfig,
    modifier: Modifier = Modifier,
) {
    val durationMs = (config.scrollDurationSec * 700.0).roundToInt().coerceIn(3200, 12000)
    val transition = rememberInfiniteTransition(label = "danmaku_preview")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = durationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "danmaku_scroll_progress",
    )

    val previewFontSp = (config.fontSizeSp * 0.85f).coerceIn(12f, 22f).sp
    val shadowBlur = if (config.strokeWidthFactor > 0.01f) 6f else 0f
    val bulletShadow = if (shadowBlur > 0f) {
        Shadow(color = Color.Black.copy(alpha = 0.85f), offset = Offset(1.5f, 1.5f), blurRadius = shadowBlur)
    } else {
        null
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(148.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF1A2238), Color(0xFF101626), Color(0xFF1D1A34)),
                )
            ),
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val usableHeightPx = heightPx * config.areaRatio.coerceIn(0.25f, 1f)

        if (config.enabled) {
            if (config.showScroll) {
                PREVIEW_SCROLL_BULLETS.forEach { bullet ->
                    val yPx = usableHeightPx * bullet.laneFraction
                    if (yPx < usableHeightPx - 18f) {
                        val p = (progress + bullet.phaseOffset) % 1f
                        val xPx = widthPx - p * (widthPx + 360f)
                        val color = if (config.blockColor) Color.White else bullet.color
                        Text(
                            text = bullet.text,
                            maxLines = 1,
                            style = TextStyle(
                                fontSize = previewFontSp,
                                fontWeight = FontWeight.Medium,
                                color = color,
                                shadow = bulletShadow,
                            ),
                            modifier = Modifier
                                .alpha(config.opacity.coerceIn(0.2f, 1f))
                                .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) },
                        )
                    }
                }
            }

            if (config.showTop) {
                Text(
                    text = "顶部弹幕示例",
                    maxLines = 1,
                    style = TextStyle(
                        fontSize = previewFontSp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (config.blockColor) Color.White else Color(0xFF86EFAC),
                        shadow = bulletShadow,
                    ),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                        .alpha(config.opacity.coerceIn(0.2f, 1f)),
                )
            }

            if (config.showBottom) {
                Text(
                    text = "底部字幕弹幕示例",
                    maxLines = 1,
                    style = TextStyle(
                        fontSize = previewFontSp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        shadow = bulletShadow,
                    ),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 26.dp)
                        .alpha(config.opacity.coerceIn(0.2f, 1f)),
                )
            }
        } else {
            Text(
                text = "弹幕已关闭",
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.55f),
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Text(
            text = "实时预览  调整参数即时生效",
            fontSize = 12.sp,
            color = Color.White.copy(alpha = 0.65f),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}
