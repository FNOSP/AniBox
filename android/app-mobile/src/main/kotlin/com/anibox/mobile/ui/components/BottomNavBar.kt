package com.anibox.mobile.ui.components

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius

enum class MainTab(
    val label: String,
    val icon: ImageVector,
) {
    HOME("首页", Icons.Rounded.Home),
    DISCOVER("发现", Icons.Rounded.Search),
    PROFILE("我的", Icons.Rounded.Person),
}

/**
 * 酷安 16.7.4 同款悬浮液态玻璃 Tab 栏：
 * - Android 12+ (API 31+) 使用 Compose GraphicsLayer + GPU BlurEffect 实时采样模糊底层海报/文字；
 * - 无外投影，依靠顶部内高光 + 极细内描边交代玻璃厚度；
 * - 下滑自动收拢为 38dp 居中折点圆按钮（顶横线 + 向上尖角），点击回到顶部并弹性展开。
 */
@Composable
fun BottomNavBar(
    currentTab: MainTab,
    onSelect: (MainTab) -> Unit,
    collapsed: Boolean = false,
    backdropLayer: GraphicsLayer? = null,
    backdropOriginInRoot: Offset = Offset.Zero,
    onExpand: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val isDark = palette.isDark
    val hasRealtimeBlur = backdropLayer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val slotWidth = 66.dp
    val innerPadding = 5.dp
    val barHeight = 54.dp
    val collapsedSize = 46.dp
    val tabCount = MainTab.entries.size
    val expandedWidth = slotWidth * tabCount + innerPadding * 2

    val containerWidth by animateDpAsState(
        targetValue = if (collapsed) collapsedSize else expandedWidth,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = 420f,
        ),
        label = "coolapk_tab_width",
    )
    val containerHeight by animateDpAsState(
        targetValue = if (collapsed) collapsedSize else barHeight,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = 420f,
        ),
        label = "coolapk_tab_height",
    )

    val expandedAlpha by animateFloatAsState(
        targetValue = if (collapsed) 0f else 1f,
        animationSpec = tween(durationMillis = if (collapsed) 120 else 180),
        label = "coolapk_tab_expanded_alpha",
    )
    val collapsedAlpha by animateFloatAsState(
        targetValue = if (collapsed) 1f else 0f,
        animationSpec = tween(durationMillis = if (collapsed) 180 else 100),
        label = "coolapk_tab_collapsed_alpha",
    )

    val selectedIndex = MainTab.entries.indexOf(currentTab).coerceAtLeast(0)
    val indicatorOffsetX by animateDpAsState(
        targetValue = slotWidth * selectedIndex,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = 420f,
        ),
        label = "coolapk_tab_ind",
    )

    // 有真·实时模糊时 tint 更通透（真正像液态玻璃）；低版本自动补足底色
    val targetBarFill = if (isDark) {
        if (hasRealtimeBlur) {
            if (collapsed) Color(0x9E232730) else Color(0x5E181B22)
        } else {
            if (collapsed) Color(0xE0232730) else Color(0x8A1A1D24)
        }
    } else {
        if (hasRealtimeBlur) {
            if (collapsed) Color(0xA6F2F3F6) else Color(0x6EF7F8FA)
        } else {
            if (collapsed) Color(0xEDF2F3F6) else Color(0xA6F4F5F7)
        }
    }
    val barFill by animateColorAsState(targetBarFill, tween(180), label = "coolapk_bar_fill")
    val barTopHighlight = if (isDark) Color.White.copy(alpha = 0.48f) else Color.White.copy(alpha = 0.94f)
    val barInnerStroke = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.07f)

    val pillFill = if (isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.08f)
    val pillTopHighlight = if (isDark) Color.White.copy(alpha = 0.58f) else Color.White.copy(alpha = 0.92f)
    val pillInnerStroke = if (isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.06f)

    val activeIconTint = if (isDark) Color(0xFFB5BFCF) else Color(0xFF9EA5B2)
    var barOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(containerWidth)
                .height(containerHeight)
                .onGloballyPositioned { barOriginInRoot = it.positionInRoot() }
                .clip(RoundedCornerShape(AniBoxRadius.pill)),
        ) {
            // 底层 1：实时采集并 GPU 模糊胶囊正背后那一小块真实画面（液态玻璃核心）
            if (hasRealtimeBlur) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            clip = true
                            shape = RoundedCornerShape(AniBoxRadius.pill)
                            renderEffect = BlurEffect(
                                radiusX = 28f,
                                radiusY = 28f,
                                edgeTreatment = TileMode.Clamp,
                            )
                        }
                        .drawBehind {
                            val dx = backdropOriginInRoot.x - barOriginInRoot.x
                            val dy = backdropOriginInRoot.y - barOriginInRoot.y
                            translate(left = dx, top = dy) {
                                drawLayer(backdropLayer)
                            }
                        },
                )
            }

            // 底层 2：通透中性玻璃染色层 + 顶部 45° 内高光 + 极细内描边（无外投影）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(barFill)
                    .drawWithContent {
                        drawContent()
                        val r = size.height / 2f
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                0f to barTopHighlight,
                                0.40f to Color.Transparent,
                                0.85f to Color.Transparent,
                                1f to barTopHighlight.copy(alpha = if (isDark) 0.14f else 0.42f),
                            ),
                            topLeft = Offset(0.5f, 0.5f),
                            size = Size(size.width - 1f, size.height - 1f),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = 1.dp.toPx()),
                        )
                        drawRoundRect(
                            color = barInnerStroke,
                            topLeft = Offset(0.5f, 0.5f),
                            size = Size(size.width - 1f, size.height - 1f),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = 0.8.dp.toPx()),
                        )
                    },
            )

            // 展开态：完整三格 Tab + 弹簧药丸滑块
            if (!collapsed || expandedAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .alpha(expandedAlpha),
                ) {
                    Box(
                        modifier = Modifier
                            .offset(x = indicatorOffsetX)
                            .width(slotWidth)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(AniBoxRadius.pill))
                            .background(pillFill)
                            .drawWithContent {
                                drawContent()
                                val r = size.height / 2f
                                drawRoundRect(
                                    brush = Brush.verticalGradient(
                                        0f to pillTopHighlight,
                                        0.45f to Color.Transparent,
                                    ),
                                    topLeft = Offset(0.5f, 0.5f),
                                    size = Size(size.width - 1f, size.height - 1f),
                                    cornerRadius = CornerRadius(r, r),
                                    style = Stroke(width = 1.dp.toPx()),
                                )
                            }
                            .border(0.8.dp, pillInnerStroke, RoundedCornerShape(AniBoxRadius.pill)),
                    )

                    Row(modifier = Modifier.fillMaxSize()) {
                        MainTab.entries.forEach { tab ->
                            val selected = tab == currentTab
                            val targetTint = if (isDark) {
                                if (selected) Color.White else Color.White.copy(alpha = 0.82f)
                            } else {
                                if (selected) Color.Black else Color.Black.copy(alpha = 0.68f)
                            }
                            val tint by animateColorAsState(targetTint, tween(160), label = "tab_tint")
                            val scale by animateFloatAsState(
                                targetValue = if (selected) 1f else 0.92f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                                label = "tab_icon_pop",
                            )

                            Box(
                                modifier = Modifier
                                    .width(slotWidth)
                                    .fillMaxHeight()
                                    .clickable(
                                        enabled = !collapsed,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = { onSelect(tab) },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    tint = tint,
                                    modifier = Modifier
                                        .size(25.dp)
                                        .graphicsLayer {
                                            scaleX = scale
                                            scaleY = scale
                                        },
                                )
                            }
                        }
                    }
                }
            }

            // 收起态：复刻酷安小圆按钮（38dp，顶横线 + 向上尖角，点击回顶并展开）
            if (collapsed || collapsedAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(collapsedAlpha)
                        .clickable(
                            enabled = collapsed,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onExpand,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.size(16.dp)) {
                        val sw = 1.8.dp.toPx()
                        drawLine(
                            color = activeIconTint,
                            start = Offset(size.width * 0.16f, size.height * 0.22f),
                            end = Offset(size.width * 0.84f, size.height * 0.22f),
                            strokeWidth = sw,
                            cap = StrokeCap.Round,
                        )
                        val chevron = Path().apply {
                            moveTo(size.width * 0.18f, size.height * 0.72f)
                            lineTo(size.width * 0.50f, size.height * 0.44f)
                            lineTo(size.width * 0.82f, size.height * 0.72f)
                        }
                        drawPath(
                            path = chevron,
                            color = activeIconTint,
                            style = Stroke(
                                width = sw,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                        )
                    }
                }
            }
        }
    }
}
