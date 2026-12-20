package com.anibox.mobile.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.launch

/**
 * 全站统一 Apple 液态玻璃二次确认弹窗：
 * - 用于退出应用、退出各平台账号等不可直接撤销或影响当前状态的操作；
 * - 同心圆角（外 24dp / 按钮全胶囊），支持危险操作语义色（Radix Red）与返回键取消。
 */
@Composable
fun LiquidConfirmDialog(
    title: String,
    message: String,
    confirmText: String = "确认",
    cancelText: String = "取消",
    destructive: Boolean = false,
    busy: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val isDark = palette.isDark
    val scale = remember { Animatable(0.92f) }
    val alpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        launch { alpha.animateTo(1f, tween(200, easing = FastOutSlowInEasing)) }
        launch { scale.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = 420f)) }
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !busy,
            dismissOnClickOutside = !busy,
        ),
    ) {
        BackHandler(enabled = !busy, onBack = onDismiss)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = (if (isDark) 0.56f else 0.34f) * alpha.value))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !busy,
                    onClick = onDismiss,
                )
                .padding(horizontal = 28.dp),
            contentAlignment = Alignment.Center,
        ) {
            val outerShape = RoundedCornerShape(24.dp)
            val panelBg = if (isDark) {
                Brush.verticalGradient(
                    listOf(
                        Color(0xF0222A3A),
                        Color(0xF219202E),
                    )
                )
            } else {
                Brush.verticalGradient(
                    listOf(
                        Color(0xF7FFFFFF),
                        Color(0xF5F2F6FC),
                    )
                )
            }
            val borderColor = if (isDark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.88f)
            val outerRing = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFF151B26).copy(alpha = 0.08f)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 328.dp)
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                        this.alpha = alpha.value
                    }
                    .clip(outerShape)
                    .background(panelBg)
                    .border(0.8.dp, borderColor, outerShape)
                    .border(0.5.dp, outerRing, outerShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(horizontal = 22.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = message,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                    color = palette.text2,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 8.dp),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val pillShape = RoundedCornerShape(999.dp)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .glasmioPressScale(0.97f)
                            .clip(pillShape)
                            .background(
                                if (isDark) Color.White.copy(alpha = 0.10f) else Color(0xFF151B26).copy(alpha = 0.07f)
                            )
                            .clickable(enabled = !busy, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = cancelText,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text1,
                        )
                    }

                    val confirmBg = if (destructive) palette.danger else palette.primary
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .glasmioPressScale(0.97f)
                            .clip(pillShape)
                            .background(if (busy) confirmBg.copy(alpha = 0.6f) else confirmBg)
                            .clickable(enabled = !busy, onClick = onConfirm),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = confirmText,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}
