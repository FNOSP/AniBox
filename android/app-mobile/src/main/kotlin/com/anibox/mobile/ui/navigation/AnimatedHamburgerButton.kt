package com.anibox.mobile.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.launch

/**
 * 全局左上角透明悬浮动态汉堡按钮：
 * - 无圆圈背景底色、无描边，纯透明悬浮在页面安全区左上角；
 * - 严格对齐 pqoqubbw/icons 官方 `menu.tsx` 矢量路径与物理弹簧动效（三条圆角横线随抽屉进度
 *   实时平滑形变为 ×：顶线 +45° 下移、中线淡出收束、底线 -45° 上移），并附带点击脉冲呼吸微动效；
 * - 亮色图标叠加海报时仅对线条本体绘制极轻柔暗影轮廓，确保任意亮度海报下清晰锐利。
 */
@Composable
fun AnimatedHamburgerButton(
    drawerProgress: Float,
    isDark: Boolean,
    onDarkBackdrop: Boolean,
    pulseKey: Any? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val useLightIcon = isDark || onDarkBackdrop
    val strokeColor = if (useLightIcon) Color.White else Color(0xFF14161D)
    val shadowColor = if (useLightIcon) Color.Black.copy(alpha = 0.34f) else Color.White.copy(alpha = 0.45f)

    // pqoqubbw/icons align-left / menu 同源弹簧阶梯呼吸脉冲（切模式或轻点时触发）
    val middleBreath = remember { Animatable(0f) }
    val bottomBreath = remember { Animatable(0f) }

    LaunchedEffect(pulseKey) {
        if (pulseKey == null) return@LaunchedEffect
        launch {
            middleBreath.snapTo(1f)
            middleBreath.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.62f,
                    stiffness = 260f,
                ),
            )
        }
        launch {
            bottomBreath.snapTo(1f)
            bottomBreath.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.58f,
                    stiffness = 220f,
                ),
            )
        }
    }

    val p = drawerProgress.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .statusBarsPadding()
            .displayCutoutPadding()
            .padding(top = 8.dp, start = 10.dp)
            .size(42.dp)
            .glasmioPressScale(pressedScale = 0.86f)
            .semantics {
                contentDescription = if (p > 0.5f) "收起我的菜单" else "打开我的菜单"
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = {
                    AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(24.dp)) {
            val strokePx = 2.25.dp.toPx()
            val shadowOffset = 0.9.dp.toPx()

            fun DrawScope.drawHamburgerLines(
                color: Color,
                dx: Float = 0f,
                dy: Float = 0f,
                extraStroke: Float = 0f,
            ) {
                // 对齐 pqoqubbw/icons/menu.tsx 的 24×24 坐标网格：x1=4, x2=20, y=6 / 12 / 18
                val unit = size.width / 24f
                val cx = 12f * unit + dx
                val cy = 12f * unit + dy
                val leftX = 3.6f * unit + dx
                val rightX = 20.4f * unit + dx
                val yTop = 6f * unit + dy
                val yMid = 12f * unit + dy
                val yBot = 18f * unit + dy
                val shift = 6f * unit * p
                val sw = strokePx + extraStroke

                // 第 1 条线：展开时旋转 +45° 并下移至中心
                withTransform({
                    translate(left = 0f, top = shift)
                    rotate(degrees = 45f * p, pivot = Offset(cx, yTop))
                }) {
                    drawLine(
                        color = color,
                        start = Offset(leftX, yTop),
                        end = Offset(rightX, yTop),
                        strokeWidth = sw,
                        cap = StrokeCap.Round,
                    )
                }

                // 第 2 条线：收起态略短（优雅阶梯比例），展开时平滑淡出并向中心收束
                val midAlpha = (1f - p * 1.45f).coerceIn(0f, 1f)
                if (midAlpha > 0.01f) {
                    val midBreathShift = 2.4f * unit * middleBreath.value
                    val midShrink = (rightX - leftX) * 0.25f * p
                    val midEnd = (rightX - 2.6f * unit + midBreathShift - midShrink).coerceIn(leftX + 4f * unit, rightX)
                    drawLine(
                        color = color.copy(alpha = color.alpha * midAlpha),
                        start = Offset(leftX + midShrink, yMid),
                        end = Offset(midEnd, yMid),
                        strokeWidth = sw,
                        cap = StrokeCap.Round,
                    )
                }

                // 第 3 条线：展开时旋转 -45° 并上移至中心，收起态带轻微呼吸偏移
                val botBreathShift = -1.8f * unit * bottomBreath.value * (1f - p)
                val botEnd = (rightX + botBreathShift).coerceIn(leftX + 8f * unit, rightX)
                withTransform({
                    translate(left = 0f, top = -shift)
                    rotate(degrees = -45f * p, pivot = Offset(cx, yBot))
                }) {
                    drawLine(
                        color = color,
                        start = Offset(leftX, yBot),
                        end = Offset(botEnd, yBot),
                        strokeWidth = sw,
                        cap = StrokeCap.Round,
                    )
                }
            }

            // 极轻柔轮廓暗影（无圆圈底色，仅保线条在复杂海报前景上锐利可见）
            drawHamburgerLines(
                color = shadowColor,
                dx = 0f,
                dy = shadowOffset,
                extraStroke = 0.6.dp.toPx(),
            )
            // 前景主体线条
            drawHamburgerLines(color = strokeColor)
        }
    }
}
