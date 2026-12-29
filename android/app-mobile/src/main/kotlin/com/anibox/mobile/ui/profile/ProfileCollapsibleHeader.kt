package com.anibox.mobile.ui.profile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 「我的」页可折叠悬浮顶栏（对齐发现页 DiscoverCollapsibleHeader 连续形变）：
 * - 展开态：第 1 行「我的」大标题 + 第 2 行全宽大搜索框；
 * - 收起态：同一枚大搜索框沿阻尼弹簧轨迹平滑上移并缩宽嵌入「我的」右侧同一行，始终保持为完整搜索框。
 */
@Composable
internal fun ProfileCollapsibleHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    collapsed: Boolean,
    pageBg: Color,
    drawerMode: Boolean = false,
    onCloseDrawer: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current

    val p by animateFloatAsState(
        targetValue = if (collapsed) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.86f,
            stiffness = 380f,
        ),
        label = "profile_header_collapse",
    )

    val topRowHeight = 40.dp
    val expandedBarHeight = 44.dp
    val collapsedBarHeight = 36.dp
    val gapExpanded = 10.dp
    val totalHeight = lerp(topRowHeight + gapExpanded + expandedBarHeight, topRowHeight, p)

    val headerBgAlpha = if (drawerMode) p else 1f

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to pageBg.copy(alpha = 0.78f * headerBgAlpha),
                        0.72f to pageBg.copy(alpha = 0.56f * headerBgAlpha),
                        1.0f to Color.Transparent,
                    ),
                ),
            )
            .statusBarsPadding()
            .padding(
                start = if (drawerMode) 14.dp else layout.centeredHorizontalPadding(820),
                end = if (drawerMode) 12.dp else layout.centeredHorizontalPadding(820),
                top = 8.dp,
                bottom = 10.dp,
            ),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(totalHeight),
        ) {
            val availWidth = maxWidth
            val titleFontSize = (22f + (19f - 22f) * p).sp
            val collapsedStartX = 52.dp

            // 1. 左侧「我的」标题
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .height(topRowHeight),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = "我的",
                    fontSize = titleFontSize,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                    maxLines = 1,
                )
            }

            // 1.5 右上角：抽屉模式下展示极简液态玻璃收起钮；独立页模式下展示 Design by 彩奈 品牌署名
            val creditAlpha = (1f - p * 2.2f).coerceIn(0f, 1f)
            if (creditAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .height(topRowHeight),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    if (drawerMode && onCloseDrawer != null) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .graphicsLayer {
                                    alpha = creditAlpha
                                    val sc = 0.90f + 0.10f * creditAlpha
                                    scaleX = sc
                                    scaleY = sc
                                }
                                .glasmioPressScale(pressedScale = 0.90f)
                                .clip(CircleShape)
                                .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark, strong = true)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = onCloseDrawer,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                contentDescription = "收起我的菜单",
                                tint = palette.text0,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .graphicsLayer {
                                    alpha = creditAlpha
                                    val sc = 0.92f + 0.08f * creditAlpha
                                    scaleX = sc
                                    scaleY = sc
                                }
                                .clip(RoundedCornerShape(999.dp))
                                .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark, strong = true)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = palette.text0,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = "Design by 彩奈",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // 2. 同一枚大搜索框：从第 2 行全宽平滑收起到「我的」右侧同一行
            val barX = lerp(0.dp, collapsedStartX, p)
            val barY = lerp(topRowHeight + gapExpanded, (topRowHeight - collapsedBarHeight) / 2, p)
            val barWidth = lerp(availWidth, (availWidth - collapsedStartX).coerceAtLeast(140.dp), p)
            val barHeight = lerp(expandedBarHeight, collapsedBarHeight, p)

            SettingsSearchBar(
                query = query,
                onQueryChange = onQueryChange,
                placeholder = "搜索设置项",
                height = barHeight,
                modifier = Modifier
                    .offset(x = barX, y = barY)
                    .width(barWidth),
            )
        }
    }
}
