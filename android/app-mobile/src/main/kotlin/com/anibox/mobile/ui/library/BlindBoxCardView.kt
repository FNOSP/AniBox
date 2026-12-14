package com.anibox.mobile.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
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
 * 1:1 复刻桌面端 BlindBoxStageEngine.ts buildCardBackMarkup() + buildMediaCardMarkup() + 60-blindbox-pack.css：
 * - 背面：深蓝玄色玑镂纹（双框、切角、双同心圆、交叉椭圆、双层八角星芒、中央菱形徽章、ANIBOX VAULT）
 * - 正面：6 档稀有度金属/流金/全息/玄黑香槟金卡框 + 状态徽标 + 评分/闪卡印章 + 随倾角流动全息光泽 + 典藏铭牌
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
                elevation = if (rarity.rank >= 4) 18.dp else 12.dp,
                shape = RoundedCornerShape(cornerRadius),
                ambientColor = rarity.auraColor,
                spotColor = rarity.auraColor,
            )
            .clip(RoundedCornerShape(cornerRadius)),
    ) {
        if (!showingFront) {
            // 卡背（额外 180° Y 轴镜像以保证文字正向）
            BlindBoxCardBack(
                rarity = rarity,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { rotationY = 180f },
            )
        } else {
            // 卡面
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
        rarity.auraColor.copy(alpha = 0.82f)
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
            .border(1.5.dp, borderColor, RoundedCornerShape(15.dp)),
    ) {
        // 1:1 复刻桌面端 SVG 玑镂纹（viewBox 200x280）
        Canvas(modifier = Modifier.fillMaxSize()) {
            val sx = size.width / 200f
            val sy = size.height / 280f
            val cx = 100f * sx
            val cy = 132f * sy

            // 外框与内虚线框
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

            // 四角切角线
            val corners = listOf(
                Offset(14f * sx, 34f * sy) to Offset(34f * sx, 14f * sy),
                Offset(166f * sx, 14f * sy) to Offset(186f * sx, 34f * sy),
                Offset(14f * sx, 246f * sy) to Offset(34f * sx, 266f * sy),
                Offset(166f * sx, 266f * sy) to Offset(186f * sx, 246f * sy),
            )
            corners.forEach { (a, b) ->
                drawLine(ink.copy(alpha = 0.34f), a, b, strokeWidth = 1.1f)
            }

            // 双同心圆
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

            // 正负 32° 交叉椭圆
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

            // 外八角星芒 + 内星芒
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

            // 高稀有度卡背微光暗涌
            if (rarity.rank >= 3) {
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(rarity.auraColor.copy(alpha = 0.24f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = size.width * 0.62f,
                    ),
                    radius = size.width * 0.62f,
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

        // 中央 .bbox-card-back-crest 菱形宝石徽章
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-7).dp)
                .size(44.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(Color.White.copy(alpha = 0.30f), Color(0xD91E264C))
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
        // 隐藏款玄黑香槟金 + 彩虹流光边框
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

    Box(
        modifier = modifier
            .background(Brush.linearGradient(rarity.frameColors))
            .border(
                width = if (isHidden) 2.2.dp else 1.6.dp,
                brush = borderBrush,
                shape = RoundedCornerShape(15.dp),
            )
            .padding(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(10.dp))
                .background(Brush.verticalGradient(listOf(rarity.windowStart, rarity.windowEnd))),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 海报视窗（.bbox-art-window）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    if (!entry.posterPath.isNullOrBlank()) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = entry.posterPath,
                            width = 480,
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
                                fontSize = 26.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White.copy(alpha = 0.65f),
                            )
                        }
                    }

                    // 底部压暗暗角（.bbox-art-vignette）
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color(0x38000000),
                                    0.25f to Color.Transparent,
                                    0.70f to Color.Transparent,
                                    1f to Color(0xD80A0C14),
                                )
                            ),
                    )

                    // 左上角状态徽标（未看 / 已看 / 热门新剧）
                    val (statusText, statusBg) = when {
                        entry.source == BlindBoxSource.TRENDING -> "热门新剧" to Color(0xD68B3DFF)
                        entry.watched -> "已看" to Color(0xB83A4152)
                        else -> "未看" to Color(0xD92563EB)
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(statusBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = statusText,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }

                    // 右上角评分或闪卡印章
                    val stampText = when {
                        entry.realRating > 0.1 -> String.format(Locale.US, "%.1f", entry.realRating)
                        entry.foilLabel != null -> entry.foilLabel!!
                        else -> String.format(Locale.US, "%.1f", entry.cardScore)
                    }
                    val showStar = entry.realRating > 0.1 || entry.foilLabel == null
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xC80B0E17))
                            .border(0.6.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (showStar) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = null,
                                tint = Color(0xFFF5B400),
                                modifier = Modifier.size(10.dp),
                            )
                        }
                        Text(
                            text = stampText,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                }

                // 底部典藏铭牌（.bbox-card-plaque）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xF010131C))
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = entry.title,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = rarity.textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.White.copy(alpha = 0.12f))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = entry.kindLabel,
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }

                    if (entry.metaLine.isNotBlank()) {
                        Text(
                            text = entry.metaLine,
                            fontSize = 9.sp,
                            color = Color.White.copy(alpha = 0.64f),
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
                            fontSize = 8.5.sp,
                            color = Color.White.copy(alpha = 0.56f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = rarity.label,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (rarity.rank >= 4) rarity.auraColor else rarity.edgeColor,
                        )
                    }
                }
            }

            // 随 3D 倾角流动的全息扫光层（.bbox-foil-holo + .bbox-foil-glare）
            Canvas(modifier = Modifier.fillMaxSize()) {
                val nx = (tiltY / 24f).coerceIn(-1f, 1f)
                val ny = (tiltX / 24f).coerceIn(-1f, 1f)
                val hyp = kotlin.math.hypot(nx.toDouble(), ny.toDouble()).toFloat().coerceIn(0f, 1f)
                val gx = size.width * (0.5f + nx * 0.42f)
                val gy = size.height * (0.45f - ny * 0.42f)

                if (isHolo) {
                    val holoShift = (nx * 0.35f + holoPhase * 0.25f) * size.width
                    val holoAlpha = when (rarity) {
                        BlindBoxRarity.HIDDEN -> 0.26f + hyp * 0.18f
                        BlindBoxRarity.UR -> 0.22f + hyp * 0.16f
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

                // 镜面高光点（.bbox-foil-glare）
                val glareAlpha = 0.08f + abs(nx) * 0.14f + abs(ny) * 0.10f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = glareAlpha.coerceAtMost(0.32f)),
                            Color.Transparent,
                        ),
                        center = Offset(gx, gy),
                        radius = size.width * 0.85f,
                    ),
                    radius = size.width * 0.85f,
                    center = Offset(gx, gy),
                )
            }
        }
    }
}
