package com.anibox.mobile.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 1:1 复刻桌面端 60-blindbox-pack.css 的镀铝复合膜补充包轮廓：
 * - 上下各 26 个热压锯齿牙边
 * - 两侧 y = 10.6%~12.2% 激光 V 型易撕缺口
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
        val toothH = toothW * 0.45f
        val notchY1 = h * 0.106f
        val notchYMid = h * 0.114f
        val notchY2 = h * 0.122f
        val notchDepth = w * 0.047f

        val path = Path().apply {
            moveTo(0f, toothH)
            for (i in 0 until toothCount) {
                val x0 = i * toothW
                lineTo(x0 + toothW * 0.5f, 0f)
                lineTo(x0 + toothW, toothH)
            }
            lineTo(w, notchY1)
            lineTo(w - notchDepth, notchYMid)
            lineTo(w, notchY2)
            lineTo(w, h - toothH)
            for (i in toothCount - 1 downTo 0) {
                val x0 = i * toothW
                lineTo(x0 + toothW * 0.5f, h)
                lineTo(x0, h - toothH)
            }
            lineTo(0f, notchY2)
            lineTo(notchDepth, notchYMid)
            lineTo(0f, notchY1)
            close()
        }
        return Outline.Generic(path)
    }
}

/**
 * 动态锯齿撕裂后的袋身轮廓（对应 BlindBoxStageEngine.ts updateTearClips bodyPoly）：
 * 支持左→右（dir = 1）与右→左（dir = -1）双向撕开。
 */
class FoilTornBodyShape(
    private val progress: Float,
    private val dir: Int,
    private val tearYNormalized: FloatArray, // 长度 N+1，值域 0.08..0.20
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
        val toothH = toothW * 0.45f
        val segs = tearYNormalized.size - 1
        val tipFrac = if (dir > 0) p else 1f - p
        val tipX = tipFrac * w
        val tipY = sampleTearY(tearYNormalized, tipFrac) * h

        val path = Path().apply {
            if (dir > 0) {
                // 从撕裂点沿顶部剩余锯齿到右上角
                moveTo(tipX, toothH)
                for (i in 0 until toothCount) {
                    val x0 = i * toothW
                    val xMid = x0 + toothW * 0.5f
                    val x1 = x0 + toothW
                    if (x1 <= tipX) continue
                    if (xMid > tipX) lineTo(xMid, 0f)
                    lineTo(x1, toothH)
                }
                lineTo(w, h - toothH)
                for (i in toothCount - 1 downTo 0) {
                    val x0 = i * toothW
                    lineTo(x0 + toothW * 0.5f, h)
                    lineTo(x0, h - toothH)
                }
                // 沿左侧向上到撕裂起点，再沿撕裂曲线向右到撕裂前沿
                lineTo(0f, tearYNormalized[0] * h)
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
                // 右→左撕开：保留左上角到 tipX 的顶部锯齿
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
                lineTo(w, h - toothH)
                for (i in toothCount - 1 downTo 0) {
                    val x0 = i * toothW
                    lineTo(x0 + toothW * 0.5f, h)
                    lineTo(x0, h - toothH)
                }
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
        val toothH = toothW * 0.45f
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
 * 1:1 复刻桌面端 .bbox-mini-face / .bbox-pouch-face 镀铝补充包正面内容（入口横幅与全屏舞台共用）。
 */
@Composable
fun FoilPouchFace(
    theme: BlindBoxPackTheme,
    tagText: String,
    orbSize: Dp,
    compact: Boolean = false,
    ouch: Boolean = false,
    isGodPack: Boolean = false,
    glintX: Float = 0f,
    gazeOffset: Offset = Offset.Zero,
    tearProgress: Float = 0f,
    tearDir: Int = 1,
    tearYNormalized: FloatArray? = null,
    modifier: Modifier = Modifier,
) {
    val scaleFactor = if (compact) 0.92f else 1.38f
    val clipShape: Shape = if (tearProgress > 0.002f && tearYNormalized != null) {
        FoilTornBodyShape(tearProgress, tearDir, tearYNormalized)
    } else {
        FoilPackShape()
    }

    Box(
        modifier = modifier
            .clip(clipShape)
            .background(
                if (isGodPack) {
                    Brush.linearGradient(
                        listOf(
                            Color(0xFFFFDA6A),
                            Color(0xFF473766),
                            Color(0xFF1C172E),
                            Color(0xFFFFD666),
                        )
                    )
                } else {
                    Brush.radialGradient(
                        colors = listOf(
                            theme.highlight,
                            theme.color,
                            theme.shadow,
                        ),
                    )
                }
            ),
    ) {
        // 镀铝压纹 + 热压竖条纹 + 动态斜向金属高光带 + 撕裂银白内唇
        Canvas(modifier = Modifier.fillMaxSize()) {
            val crimpH = size.height * 0.068f
            drawRect(
                color = Color.Black.copy(alpha = 0.24f),
                topLeft = Offset.Zero,
                size = Size(size.width, crimpH),
            )
            drawRect(
                color = Color.Black.copy(alpha = 0.28f),
                topLeft = Offset(0f, size.height - crimpH),
                size = Size(size.width, crimpH),
            )
            var x = 0f
            while (x < size.width) {
                drawLine(
                    color = Color.White.copy(alpha = 0.14f),
                    start = Offset(x, 0f),
                    end = Offset(x, crimpH),
                    strokeWidth = 1.2f,
                )
                drawLine(
                    color = Color.White.copy(alpha = 0.14f),
                    start = Offset(x, size.height - crimpH),
                    end = Offset(x, size.height),
                    strokeWidth = 1.2f,
                )
                x += 4.5f
            }
            // 斜向金属流光带（随 3D 倾角 glintX 实时偏移）
            val shift = glintX.coerceIn(-1.5f, 1.5f) * size.width * 0.28f
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.White.copy(alpha = 0.24f),
                        Color.White.copy(alpha = 0.08f),
                        Color.Transparent,
                    ),
                    start = Offset(shift - size.width * 0.15f, size.height * 0.08f),
                    end = Offset(shift + size.width * 1.05f, size.height * 0.78f),
                )
            )
            // 两侧立体弧面高光边缘
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.White.copy(alpha = 0.16f),
                    0.12f to Color.Transparent,
                    0.88f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.22f),
                )
            )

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
                    color = Color(0xFFE8EEF8).copy(alpha = 0.92f),
                    style = Stroke(width = 3.2f),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = (9 * scaleFactor).dp, vertical = (11 * scaleFactor).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // 顶部 TEAR SEAL + 虚线撕拉引导线
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "◀ TEAR SEAL ⟶",
                    fontSize = (6.2f * scaleFactor).sp,
                    letterSpacing = (0.8f * scaleFactor).sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White.copy(alpha = 0.88f),
                )
                Spacer(modifier = Modifier.height((3 * scaleFactor).dp))
                Canvas(modifier = Modifier.fillMaxWidth().height(1.dp)) {
                    drawLine(
                        color = Color.White.copy(alpha = 0.56f),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, 0f),
                        strokeWidth = 1.5f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f), 0f),
                    )
                }
            }

            // .bbox-pouch-foil-frame 内框：ANIBOX + tag + 光环内活体小怪物
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = (5 * scaleFactor).dp)
                    .clip(RoundedCornerShape((6 * scaleFactor).dp))
                    .background(Color.Black.copy(alpha = 0.14f))
                    .border(
                        width = 0.8.dp,
                        color = Color.White.copy(alpha = 0.26f),
                        shape = RoundedCornerShape((6 * scaleFactor).dp),
                    )
                    .padding((6 * scaleFactor).dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "ANIBOX",
                        fontSize = (10f * scaleFactor).sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (0.7f * scaleFactor).sp,
                        color = Color.White,
                    )
                    Text(
                        text = tagText,
                        fontSize = (6.0f * scaleFactor).sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isGodPack) Color(0xFFFFE699) else Color.White.copy(alpha = 0.92f),
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0x55080C1C))
                            .border(
                                0.6.dp,
                                if (isGodPack) Color(0xB8FFDA76) else Color.White.copy(alpha = 0.32f),
                                RoundedCornerShape(999.dp),
                            )
                            .padding(horizontal = (5 * scaleFactor).dp, vertical = (1.5f * scaleFactor).dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(top = (8 * scaleFactor).dp)
                        .size(orbSize * 1.30f)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                listOf(Color.White.copy(alpha = 0.24f), Color.Transparent)
                            )
                        )
                        .border(0.8.dp, Color.White.copy(alpha = 0.24f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    BoxEmblemOrb(
                        stressed = ouch,
                        gazeOffset = gazeOffset,
                        modifier = Modifier.size(orbSize),
                    )
                }
            }

            // 底部丝印
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "MEDIA VAULT",
                        fontSize = (5.8f * scaleFactor).sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White.copy(alpha = 0.82f),
                    )
                    Text(
                        text = "5 CARDS",
                        fontSize = (5.8f * scaleFactor).sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White.copy(alpha = 0.82f),
                    )
                }
                Text(
                    text = "UNWATCHED BLIND BOX",
                    fontSize = (4.8f * scaleFactor).sp,
                    color = Color.White.copy(alpha = 0.62f),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 被撕开的顶部铝箔封条层（随撕裂卷曲掀翻，并在撕开瞬间抛物线飞离）。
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
        modifier = modifier
            .clip(flapShape)
            .background(
                if (isGodPack) {
                    Brush.horizontalGradient(listOf(Color(0xFFFFDA6A), Color(0xFF3E305C), Color(0xFFFFD666)))
                } else {
                    Brush.linearGradient(listOf(theme.highlight, theme.color, theme.shadow))
                }
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val crimpH = size.height * 0.068f
            drawRect(
                color = Color.Black.copy(alpha = 0.24f),
                topLeft = Offset.Zero,
                size = Size(size.width, crimpH),
            )
            // 铝箔卷曲高光反光
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.18f),
                    0.16f to Color.White.copy(alpha = 0.40f),
                    0.22f to Color.Transparent,
                )
            )
        }
        Text(
            text = "◀ TEAR SEAL ⟶",
            fontSize = 8.5.sp,
            letterSpacing = 1.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White.copy(alpha = 0.85f),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 15.dp),
        )
    }
}
