package com.anibox.mobile.ui.library

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 发现页顶部盲盒横幅（替换原发现页趋势横幅位置）：
 * - 底层：桌面端同款主题色动态流动网格渐变（BlindBoxMeshBackground）
 * - 左边：3D 立体镀铝复合膜卡包展台（带轻盈 3D 透视呼吸摇曳 + 动态金属高光扫光 + 地面柔影）
 * - 右边：信息区（待看计数胶囊、换色按钮、标题、系列编号与「拆一包」主操作按钮）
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
    val density = LocalDensity.current
    val countLabel = when {
        unwatchedCount > 0 -> "待看 $unwatchedCount"
        totalCount > 0 -> "片库 $totalCount"
        else -> "热门池"
    }

    // 轻盈的 3D 呼吸透视倾斜与高光扫光（让卡包在横幅上呈现真实 3D 立体金属质感）
    val infinite = rememberInfiniteTransition(label = "tile_pack_3d")
    val swayRy by infinite.animateFloat(
        initialValue = -8.5f,
        targetValue = 6.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(3800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "tile_ry",
    )
    val swayRx by infinite.animateFloat(
        initialValue = 3.2f,
        targetValue = -2.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(4600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "tile_rx",
    )

    val meshColors = blindBoxTileMeshPalette(theme, palette.isDark)
    val tileBorder = if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF0F172A).copy(alpha = 0.08f)
    val pillBg = if (palette.isDark) Color.Black.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.78f)
    val pillBorder = if (palette.isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF0F172A).copy(alpha = 0.08f)
    val ctaBg = if (palette.isDark) lerp(Color.White, theme.highlight, 0.76f) else lerp(Color(0xFF16181F), theme.color, 0.88f)
    val ctaInk = if (palette.isDark) Color(0xFF101218) else Color.White

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(194.dp)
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
                .size(180.dp)
                .background(
                    Brush.radialGradient(
                        listOf(
                            theme.highlight.copy(alpha = if (palette.isDark) 0.42f else 0.36f),
                            Color.Transparent,
                        )
                    )
                ),
        )

        // 3. 左卡包 + 右信息区
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左侧 3D 卡包展台
            Box(
                modifier = Modifier
                    .width(124.dp)
                    .fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                // 底部地面柔影
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .offset(y = 2.dp)
                        .width(96.dp)
                        .height(15.dp)
                        .background(
                            Brush.radialGradient(
                                listOf(Color.Black.copy(alpha = if (palette.isDark) 0.56f else 0.32f), Color.Transparent)
                            )
                        ),
                )
                Box(
                    modifier = Modifier
                        .width(112.dp)
                        .aspectRatio(0.69f)
                        .graphicsLayer {
                            rotationY = swayRy
                            rotationX = swayRx
                            rotationZ = -2.8f
                            cameraDistance = 12f * density.density
                        }
                        .shadow(18.dp, FoilPackShape()),
                ) {
                    FoilPouchFace(
                        theme = theme,
                        tagText = theme.code,
                        compact = true,
                        glintX = -swayRy * 0.14f,
                        rotationYDeg = swayRy,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // 右侧信息区
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // 顶部：待看计数胶囊 + 换色按钮
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(pillBg)
                            .border(1.dp, pillBorder, RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = countLabel,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(30.dp)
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
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }

                // 中部：主标题与系列编号
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "片库盲盒",
                        fontSize = 21.sp,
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
                        .height(35.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(ctaBg)
                        .padding(horizontal = 18.dp),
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
