package com.anibox.mobile.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.AppContentMode
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.components.IconMotionStyle
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.glasmioPressScale

private data class ModePickerOption(
    val mode: AppContentMode,
    val label: String,
    val icon: ImageVector,
)

private val MODE_PICKER_OPTIONS = listOf(
    ModePickerOption(AppContentMode.VIDEO, "影视", Icons.Rounded.Movie),
    ModePickerOption(AppContentMode.MUSIC, "音乐", Icons.Rounded.MusicNote),
    ModePickerOption(AppContentMode.NOVEL, "小说", Icons.Rounded.AutoStories),
)

/**
 * 底部/顶栏切换按钮点击后弹出的 Apple 液态玻璃三态模式切换悬浮胶囊（影视 | 音乐 | 小说）：
 * - 紧贴底部导航胶囊正上方弹簧弹出（平板顶部胶囊则紧贴下方弹出）；
 * - 带阻尼弹簧高亮滑块与 pqoqubbw 同源图标微动效，一步直达目标内容空间。
 */
@Composable
fun ModeSwitcherPopover(
    visible: Boolean,
    currentMode: AppContentMode,
    isDark: Boolean,
    anchorOrigin: Offset,
    alignment: Alignment = Alignment.BottomCenter,
    bottomPadding: Dp = 82.dp,
    topPadding: Dp = 0.dp,
    onSelectMode: (AppContentMode, Offset) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    BackHandler(enabled = visible, onBack = onDismiss)

    val fromBottom = alignment == Alignment.BottomCenter

    Box(modifier = Modifier.fillMaxSize()) {
        // 透明点击拦截层（不压暗全屏，保持极简轻量气泡感）
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(140)),
            exit = fadeOut(tween(120)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = if (isDark) 0.16f else 0.06f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(160)) +
                scaleIn(
                    initialScale = 0.86f,
                    transformOrigin = TransformOrigin(0.5f, if (fromBottom) 1f else 0f),
                    animationSpec = spring(
                        dampingRatio = 0.74f,
                        stiffness = 460f,
                    ),
                ) +
                slideInVertically(
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f),
                ) { if (fromBottom) it / 3 else -it / 3 },
            exit = fadeOut(tween(120)) +
                scaleOut(
                    targetScale = 0.90f,
                    transformOrigin = TransformOrigin(0.5f, if (fromBottom) 1f else 0f),
                    animationSpec = tween(130),
                ) +
                slideOutVertically(tween(130)) { if (fromBottom) it / 4 else -it / 4 },
            modifier = Modifier
                .align(alignment)
                .then(if (fromBottom) Modifier.navigationBarsPadding() else Modifier)
                .padding(bottom = bottomPadding, top = topPadding, start = 16.dp, end = 16.dp),
        ) {
            val capsuleShape = RoundedCornerShape(AniBoxRadius.pill)
            val shellFill = if (isDark) Color(0xE6181C24) else Color(0xF2F7F8FC)
            val topHighlight = if (isDark) Color.White.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.96f)
            val innerStroke = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.07f)
            val activePillBg = if (isDark) Color.White.copy(alpha = 0.20f) else Color.White
            val activeFg = if (isDark) Color.White else Color(0xFF11141C)
            val inactiveFg = if (isDark) Color.White.copy(alpha = 0.68f) else Color(0xFF5A6272)

            val activeIndex = MODE_PICKER_OPTIONS.indexOfFirst { it.mode == currentMode }.coerceAtLeast(0)

            BoxWithConstraints(
                modifier = Modifier
                    .width(268.dp)
                    .height(50.dp)
                    .shadow(
                        elevation = if (isDark) 20.dp else 14.dp,
                        shape = capsuleShape,
                        ambientColor = Color.Black.copy(alpha = if (isDark) 0.48f else 0.16f),
                        spotColor = Color.Black.copy(alpha = if (isDark) 0.48f else 0.16f),
                    )
                    .clip(capsuleShape)
                    .background(shellFill)
                    .drawWithContent {
                        drawContent()
                        val r = size.height / 2f
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                0f to topHighlight,
                                0.45f to Color.Transparent,
                                1f to topHighlight.copy(alpha = if (isDark) 0.12f else 0.36f),
                            ),
                            topLeft = Offset(0.5f, 0.5f),
                            size = Size(size.width - 1f, size.height - 1f),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = 1.dp.toPx()),
                        )
                        drawRoundRect(
                            color = innerStroke,
                            topLeft = Offset(0.5f, 0.5f),
                            size = Size(size.width - 1f, size.height - 1f),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = 0.8.dp.toPx()),
                        )
                    }
                    .padding(4.dp),
            ) {
                val segWidth = maxWidth / MODE_PICKER_OPTIONS.size
                val indicatorOffset by animateDpAsState(
                    targetValue = segWidth * activeIndex,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                    label = "mode_picker_indicator",
                )

                // 滑动选中玻璃药丸
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(segWidth)
                        .fillMaxHeight()
                        .shadow(
                            elevation = if (isDark) 0.dp else 4.dp,
                            shape = capsuleShape,
                            ambientColor = Color.Black.copy(alpha = 0.10f),
                            spotColor = Color.Black.copy(alpha = 0.10f),
                        )
                        .clip(capsuleShape)
                        .background(activePillBg)
                        .border(
                            width = 0.7.dp,
                            color = if (isDark) Color.White.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.04f),
                            shape = capsuleShape,
                        ),
                )

                Row(modifier = Modifier.fillMaxSize()) {
                    MODE_PICKER_OPTIONS.forEach { opt ->
                        val selected = opt.mode == currentMode
                        val tint by animateColorAsState(
                            targetValue = if (selected) activeFg else inactiveFg,
                            animationSpec = tween(160),
                            label = "mode_opt_tint_${opt.mode.name}",
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .glasmioPressScale(pressedScale = 0.94f)
                                .clip(capsuleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {
                                        AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                        onDismiss()
                                        if (opt.mode != currentMode) {
                                            onSelectMode(opt.mode, anchorOrigin)
                                        }
                                    },
                                ),
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AniBoxAnimatedIcon(
                                imageVector = opt.icon,
                                contentDescription = opt.label,
                                tint = tint,
                                triggerKey = if (selected) opt.mode else false,
                                style = IconMotionStyle.BOUNCE,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = opt.label,
                                fontSize = 13.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = tint,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
