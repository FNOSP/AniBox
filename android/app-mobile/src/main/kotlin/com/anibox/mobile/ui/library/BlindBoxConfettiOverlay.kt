package com.anibox.mobile.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 1:1 复刻桌面端 BlindBoxStageEngine.ts 的 28~32 道彩虹流光束（Light Jet）与浮动光尘。
 */
@Composable
fun BlindBoxLightJetCanvas(
    controller: BlindBoxStageController,
    modifier: Modifier = Modifier,
) {
    val tick = controller.frameTick
    val glowAlpha = controller.jetGlow.x.coerceIn(0f, 1f)
    if (glowAlpha <= 0.005f) return

    Canvas(modifier = modifier.fillMaxSize()) {
        @Suppress("UNUSED_EXPRESSION")
        tick
        val cx = size.width * 0.5f + controller.packX.x
        val tearY = size.height * 0.46f + controller.packY.x - controller.packHeightPx * 0.37f
        val packW = controller.packWidthPx
        val released = controller.phase == BlindBoxStagePhase.OPEN || controller.phase == BlindBoxStagePhase.SPREAD
        val elapsed = (controller.clockSec - controller.openedAtSec).coerceAtLeast(0f)
        val t = controller.clockSec

        val baseMaxLen = size.height * 0.58f
        val farBoost = if (released) {
            size.height * 0.45f * (1f - (1f - min(1f, elapsed / 0.5f)).pow(2))
        } else 0f
        val tailDist = if (released) {
            (baseMaxLen + farBoost) * ((elapsed - 0.32f) / 0.56f).coerceIn(0f, 1f).pow(2)
        } else 0f

        val ribbons = controller.jetRibbons
        val bandHalfW = (packW / ribbons.size.coerceAtLeast(1)) * 0.72f

        for (r in ribbons) {
            val g = r.growth.x.coerceAtLeast(0f)
            if (g <= 0.01f) continue
            val len = baseMaxLen * g + farBoost
            if (len <= tailDist + 8f) continue

            val ox = cx + (r.midX - 0.5f) * packW * 0.92f
            val oy = tearY
            val sway = sin(t * 2.2f + r.phase) * 14f

            val startX = ox + r.ux * tailDist
            val startY = oy + r.uy * tailDist
            val endX = ox + r.ux * len + sway
            val endY = oy + r.uy * len

            val perpX = -r.uy
            val perpY = r.ux
            val tipSpread = bandHalfW * (1f + len / (size.height * 0.45f))

            val path = Path().apply {
                moveTo(startX - perpX * bandHalfW, startY - perpY * bandHalfW)
                lineTo(endX - perpX * tipSpread, endY - perpY * tipSpread)
                lineTo(endX + perpX * tipSpread, endY + perpY * tipSpread)
                lineTo(startX + perpX * bandHalfW, startY + perpY * bandHalfW)
                close()
            }

            drawPath(
                path = path,
                brush = Brush.linearGradient(
                    colors = listOf(
                        lerp(r.color, Color.White, 0.65f).copy(alpha = 0.85f * glowAlpha),
                        r.color.copy(alpha = 0.58f * glowAlpha),
                        r.color.copy(alpha = 0f),
                    ),
                    start = Offset(startX, startY),
                    end = Offset(endX, endY),
                ),
            )
        }

        // 流光光尘点
        for (m in controller.jetMotes) {
            if (m.bandIdx !in ribbons.indices) continue
            val r = ribbons[m.bandIdx]
            if (!r.active) continue
            val len = baseMaxLen * r.growth.x.coerceAtLeast(0f) + farBoost
            if (len <= tailDist + 10f) continue
            val dist = tailDist + m.u * (len - tailDist)
            val ox = cx + (r.midX - 0.5f) * packW * 0.92f
            val mx = ox + r.ux * dist + sin(t * 2.2f + r.phase) * 10f * m.u
            val my = tearY + r.uy * dist
            val alpha = (sin(PI.toFloat() * m.u) * glowAlpha).coerceIn(0f, 1f)
            drawCircle(
                color = Color.White.copy(alpha = alpha),
                radius = m.radius * (0.7f + m.u * 0.6f),
                center = Offset(mx, my),
            )
        }
    }
}

/**
 * 1:1 复刻桌面端 BlindBoxStageEngine.ts renderParticles()：
 * - 稀有度扩散冲击波环（shockRings）
 * - 撕口与翻牌星形火花（sparkParticles）
 * - 3D 翻滚礼花纸屑（圆形 / 圆角矩形 / 四角星三形态）
 */
@Composable
fun BlindBoxEffectsCanvas(
    controller: BlindBoxStageController,
    modifier: Modifier = Modifier,
) {
    val tick = controller.frameTick
    val hasAny = controller.shockRings.isNotEmpty() ||
        controller.sparkParticles.isNotEmpty() ||
        controller.confettiBits.any { it.alive }
    if (!hasAny) return

    Canvas(modifier = modifier.fillMaxSize()) {
        @Suppress("UNUSED_EXPRESSION")
        tick
        val originX = size.width * 0.5f
        val originY = size.height * 0.46f

        // 1. 冲击波环
        for (ring in controller.shockRings) {
            if (ring.age < 0f) continue
            val u = (ring.age / ring.life).coerceIn(0f, 1f)
            val ease = 1f - (1f - u).pow(3)
            val radius = ring.r0 + (ring.r1 - ring.r0) * ease
            val alpha = (1f - u).pow(1.6f) * 0.9f
            drawCircle(
                color = ring.color.copy(alpha = alpha),
                radius = radius,
                center = Offset(ring.x, ring.y),
                style = Stroke(width = (ring.width * (1f - u * 0.7f)).coerceAtLeast(1f)),
            )
        }

        // 2. 四角星火花
        for (sp in controller.sparkParticles) {
            val u = (sp.age / sp.life).coerceIn(0f, 1f)
            val alpha = if (u < 0.2f) u / 0.2f else (1f - (u - 0.2f) / 0.8f).pow(1.4f)
            val sc = sp.scale * (1f - u * 0.35f) * 11f
            withTransform({
                translate(sp.x, sp.y)
                rotate(sp.rot * (180f / PI.toFloat()), Offset.Zero)
            }) {
                val star = Path().apply {
                    moveTo(0f, -sc)
                    lineTo(sc * 0.22f, -sc * 0.22f)
                    lineTo(sc, 0f)
                    lineTo(sc * 0.22f, sc * 0.22f)
                    lineTo(0f, sc)
                    lineTo(-sc * 0.22f, sc * 0.22f)
                    lineTo(-sc, 0f)
                    lineTo(-sc * 0.22f, -sc * 0.22f)
                    close()
                }
                drawPath(star, color = sp.color.copy(alpha = alpha.coerceIn(0f, 1f)))
            }
        }

        // 3. 3D 翻滚礼花纸屑
        for (bit in controller.confettiBits) {
            if (!bit.alive || bit.age < 0f) continue
            val persp = 1400f / (1400f - bit.z).coerceAtLeast(240f)
            val sx = originX + bit.x * persp
            val sy = originY + bit.y * persp
            val sc = bit.scale * persp
            val flipY = 0.25f + 0.75f * abs(cos(bit.age * 9f + bit.phase))
            val alpha = (1f - ((bit.age - 3.2f).coerceAtLeast(0f) / 1.2f)).coerceIn(0f, 1f)
            val col = bit.color.copy(alpha = alpha)

            withTransform({
                translate(sx, sy)
                rotate(bit.rot, Offset.Zero)
                scale(sc, sc * flipY, Offset.Zero)
            }) {
                when (bit.shapeIdx) {
                    0 -> drawCircle(color = col, radius = 6.5f, center = Offset.Zero)
                    1 -> drawRoundRect(
                        color = col,
                        topLeft = Offset(-5.5f, -9f),
                        size = Size(11f, 18f),
                        cornerRadius = CornerRadius(3f, 3f),
                    )
                    else -> {
                        val r = 9f
                        val star = Path().apply {
                            moveTo(0f, -r)
                            lineTo(r * 0.24f, -r * 0.24f)
                            lineTo(r, 0f)
                            lineTo(r * 0.24f, r * 0.24f)
                            lineTo(0f, r)
                            lineTo(-r * 0.24f, r * 0.24f)
                            lineTo(-r, 0f)
                            lineTo(-r * 0.24f, -r * 0.24f)
                            close()
                        }
                        drawPath(star, color = col)
                    }
                }
            }
        }
    }
}
