package com.anibox.mobile.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * 1:1 复刻桌面端 60-blindbox-pack.css:257-259 的镀铝复合膜补充包真实轮廓：
 * - 上下各 26 个热压锯齿牙边（toothW = w / 26, toothH = toothW / 2）
 * - 两侧热压封口下方自然收腰 2.4%（鼓包立体投影收腰）+ y=10.6%~12.2% 激光 V 型易撕缺口
 */
class FoilPackShape(private val toothCount: Int = 26) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val w = size.width
        val h = size.height
        val toothW = w / toothCount
        val toothH = toothW * 0.5f
        val bodyH = h - toothW
        val topY = toothH

        val waist = w * 0.024f
        val notchX = w * 0.047f
        val y56 = topY + bodyH * 0.056f
        val y100 = topY + bodyH * 0.100f
        val y106 = topY + bodyH * 0.106f
        val y114 = topY + bodyH * 0.114f
        val y122 = topY + bodyH * 0.122f
        val y900 = topY + bodyH * 0.900f
        val y944 = topY + bodyH * 0.944f

        val path = Path().apply {
            moveTo(0f, topY)
            // 顶部锯齿
            for (i in 0 until toothCount) {
                val x0 = i * toothW
                lineTo(x0 + toothW * 0.5f, 0f)
                lineTo(x0 + toothW, topY)
            }
            // 右侧上收腰 + V 型易撕缺口 + 袋身 + 下外扩
            lineTo(w, y56)
            cubicTo(w, topY + bodyH * 0.080f, w - waist, topY + bodyH * 0.076f, w - waist, y100)
            lineTo(w - waist, y106)
            lineTo(w - notchX, y114)
            lineTo(w - waist, y122)
            lineTo(w - waist, y900)
            cubicTo(w - waist, topY + bodyH * 0.924f, w, topY + bodyH * 0.920f, w, y944)
            lineTo(w, h - toothH)
            // 底部锯齿
            for (i in toothCount - 1 downTo 0) {
                val x0 = i * toothW
                lineTo(x0 + toothW * 0.5f, h)
                lineTo(x0, h - toothH)
            }
            // 左侧下收腰 + 袋身 + V 型易撕缺口 + 上外扩
            lineTo(0f, y944)
            cubicTo(0f, topY + bodyH * 0.920f, waist, topY + bodyH * 0.924f, waist, y900)
            lineTo(waist, y122)
            lineTo(notchX, y114)
            lineTo(waist, y106)
            lineTo(waist, y100)
            cubicTo(waist, topY + bodyH * 0.076f, 0f, topY + bodyH * 0.080f, 0f, y56)
            close()
        }
        return Outline.Generic(path)
    }
}

/**
 * 动态锯齿撕裂后的袋身轮廓（支持左→右 / 右→左双向撕开）。
 */
class FoilTornBodyShape(
    private val progress: Float,
    private val dir: Int,
    private val tearYNormalized: FloatArray,
    private val toothCount: Int = 26,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val p = progress.coerceIn(0f, 1f)
        if (p <= 0.002f || tearYNormalized.size < 2) {
            return FoilPackShape(toothCount).createOutline(size, layoutDirection, density)
        }
        val w = size.width
        val h = size.height
        val toothW = w / toothCount
        val toothH = toothW * 0.5f
        val waist = w * 0.024f
        val segs = tearYNormalized.size - 1
        val tipFrac = if (dir > 0) p else 1f - p
        val tipX = tipFrac * w
        val tipY = sampleTearY(tearYNormalized, tipFrac) * h

        val path = Path().apply {
            if (dir > 0) {
                moveTo(tipX, toothH)
                for (i in 0 until toothCount) {
                    val x0 = i * toothW
                    val xMid = x0 + toothW * 0.5f
                    val x1 = x0 + toothW
                    if (x1 <= tipX) continue
                    if (xMid > tipX) lineTo(xMid, 0f)
                    lineTo(x1, toothH)
                }
                lineTo(w - waist, h * 0.12f)
                lineTo(w - waist, h * 0.90f)
                lineTo(w, h - toothH)
                for (i in toothCount - 1 downTo 0) {
                    val x0 = i * toothW
                    lineTo(x0 + toothW * 0.5f, h)
                    lineTo(x0, h - toothH)
                }
                lineTo(waist, h * 0.90f)
                lineTo(waist, tearYNormalized[0] * h)
                for (i in 1..segs) {
                    val frac = i.toFloat() / segs
                    if (frac < tipFrac) {
                        lineTo(frac * w, tearYNormalized[i] * h)
                    } else {
                        break
                    }
                }
                lineTo(tipX, tipY)
                close()
            } else {
                moveTo(0f, toothH)
                for (i in 0 until toothCount) {
                    val x0 = i * toothW
                    val xMid = x0 + toothW * 0.5f
                    val x1 = x0 + toothW
                    if (x0 >= tipX) break
                    if (xMid < tipX) lineTo(xMid, 0f)
                    if (x1 <= tipX) lineTo(x1, toothH)
                }
                lineTo(tipX, toothH)
                lineTo(tipX, tipY)
                for (i in 0..segs) {
                    val frac = i.toFloat() / segs
                    if (frac > tipFrac) {
                        lineTo(frac * w, tearYNormalized[i] * h)
                    }
                }
                lineTo(w - waist, h * 0.90f)
                lineTo(w, h - toothH)
                for (i in toothCount - 1 downTo 0) {
                    val x0 = i * toothW
                    lineTo(x0 + toothW * 0.5f, h)
                    lineTo(x0, h - toothH)
                }
                lineTo(waist, h * 0.90f)
                lineTo(waist, h * 0.12f)
                close()
            }
        }
        return Outline.Generic(path)
    }
}

/**
 * 已撕开的顶部铝箔封条轮廓（对应 BlindBoxStageEngine.ts tearFlapEl）。
 */
class FoilTearFlapShape(
    private val progress: Float,
    private val dir: Int,
    private val tearYNormalized: FloatArray,
    private val toothCount: Int = 26,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val p = progress.coerceIn(0f, 1f)
        if (p <= 0.002f || tearYNormalized.size < 2) {
            return Outline.Generic(Path())
        }
        val w = size.width
        val h = size.height
        val toothW = w / toothCount
        val toothH = toothW * 0.5f
        val segs = tearYNormalized.size - 1
        val tipFrac = if (dir > 0) p else 1f - p
        val tipX = tipFrac * w
        val tipY = sampleTearY(tearYNormalized, tipFrac) * h

        val path = Path().apply {
            if (dir > 0) {
                moveTo(0f, toothH)
                for (i in 0 until toothCount) {
                    val x0 = i * toothW
                    val xMid = x0 + toothW * 0.5f
                    val x1 = x0 + toothW
                    if (x0 >= tipX) break
                    if (xMid <= tipX) lineTo(xMid, 0f)
                    if (x1 <= tipX) lineTo(x1, toothH)
                }
                lineTo(tipX, toothH)
                lineTo(tipX, tipY)
                for (i in segs downTo 0) {
                    val frac = i.toFloat() / segs
                    if (frac < tipFrac) {
                        lineTo(frac * w, tearYNormalized[i] * h)
                    }
                }
                close()
            } else {
                moveTo(tipX, toothH)
                for (i in 0 until toothCount) {
                    val x0 = i * toothW
                    val xMid = x0 + toothW * 0.5f
                    val x1 = x0 + toothW
                    if (x1 <= tipX) continue
                    if (xMid >= tipX) lineTo(xMid, 0f)
                    lineTo(x1, toothH)
                }
                lineTo(w, tearYNormalized[segs] * h)
                for (i in segs - 1 downTo 0) {
                    val frac = i.toFloat() / segs
                    if (frac > tipFrac) {
                        lineTo(frac * w, tearYNormalized[i] * h)
                    } else {
                        break
                    }
                }
                lineTo(tipX, tipY)
                close()
            }
        }
        return Outline.Generic(path)
    }
}

fun sampleTearY(tearYNormalized: FloatArray, frac: Float): Float {
    if (tearYNormalized.isEmpty()) return 0.115f
    if (tearYNormalized.size == 1) return tearYNormalized[0]
    val f = frac.coerceIn(0f, 1f) * (tearYNormalized.size - 1)
    val idx = f.toInt().coerceIn(0, tearYNormalized.size - 2)
    val rem = f - idx
    return tearYNormalized[idx] + (tearYNormalized[idx + 1] - tearYNormalized[idx]) * rem
}

/**
 * 1:1 复刻桌面端 60-blindbox-pack.css:242-279 + 745-798 的 6 层立体镀铝鼓包材质绘制。
 */
private fun DrawScope.drawFoilPouchSurface(
    theme: BlindBoxPackTheme,
    isGodPack: Boolean,
    glintX: Float,
) {
    val w = size.width
    val h = size.height
    val crimpH = h * 0.068f

    // 1. 椭圆鼓包径向渐层（78% × 56% at (44% + glintX*4%, 47%)）
    if (isGodPack) {
        val center = Offset(w * 0.45f, h * 0.46f)
        drawRect(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to Color(0xFF493A6B),
                    0.56f to Color(0xFF1F1933),
                    1.0f to Color(0xFF0B0914),
                ),
                center = center,
                radius = w * 0.85f,
            )
        )
        drawRect(
            brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0.0f to Color(0x73FFDA6A),
                    0.38f to Color(0x40FF6CD6),
                    0.68f to Color(0x475CE0FF),
                    1.0f to Color(0x80FFD666),
                ),
                start = Offset(0f, 0f),
                end = Offset(w, h),
            )
        )
    } else {
        val cx = w * (0.44f + glintX.coerceIn(-1.5f, 1.5f) * 0.04f)
        val cy = h * 0.47f
        val coreBright = lerp(theme.highlight, Color.White, 0.42f)
        val midBright = lerp(theme.color, theme.highlight, 0.18f)
        // 用非均匀缩放把圆形径向渐变压成 78% × 56% 椭圆形充气鼓包高光
        drawRect(color = theme.shadow)
        withTransform({
            scale(scaleX = 1.0f, scaleY = 1.04f, pivot = Offset(cx, cy))
        }) {
            drawRect(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.00f to coreBright,
                        0.34f to midBright,
                        0.68f to theme.color,
                        1.00f to theme.shadow,
                    ),
                    center = Offset(cx, cy),
                    radius = w * 0.78f,
                )
            )
        }
    }

    // 2. 全袋细微金属拉丝竖纹
    var rx = 0f
    while (rx < w) {
        drawLine(
            color = Color.White.copy(alpha = 0.032f),
            start = Offset(rx, crimpH),
            end = Offset(rx, h - crimpH),
            strokeWidth = 1f,
        )
        rx += 3.5f
    }

    // 3. 左右两侧圆柱立体折光棱线（充气鼓包感核心：60-blindbox-pack.css:247）
    drawRect(
        brush = Brush.horizontalGradient(
            colorStops = arrayOf(
                0.000f to Color.Black.copy(alpha = 0.36f),
                0.034f to Color.White.copy(alpha = 0.26f),
                0.105f to Color.Transparent,
                0.880f to Color.Transparent,
                0.945f to Color.White.copy(alpha = 0.14f),
                1.000f to Color.Black.copy(alpha = 0.44f),
            ),
        ),
        topLeft = Offset(0f, crimpH),
        size = Size(w, h - 2f * crimpH),
    )

    // 4. 上下热压封口压花区（黑34% + 白22% + 黑8% 竖条纹）
    val step = (w / 46f).coerceAtLeast(3.2f)
    var x = 0f
    while (x < w) {
        drawRect(
            color = Color.Black.copy(alpha = 0.34f),
            topLeft = Offset(x, 0f),
            size = Size(step * 0.28f, crimpH),
        )
        drawRect(
            color = (if (isGodPack) Color(0xFFFFE28A) else Color.White).copy(alpha = 0.24f),
            topLeft = Offset(x + step * 0.28f, 0f),
            size = Size(step * 0.28f, crimpH),
        )
        drawRect(
            color = Color.Black.copy(alpha = 0.34f),
            topLeft = Offset(x, h - crimpH),
            size = Size(step * 0.28f, crimpH),
        )
        drawRect(
            color = (if (isGodPack) Color(0xFFFFE28A) else Color.White).copy(alpha = 0.22f),
            topLeft = Offset(x + step * 0.28f, h - crimpH),
            size = Size(step * 0.28f, crimpH),
        )
        x += step
    }

    // 5. 上下热压封口交界处的立体凹凸压痕线（1px 黑42% + 1px 白34%）
    drawLine(Color.Black.copy(alpha = 0.44f), Offset(0f, crimpH), Offset(w, crimpH), strokeWidth = 1.6f)
    drawLine(Color.White.copy(alpha = 0.36f), Offset(0f, crimpH + 1.6f), Offset(w, crimpH + 1.6f), strokeWidth = 1.4f)
    drawLine(Color.White.copy(alpha = 0.28f), Offset(0f, h - crimpH - 1.6f), Offset(w, h - crimpH - 1.6f), strokeWidth = 1.4f)
    drawLine(Color.Black.copy(alpha = 0.48f), Offset(0f, h - crimpH), Offset(w, h - crimpH), strokeWidth = 1.6f)

    // 6. 108° 斜向铝箔扫光高光带（.bbox-mini-face::before）
    val shiftX = glintX.coerceIn(-1.5f, 1.5f) * w * 0.14f
    drawRect(
        brush = Brush.linearGradient(
            colorStops = arrayOf(
                0.00f to Color.Transparent,
                0.24f to Color.Transparent,
                0.32f to Color.White.copy(alpha = 0.09f),
                0.40f to Color.White.copy(alpha = 0.32f),
                0.48f to Color.White.copy(alpha = 0.09f),
                0.58f to Color.Transparent,
                1.00f to Color.Transparent,
            ),
            start = Offset(shiftX - w * 0.12f, h * 0.08f),
            end = Offset(shiftX + w * 1.05f, h * 0.62f),
        ),
        topLeft = Offset(0f, crimpH * 1.05f),
        size = Size(w, h - crimpH * 2.1f),
    )
}

/**
 * 1:1 复刻桌面端 .bbox-mini-face / .bbox-pouch-face 镀铝补充包正面内容（按容器宽高严格百分比排版，大小尺寸均零重叠）。
 * 支持旋转超过 90° 时自动显示原版带中缝压褶与条形码的背面（FoilPouchBackFace）。
 */
@Composable
fun FoilPouchFace(
    theme: BlindBoxPackTheme,
    tagText: String,
    compact: Boolean = false,
    ouch: Boolean = false,
    isGodPack: Boolean = false,
    glintX: Float = 0f,
    rotationYDeg: Float = 0f,
    gazeOffset: Offset = Offset.Zero,
    tearProgress: Float = 0f,
    tearDir: Int = 1,
    tearYNormalized: FloatArray? = null,
    modifier: Modifier = Modifier,
) {
    val normRy = ((rotationYDeg % 360f) + 360f) % 360f
    val showingBack = normRy in 90f..270f
    val clipShape: Shape = if (tearProgress > 0.002f && tearYNormalized != null) {
        FoilTornBodyShape(tearProgress, tearDir, tearYNormalized)
    } else {
        FoilPackShape()
    }

    if (showingBack) {
        FoilPouchBackFace(
            theme = theme,
            isGodPack = isGodPack,
            glintX = glintX,
            clipShape = clipShape,
            modifier = modifier.graphicsLayer { rotationY = 180f },
        )
        return
    }

    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier.clip(clipShape),
    ) {
        val packW = maxWidth
        val packH = maxHeight
        val packWPx = with(density) { packW.toPx() }
        val spScale = { ratio: Float -> with(density) { (packWPx * ratio).toSp() } }

        // 1. 6 层立体镀铝鼓包材质 + 撕裂银白内唇
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawFoilPouchSurface(theme, isGodPack, glintX)

            // 撕裂边缘银白内唇（.bbox-foil-lip）
            if (tearProgress > 0.01f && tearYNormalized != null && tearYNormalized.size >= 2) {
                val segs = tearYNormalized.size - 1
                val tipFrac = if (tearDir > 0) tearProgress else 1f - tearProgress
                val lipPath = Path()
                var started = false
                if (tearDir > 0) {
                    for (i in 0..segs) {
                        val frac = i.toFloat() / segs
                        if (frac > tipFrac) break
                        val px = frac * size.width
                        val py = tearYNormalized[i] * size.height + 1.5f
                        if (!started) {
                            lipPath.moveTo(px, py)
                            started = true
                        } else {
                            lipPath.lineTo(px, py)
                        }
                    }
                    lipPath.lineTo(tipFrac * size.width, sampleTearY(tearYNormalized, tipFrac) * size.height + 1.5f)
                } else {
                    lipPath.moveTo(tipFrac * size.width, sampleTearY(tearYNormalized, tipFrac) * size.height + 1.5f)
                    for (i in 0..segs) {
                        val frac = i.toFloat() / segs
                        if (frac > tipFrac) {
                            lipPath.lineTo(frac * size.width, tearYNormalized[i] * size.height + 1.5f)
                        }
                    }
                }
                drawPath(
                    path = lipPath,
                    color = Color(0xFFF0F4FC).copy(alpha = 0.94f),
                    style = Stroke(width = 3.5f),
                )
            }
        }

        // 2. 顶部 ◀ TEAR SEAL ⟶（top: 7.9%, left/right: 8.5%）
        Text(
            text = "◀ TEAR SEAL ⟶",
            fontSize = spScale(if (compact) 0.044f else 0.032f),
            letterSpacing = spScale(0.008f),
            fontWeight = FontWeight.Bold,
            color = Color.White.copy(alpha = 0.86f),
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = packH * 0.076f, start = packW * 0.085f, end = packW * 0.085f),
        )

        // 3. 虚线撕拉引导线（top: 11.8%, left/right: 5%）
        Canvas(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = packH * 0.122f, start = packW * 0.055f, end = packW * 0.055f)
                .height(1.dp),
        ) {
            drawLine(
                color = Color.White.copy(alpha = 0.54f),
                start = Offset(0f, 0f),
                end = Offset(size.width, 0f),
                strokeWidth = 1.4f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f), 0f),
            )
        }

        // 4. .bbox-pouch-foil-frame 烫金内框（left/right: 7.5%, top: 18.5%, bottom: 9.6%）
        val frameCorner = packW * 0.034f
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = packW * 0.075f,
                    end = packW * 0.075f,
                    top = packH * 0.185f,
                    bottom = packH * 0.096f,
                )
                .clip(RoundedCornerShape(frameCorner))
                .background(
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.07f),
                        0.28f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.20f),
                    )
                )
                .border(0.9.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(frameCorner)),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val frameW = maxWidth
                val frameH = maxHeight

                // .bbox-pouch-header：左上 ANIBOX + 右上编号胶囊
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(
                            top = frameH * 0.052f,
                            start = frameW * 0.065f,
                            end = frameW * 0.065f,
                        ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "ANIBOX",
                        fontSize = spScale(0.092f),
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = spScale(0.006f),
                        color = Color.White,
                        maxLines = 1,
                    )
                    Text(
                        text = tagText,
                        fontSize = spScale(if (compact) 0.038f else 0.028f),
                        fontWeight = FontWeight.Bold,
                        color = if (isGodPack) Color(0xFFFFE699) else Color.White.copy(alpha = 0.94f),
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (isGodPack) Color(0x9E221808) else Color(0x57080C1C))
                            .border(
                                0.7.dp,
                                if (isGodPack) Color(0xB8FFDA76) else Color.White.copy(alpha = 0.34f),
                                RoundedCornerShape(999.dp),
                            )
                            .padding(
                                horizontal = packW * 0.026f,
                                vertical = packW * 0.011f,
                            ),
                    )
                }

                // .bbox-pouch-halo-ring + .bbox-pouch-emblem（严格按内框宽 68% / 44%，居中在 51% 处，与顶部标题留足呼吸空间）
                val haloSize = frameW * 0.66f
                val orbSize = frameW * 0.44f
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = frameH * 0.49f - haloSize * 0.5f)
                        .size(haloSize)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                0f to Color.White.copy(alpha = 0.22f),
                                0.68f to Color.Transparent,
                                1f to Color.Transparent,
                            )
                        )
                        .border(0.9.dp, Color.White.copy(alpha = 0.24f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    BoxEmblemOrb(
                        stressed = ouch,
                        gazeOffset = gazeOffset,
                        modifier = Modifier.size(orbSize),
                    )
                }

                // .bbox-pouch-footer（内框底部丝印）
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(
                            start = frameW * 0.07f,
                            end = frameW * 0.07f,
                            bottom = frameH * 0.048f,
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(packW * 0.014f),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = packW * 0.012f),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "MEDIA VAULT",
                            fontSize = spScale(if (compact) 0.036f else 0.030f),
                            fontWeight = FontWeight.Bold,
                            color = Color.White.copy(alpha = 0.90f),
                            maxLines = 1,
                        )
                        Text(
                            text = "5 CARDS",
                            fontSize = spScale(if (compact) 0.036f else 0.030f),
                            fontWeight = FontWeight.Bold,
                            color = Color.White.copy(alpha = 0.90f),
                            maxLines = 1,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(0.7.dp)
                            .background(Color.White.copy(alpha = 0.22f)),
                    )
                    Text(
                        text = "UNWATCHED BLIND BOX",
                        fontSize = spScale(if (compact) 0.030f else 0.023f),
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White.copy(alpha = 0.66f),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 1:1 复刻桌面端 .bbox-pouch-face.back（旋转 > 90° 时可见：中缝背鳍 + 背面说明框 + 条形码）。
 */
@Composable
private fun FoilPouchBackFace(
    theme: BlindBoxPackTheme,
    isGodPack: Boolean,
    glintX: Float,
    clipShape: Shape,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier = modifier.clip(clipShape)) {
        val packW = maxWidth
        val packH = maxHeight
        val packWPx = with(density) { packW.toPx() }
        val spScale = { ratio: Float -> with(density) { (packWPx * ratio).toSp() } }

        Canvas(modifier = Modifier.fillMaxSize()) {
            drawFoilPouchSurface(theme, isGodPack, -glintX)
            // 中缝竖向热压背鳍（.bbox-back-fin）
            val finLeft = size.width * 0.445f
            val finW = size.width * 0.11f
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = 0.36f),
                    0.45f to Color.White.copy(alpha = 0.22f),
                    1f to Color.Black.copy(alpha = 0.28f),
                ),
                topLeft = Offset(finLeft, 0f),
                size = Size(finW, size.height),
            )
        }

        // 背面说明框
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = packH * 0.22f, start = packW * 0.11f, end = packW * 0.11f)
                .clip(RoundedCornerShape(packW * 0.03f))
                .background(Color(0x38060A18))
                .border(0.8.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(packW * 0.03f))
                .padding(horizontal = packW * 0.06f, vertical = packH * 0.04f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(packH * 0.015f),
        ) {
            Text(
                text = "ANIBOX",
                fontSize = spScale(0.088f),
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
            )
            Text(
                text = "随机抽取片库未看与热门新剧\n发掘下一部想看的好作品",
                fontSize = spScale(0.038f),
                color = Color.White.copy(alpha = 0.88f),
                textAlign = TextAlign.Center,
            )
            Text(
                text = "ANIBOX FOIL PACK",
                fontSize = spScale(0.024f),
                color = Color.White.copy(alpha = 0.56f),
            )
        }

        // 底部白色条形码（.bbox-back-barcode）
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = packH * 0.125f, start = packW * 0.28f, end = packW * 0.28f)
                .fillMaxWidth()
                .height(packH * 0.09f)
                .clip(RoundedCornerShape(3.dp))
                .background(Color(0xF0FFFFFF))
                .padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pattern = floatArrayOf(2f, 1.5f, 1f, 2.5f, 3f, 1.5f, 1.5f, 2f, 2.5f, 1f)
                var bx = 0f
                var idx = 0
                while (bx < size.width) {
                    val bw = pattern[idx % pattern.size] * (size.width / 44f)
                    if (idx % 2 == 0) {
                        drawRect(Color(0xFF101218), Offset(bx, 0f), Size(bw, size.height))
                    }
                    bx += bw
                    idx++
                }
            }
        }
    }
}

/**
 * 被撕开的顶部铝箔封条层（随撕裂卷曲掀翻，露出亮银铝箔内衬光晕，撕开瞬间抛物线飞离）。
 */
@Composable
fun FoilTearFlapLayer(
    theme: BlindBoxPackTheme,
    isGodPack: Boolean,
    progress: Float,
    dir: Int,
    tearYNormalized: FloatArray,
    modifier: Modifier = Modifier,
) {
    if (progress <= 0.002f) return
    val flapShape = FoilTearFlapShape(progress, dir, tearYNormalized)
    Box(
        modifier = modifier.clip(flapShape),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawFoilPouchSurface(theme, isGodPack, 0.35f)
            // 撕裂翻卷高光与铝箔银衬微光
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.14f),
                    0.12f to Color(0xFFE6EDF8).copy(alpha = 0.52f),
                    0.20f to Color.Transparent,
                )
            )
        }
    }
}
