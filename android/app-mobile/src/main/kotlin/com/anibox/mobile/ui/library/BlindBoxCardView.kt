package com.anibox.mobile.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import java.util.Locale
import kotlin.math.abs

/**
 * 1:1 复刻桌面端 60-blindbox-pack.css:962-1371 双面 3D 典藏影视卡：
 * - 背面：深蓝玄色玑镂纹（双框、切角、双同心圆、交叉椭圆、八角星芒、中央菱形徽章）+ 稀有度外发光
 * - 正面：全幅海报内窗 + 浮于底部的半透明浅色玻璃铭牌（占底 21%）+ 渐变状态徽标 + 全息光泽 + 清漆高光倒角
 */
@Composable
fun BlindBoxCardView(
    session: FnSession?,
    repository: FnMediaRepository?,
    entry: BlindBoxCardEntry,
    flipDeg: Float,
    tiltX: Float = 0f,
    tiltY: Float = 0f,
    holoPhase: Float = 0f,
    modifier: Modifier = Modifier,
) {
    val showingFront = flipDeg <= 90f
    val rarity = entry.rarity
    val cornerRadius = 15.dp

    Box(
        modifier = modifier
            .aspectRatio(1f / 1.4f)
            .shadow(
                elevation = if (rarity.rank >= 4) 20.dp else 14.dp,
                shape = RoundedCornerShape(cornerRadius),
                ambientColor = rarity.auraColor,
                spotColor = rarity.auraColor,
            )
            .clip(RoundedCornerShape(cornerRadius)),
    ) {
        if (!showingFront) {
            BlindBoxCardBack(
                rarity = rarity,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { rotationY = 180f },
            )
        } else {
            BlindBoxCardFront(
                session = session,
                repository = repository,
                entry = entry,
                tiltX = tiltX,
                tiltY = tiltY,
                holoPhase = holoPhase,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun BlindBoxCardBack(
    rarity: BlindBoxRarity,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (rarity.rank >= 2) {
        rarity.auraColor.copy(alpha = 0.88f)
    } else {
        Color(0x52E4D3A8)
    }
    val ink = Color(0xFFECDEBA)

    Box(
        modifier = modifier
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF171C34), Color(0xFF0B0E1D), Color(0xFF14172B))
                )
            )
            .border(if (rarity.rank >= 4) 2.dp else 1.5.dp, borderColor, RoundedCornerShape(15.dp)),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val sx = size.width / 200f
            val sy = size.height / 280f
            val cx = 100f * sx
            val cy = 132f * sy

            drawRoundRect(
                color = ink.copy(alpha = 0.26f),
                topLeft = Offset(14f * sx, 14f * sy),
                size = Size(172f * sx, 252f * sy),
                cornerRadius = CornerRadius(10f * sx, 10f * sy),
                style = Stroke(width = 1.1f),
            )
            drawRoundRect(
                color = ink.copy(alpha = 0.14f),
                topLeft = Offset(20f * sx, 20f * sy),
                size = Size(160f * sx, 240f * sy),
                cornerRadius = CornerRadius(7f * sx, 7f * sy),
                style = Stroke(width = 0.9f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))),
            )

            val corners = listOf(
                Offset(14f * sx, 34f * sy) to Offset(34f * sx, 14f * sy),
                Offset(166f * sx, 14f * sy) to Offset(186f * sx, 34f * sy),
                Offset(14f * sx, 246f * sy) to Offset(34f * sx, 266f * sy),
                Offset(166f * sx, 266f * sy) to Offset(186f * sx, 246f * sy),
            )
            corners.forEach { (a, b) ->
                drawLine(ink.copy(alpha = 0.34f), a, b, strokeWidth = 1.1f)
            }

            drawCircle(
                color = ink.copy(alpha = 0.18f),
                radius = 64f * sx,
                center = Offset(cx, cy),
                style = Stroke(width = 0.9f),
            )
            drawCircle(
                color = ink.copy(alpha = 0.28f),
                radius = 53f * sx,
                center = Offset(cx, cy),
                style = Stroke(width = 1.0f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f))),
            )

            listOf(-32f, 32f).forEach { deg ->
                rotate(deg, pivot = Offset(cx, cy)) {
                    drawOval(
                        color = ink.copy(alpha = 0.22f),
                        topLeft = Offset(cx - 62f * sx, cy - 25f * sy),
                        size = Size(124f * sx, 50f * sy),
                        style = Stroke(width = 0.9f),
                    )
                }
            }

            fun starPath(rx: Float, ry: Float, innerR: Float): Path = Path().apply {
                moveTo(cx, cy - ry)
                lineTo(cx + innerR, cy - innerR)
                lineTo(cx + rx, cy)
                lineTo(cx + innerR, cy + innerR)
                lineTo(cx, cy + ry)
                lineTo(cx - innerR, cy + innerR)
                lineTo(cx - rx, cy)
                lineTo(cx - innerR, cy - innerR)
                close()
            }
            val outerStar = starPath(70f * sx, 70f * sy, 10f * sx)
            drawPath(outerStar, color = ink.copy(alpha = 0.08f))
            drawPath(outerStar, color = ink.copy(alpha = 0.36f), style = Stroke(width = 1.0f))

            val innerStar = starPath(48f * sx, 48f * sy, 6f * sx)
            drawPath(innerStar, color = ink.copy(alpha = 0.28f), style = Stroke(width = 0.85f))

            if (rarity.rank >= 3) {
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(rarity.auraColor.copy(alpha = 0.28f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = size.width * 0.65f,
                    ),
                    radius = size.width * 0.65f,
                    center = Offset(cx, cy),
                )
            }
        }

        Text(
            text = "ANIBOX VAULT",
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.0.sp,
            color = ink.copy(alpha = 0.68f),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 20.dp),
        )

        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-7).dp)
                .size(44.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(Color.White.copy(alpha = 0.32f), Color(0xD91E264C))
                    )
                )
                .border(1.2.dp, Color(0x8CEFDAA8), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "◆",
                fontSize = 16.sp,
                color = Color(0xFFFFF6DC),
            )
        }

        Text(
            text = "BLIND BOX CARD",
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.8.sp,
            color = ink.copy(alpha = 0.64f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 20.dp),
        )
    }
}

@Composable
private fun BlindBoxCardFront(
    session: FnSession?,
    repository: FnMediaRepository?,
    entry: BlindBoxCardEntry,
    tiltX: Float,
    tiltY: Float,
    holoPhase: Float,
    modifier: Modifier = Modifier,
) {
    val rarity = entry.rarity
    val isHidden = rarity == BlindBoxRarity.HIDDEN
    val isHolo = rarity.rank >= 3 || entry.foilVariant != null

    val borderBrush = if (isHidden) {
        Brush.sweepGradient(
            listOf(
                Color(0xFFFF5CD6),
                Color(0xFFFFD454),
                Color(0xFF5CE6FF),
                Color(0xFF9F7BFF),
                Color(0xFFFF5CD6),
            )
        )
    } else {
        Brush.linearGradient(listOf(rarity.edgeColor, rarity.auraColor, rarity.edgeColor))
    }

    val textShadow = Shadow(
        color = Color(0x99080E1E),
        offset = Offset(0f, 1.5f),
        blurRadius = 6f,
    )

    BoxWithConstraints(
        modifier = modifier
            .background(Brush.linearGradient(rarity.frameColors))
            .border(
                width = if (isHidden) 2.2.dp else 1.5.dp,
                brush = borderBrush,
                shape = RoundedCornerShape(15.dp),
            )
            .padding(5.dp),
    ) {
        val innerH = maxHeight
        // 全幅海报内窗（对应 .bbox-art-window inset 3.2%）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(10.dp))
                .background(Brush.verticalGradient(listOf(rarity.windowStart, rarity.windowEnd)))
                .border(1.dp, Color.White.copy(alpha = 0.42f), RoundedCornerShape(10.dp)),
        ) {
            if (!entry.posterPath.isNullOrBlank()) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = entry.posterPath,
                    width = 500,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.linearGradient(listOf(Color(0xFF283044), Color(0xFF141824)))),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = entry.title.take(2),
                        fontSize = 28.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White.copy(alpha = 0.55f),
                    )
                }
            }

            // 封面暗角（.bbox-art-vignette）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color(0x28000000),
                            0.25f to Color.Transparent,
                            0.65f to Color.Transparent,
                            1f to Color(0x88080C18),
                        )
                    ),
            )

            // 左上角状态徽标（1:1 对齐 60-blindbox-pack.css:1153-1167）
            val (statusText, statusBrush) = when {
                entry.source == BlindBoxSource.TRENDING -> "热门新剧" to Brush.linearGradient(listOf(Color(0xFF3B82F6), Color(0xFF8B5CF6)))
                entry.watched -> "已看" to Brush.linearGradient(listOf(Color(0xC70E101C), Color(0xC71D2234)))
                else -> "未看" to Brush.linearGradient(listOf(Color(0xFFFF3D6E), Color(0xFFFF8A3D)))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(statusBrush)
                    .padding(horizontal = 7.dp, vertical = 2.5.dp),
            ) {
                Text(
                    text = statusText,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                )
            }

            // 右上角评分或闪卡印章（.bbox-rating-stamp）
            val stampText = when {
                entry.realRating > 0.1 -> String.format(Locale.US, "%.1f", entry.realRating)
                entry.foilLabel != null -> entry.foilLabel!!
                else -> String.format(Locale.US, "%.1f", entry.cardScore)
            }
            val showStar = entry.realRating > 0.1 || entry.foilLabel == null
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xD10E101C))
                    .border(0.8.dp, Color(0x8CFFE8A8), RoundedCornerShape(999.dp))
                    .padding(horizontal = 6.dp, vertical = 2.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (showStar) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = Color(0xFFFFF3C4),
                        modifier = Modifier.size(10.dp),
                    )
                }
                Text(
                    text = stampText,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFFFF3C4),
                )
            }

            // 随 3D 倾角流动的全息扫光层 + 镜面高光 + 顶部清漆反光（.bbox-foil-holo / glare / clearcoat）
            Canvas(modifier = Modifier.fillMaxSize()) {
                val nx = (tiltY / 24f).coerceIn(-1f, 1f)
                val ny = (tiltX / 24f).coerceIn(-1f, 1f)
                val hyp = kotlin.math.hypot(nx.toDouble(), ny.toDouble()).toFloat().coerceIn(0f, 1f)
                val gx = size.width * (0.5f + nx * 0.42f)
                val gy = size.height * (0.45f - ny * 0.42f)

                if (isHolo) {
                    val holoShift = (nx * 0.35f + holoPhase * 0.25f) * size.width
                    val holoAlpha = when (rarity) {
                        BlindBoxRarity.HIDDEN -> 0.28f + hyp * 0.20f
                        BlindBoxRarity.UR -> 0.24f + hyp * 0.18f
                        BlindBoxRarity.SSR -> 0.18f + hyp * 0.14f
                        else -> 0.12f + hyp * 0.10f
                    }
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0xFFFF66DC).copy(alpha = holoAlpha),
                                Color(0xFFFFD454).copy(alpha = holoAlpha),
                                Color(0xFF5CE6FF).copy(alpha = holoAlpha),
                                Color(0xFF9F7BFF).copy(alpha = holoAlpha),
                                Color.Transparent,
                            ),
                            start = Offset(holoShift - size.width * 0.4f, 0f),
                            end = Offset(holoShift + size.width * 1.1f, size.height),
                        )
                    )
                }

                val glareAlpha = (0.10f + abs(nx) * 0.16f + abs(ny) * 0.10f).coerceAtMost(0.36f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = glareAlpha), Color.Transparent),
                        center = Offset(gx, gy),
                        radius = size.width * 0.88f,
                    ),
                    radius = size.width * 0.88f,
                    center = Offset(gx, gy),
                )

                // .bbox-foil-clearcoat 顶边清漆白高光 + 底边暗影
                drawLine(Color.White.copy(alpha = 0.65f), Offset(0f, 1f), Offset(size.width, 1f), strokeWidth = 2f)
                drawLine(Color.Black.copy(alpha = 0.28f), Offset(0f, size.height - 1f), Offset(size.width, size.height - 1f), strokeWidth = 2.5f)
            }

            // 浮在海报底部的半透明玻璃铭牌（1:1 对齐 .bbox-card-plaque 60-blindbox-pack.css:1190-1272）
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height((innerH * 0.23f).coerceAtLeast(56.dp))
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x28FFFFFF),
                            0.35f to Color(0x3CF8FBFF),
                            1.0f to Color(0x66121A2C),
                        )
                    )
                    .border(0.8.dp, Color.White.copy(alpha = 0.42f), RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = entry.title,
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            shadow = textShadow,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.18f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.32f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = entry.kindLabel,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                }

                if (entry.metaLine.isNotBlank()) {
                    Text(
                        text = entry.metaLine,
                        style = TextStyle(
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White.copy(alpha = 0.86f),
                            shadow = textShadow,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = entry.serialText,
                        style = TextStyle(
                            fontSize = 8.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.78f),
                            shadow = textShadow,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = rarity.label,
                        style = TextStyle(
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (rarity.rank >= 4) Color(0xFFFFE599) else Color.White,
                            shadow = textShadow,
                        ),
                    )
                }
            }
        }
    }
}
