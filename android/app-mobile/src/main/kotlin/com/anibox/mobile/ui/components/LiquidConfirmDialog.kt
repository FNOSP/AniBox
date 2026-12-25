package com.anibox.mobile.ui.components

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 挂在 AppShell 顶层的磨砂确认弹窗宿主，直接复用主界面 GraphicsLayer 实现
 * 与底部导航栏完全一致的真·实时 GPU 磨砂玻璃效果（避免独立 Dialog 窗口无法采样背景）。
 */
data class ConfirmDialogRequest(
    val id: Any,
    val title: String,
    val message: String,
    val confirmText: String,
    val cancelText: String,
    val destructive: Boolean,
    val busy: Boolean,
    val onConfirm: () -> Unit,
    val onDismiss: () -> Unit,
)

@Stable
class ConfirmDialogHostState {
    var activeRequest by mutableStateOf<ConfirmDialogRequest?>(null)
        private set

    fun show(request: ConfirmDialogRequest) {
        activeRequest = request
    }

    fun hide(id: Any) {
        if (activeRequest?.id == id) {
            activeRequest = null
        }
    }
}

val LocalConfirmDialogHost = compositionLocalOf<ConfirmDialogHostState?> { null }

/**
 * 全站统一磨砂玻璃二次确认弹窗（视觉参数与底部导航栏 BottomNavBar 一一对齐）：
 * - 在 AppShell 顶层宿主内自动走同窗口实时 GPU BlurEffect(28f) 磨砂层；
 * - 处于独立原生 Dialog 内或旧版 Android 时平滑降级为半透明磨砂底色。
 */
@Composable
fun LiquidConfirmDialog(
    title: String,
    message: String,
    confirmText: String = "确认",
    cancelText: String = "取消",
    destructive: Boolean = false,
    busy: Boolean = false,
    backdropLayer: GraphicsLayer? = null,
    backdropOriginInRoot: Offset = Offset.Zero,
    useOverlayHost: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val host = LocalConfirmDialogHost.current
    if (useOverlayHost && host != null && backdropLayer == null) {
        val id = remember { Any() }
        val req = ConfirmDialogRequest(
            id = id,
            title = title,
            message = message,
            confirmText = confirmText,
            cancelText = cancelText,
            destructive = destructive,
            busy = busy,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
        LaunchedEffect(req) {
            host.show(req)
        }
        DisposableEffect(id) {
            onDispose {
                host.hide(id)
            }
        }
        return
    }

    if (backdropLayer != null) {
        FrostedConfirmOverlay(
            title = title,
            message = message,
            confirmText = confirmText,
            cancelText = cancelText,
            destructive = destructive,
            busy = busy,
            backdropLayer = backdropLayer,
            backdropOriginInRoot = backdropOriginInRoot,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
    } else {
        Dialog(
            onDismissRequest = { if (!busy) onDismiss() },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = !busy,
                dismissOnClickOutside = !busy,
            ),
        ) {
            FrostedConfirmOverlay(
                title = title,
                message = message,
                confirmText = confirmText,
                cancelText = cancelText,
                destructive = destructive,
                busy = busy,
                backdropLayer = null,
                backdropOriginInRoot = Offset.Zero,
                onConfirm = onConfirm,
                onDismiss = onDismiss,
            )
        }
    }
}

/**
 * 挂在 AppShell 顶层的磨砂确认弹窗渲染槽。
 */
@Composable
fun ConfirmDialogHostOverlay(
    hostState: ConfirmDialogHostState,
    backdropLayer: GraphicsLayer?,
    backdropOriginInRoot: Offset,
) {
    var lastRequest by remember { mutableStateOf<ConfirmDialogRequest?>(null) }
    val active = hostState.activeRequest
    if (active != null) {
        lastRequest = active
    }
    AnimatedVisibility(
        visible = active != null,
        enter = fadeIn(tween(200, easing = FastOutSlowInEasing)) +
            scaleIn(
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
                initialScale = 0.93f,
            ),
        exit = fadeOut(tween(160)) +
            scaleOut(
                animationSpec = tween(160),
                targetScale = 0.95f,
            ),
    ) {
        val req = active ?: lastRequest
        if (req != null) {
            FrostedConfirmOverlay(
                title = req.title,
                message = req.message,
                confirmText = req.confirmText,
                cancelText = req.cancelText,
                destructive = req.destructive,
                busy = req.busy,
                backdropLayer = backdropLayer,
                backdropOriginInRoot = backdropOriginInRoot,
                onConfirm = req.onConfirm,
                onDismiss = req.onDismiss,
            )
        }
    }
}

@Composable
private fun FrostedConfirmOverlay(
    title: String,
    message: String,
    confirmText: String,
    cancelText: String,
    destructive: Boolean,
    busy: Boolean,
    backdropLayer: GraphicsLayer?,
    backdropOriginInRoot: Offset,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val isDark = palette.isDark
    val hasRealtimeBlur = backdropLayer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val cardMaxWidth = if (layout.isTablet) 384.dp else 328.dp
    var cardOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    BackHandler(enabled = !busy, onBack = onDismiss)

    // 高可读磨砂玻璃底色：保留实时 GPU 模糊折射层次的同时杜绝底层文字/海报穿透
    val glassFill = if (isDark) {
        if (hasRealtimeBlur) Color(0xCC161B26) else Color(0xF4171C28)
    } else {
        if (hasRealtimeBlur) Color(0xE4F7F9FC) else Color(0xFAF8FAFD)
    }
    val topHighlight = if (isDark) Color.White.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.94f)
    val innerStroke = if (isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.09f)
    val cancelFill = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f)
    val cancelHighlight = if (isDark) Color.White.copy(alpha = 0.40f) else Color.White.copy(alpha = 0.85f)
    val cancelStroke = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.06f)

    val outerRadius = 26.dp
    val outerShape = RoundedCornerShape(outerRadius)
    val pillShape = RoundedCornerShape(999.dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (isDark) 0.42f else 0.22f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !busy,
                onClick = onDismiss,
            )
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = cardMaxWidth)
                .fillMaxWidth()
                .onGloballyPositioned { cardOriginInRoot = it.positionInRoot() }
                .clip(outerShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            // 底层 1：实时采样并 GPU 模糊弹窗正后方真实画面（与底部导航栏一致）
            if (hasRealtimeBlur && backdropLayer != null) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            clip = true
                            shape = outerShape
                            renderEffect = BlurEffect(
                                radiusX = 28f,
                                radiusY = 28f,
                                edgeTreatment = TileMode.Clamp,
                            )
                        }
                        .drawBehind {
                            val dx = backdropOriginInRoot.x - cardOriginInRoot.x
                            val dy = backdropOriginInRoot.y - cardOriginInRoot.y
                            translate(left = dx, top = dy) {
                                drawLayer(backdropLayer)
                            }
                        },
                )
            }

            // 底层 2：通透中性磨砂底色 + 顶部 45° 内高光 + 极细内描边（无外投影）
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(glassFill)
                    .drawWithContent {
                        drawContent()
                        val r = outerRadius.toPx()
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                0f to topHighlight,
                                0.36f to Color.Transparent,
                                0.85f to Color.Transparent,
                                1f to topHighlight.copy(alpha = if (isDark) 0.14f else 0.40f),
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
                    },
            )

            // 顶层：文案与操作按钮
            Column(
                modifier = Modifier
                    .fillMaxWidth()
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
                    color = if (isDark) Color.White.copy(alpha = 0.78f) else Color(0xFF2B313C),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 8.dp),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .glasmioPressScale(0.97f)
                            .clip(pillShape)
                            .background(cancelFill)
                            .drawWithContent {
                                drawContent()
                                val r = size.height / 2f
                                drawRoundRect(
                                    brush = Brush.verticalGradient(
                                        0f to cancelHighlight,
                                        0.45f to Color.Transparent,
                                    ),
                                    topLeft = Offset(0.5f, 0.5f),
                                    size = Size(size.width - 1f, size.height - 1f),
                                    cornerRadius = CornerRadius(r, r),
                                    style = Stroke(width = 1.dp.toPx()),
                                )
                            }
                            .border(0.8.dp, cancelStroke, pillShape)
                            .clickable(enabled = !busy, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = cancelText,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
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
