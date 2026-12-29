package com.anibox.mobile.ui.profile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to pageBg.copy(alpha = 0.78f),
                        0.72f to pageBg.copy(alpha = 0.56f),
                        1.0f to Color.Transparent,
                    ),
                ),
            )
            .statusBarsPadding()
            .padding(
                start = layout.centeredHorizontalPadding(820),
                end = layout.centeredHorizontalPadding(820),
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
            val hamburgerAvoidPad = if (layout.useNavigationRail) 0.dp else 48.dp
            val collapsedStartX = 52.dp + hamburgerAvoidPad

            // 1. 左侧「我的」标题（避让全局左上角汉堡切换按钮）
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = hamburgerAvoidPad)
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

            // 1.5 右上角最显眼位置：Design by 彩奈 液态玻璃品牌署名徽章（收起时随搜索框滑入平滑淡出让位）
            val creditAlpha = (1f - p * 2.2f).coerceIn(0f, 1f)
            if (creditAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .height(topRowHeight),
                    contentAlignment = Alignment.CenterEnd,
                ) {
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

            // 2. 同一枚大搜索框：从第 2 行全宽平滑收起到「我的」右侧同一行
            val barX = lerp(0.dp, collapsedStartX, p)
            val barY = lerp(topRowHeight + gapExpanded, (topRowHeight - collapsedBarHeight) / 2, p)
            val barWidth = lerp(availWidth, (availWidth - collapsedStartX).coerceAtLeast(160.dp), p)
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
