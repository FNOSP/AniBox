package com.anibox.mobile.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 发现页顶部盲盒横幅（替换原发现页趋势横幅位置）：
 * - 底层：桌面端同款主题色动态流动网格渐变（BlindBoxMeshBackground）
 * - 左边：立体镀铝复合膜卡包展台（锯齿牙边 + V 型易撕口 + 6 层活体小怪物 + 柔光投影）
 * - 右边：信息区（标题、待看计数胶囊、换色按钮、系列标识与「拆一包」主操作按钮）
 */
@Composable
fun BlindBoxPackCard(
    theme: BlindBoxPackTheme,
    unwatchedCount: Int,
    totalCount: Int,
    onCycleTheme: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val countLabel = when {
        unwatchedCount > 0 -> "待看 $unwatchedCount"
        totalCount > 0 -> "片库 $totalCount"
        else -> "热门池"
    }

    val meshColors = blindBoxTileMeshPalette(theme, palette.isDark)
    val tileBorder = if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF0F172A).copy(alpha = 0.08f)
    val pillBg = if (palette.isDark) Color.Black.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.72f)
    val pillBorder = if (palette.isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF0F172A).copy(alpha = 0.08f)
    val ctaBg = if (palette.isDark) lerp(Color.White, theme.highlight, 0.76f) else lerp(Color(0xFF16181F), theme.color, 0.86f)
    val ctaInk = if (palette.isDark) Color(0xFF101218) else Color.White

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(186.dp)
            .clip(RoundedCornerShape(20.dp))
            .border(1.dp, tileBorder, RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen),
    ) {
        // 1. 桌面端同款主题色动态网格渐变流动底板
        BlindBoxMeshBackground(
            colors = meshColors,
            darkScrimAlpha = if (palette.isDark) 0.14f else 0f,
            active = true,
            modifier = Modifier.fillMaxSize(),
        )

        // 2. 左侧卡包背后的柔光背衬
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 8.dp)
                .size(168.dp)
                .background(
                    Brush.radialGradient(
                        listOf(
                            theme.highlight.copy(alpha = if (palette.isDark) 0.36f else 0.30f),
                            Color.Transparent,
                        )
                    )
                ),
        )

        // 3. 左卡包 + 右信息区
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左侧卡包展台
            Box(
                modifier = Modifier
                    .width(116.dp)
                    .fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                // 底部地面柔影
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .offset(y = 2.dp)
                        .width(88.dp)
                        .height(14.dp)
                        .background(
                            Brush.radialGradient(
                                listOf(Color.Black.copy(alpha = if (palette.isDark) 0.52f else 0.28f), Color.Transparent)
                            )
                        ),
                )
                Box(
                    modifier = Modifier
                        .width(102.dp)
                        .aspectRatio(0.69f)
                        .rotate(-3.5f)
                        .shadow(16.dp, FoilPackShape()),
                ) {
                    FoilPouchFace(
                        theme = theme,
                        tagText = theme.code,
                        orbSize = 44.dp,
                        compact = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // 右侧信息区
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(vertical = 2.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // 顶部：片库盲盒 + 计数胶囊 + 换色按钮
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(pillBg)
                                .border(1.dp, pillBorder, RoundedCornerShape(999.dp))
                                .padding(horizontal = 9.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = countLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(pillBg)
                            .border(1.dp, pillBorder, CircleShape)
                            .clickable(onClick = onCycleTheme),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Palette,
                            contentDescription = "切换卡包主题",
                            tint = palette.text0,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }

                // 中部：主标题与系列编号
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "片库盲盒",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = palette.text0,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${theme.name} ${theme.code}  5 张典藏卡",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // 底部：拆一包 CTA 胶囊按钮
                Row(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(ctaBg)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = ctaInk,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "拆一包",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = ctaInk,
                    )
                }
            }
        }
    }
}
