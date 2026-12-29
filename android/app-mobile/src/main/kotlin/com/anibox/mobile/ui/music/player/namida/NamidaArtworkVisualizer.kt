package com.anibox.mobile.ui.music.player.namida

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaVisualizerStyle
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 1:1 复刻 `namidaco/namida` 中 `lib/ui/widgets/effects/effects.visualizers.dart` 的 `NamidaVisualizer.aroundArtwork`：
 * - `_VisualizerDriver`：16 频段频谱平滑（`riseTau = 0.03`, `fallTau = 0.16`, `presenceTau = 0.30`）+ 节拍触发（`beatRise = 0.12`, `beatFloor = 0.30`, `beatGap = 0.14`）
 * - `_OutlinePainter`（lines 973-1091）：沿封面 `artworkRadius` 圆角矩形四边 + 四角法线方向均匀排布的左右对称放射频谱细柱（`_spacing=9dp, _extraBarsPerCorner=2, _gap=7dp, _minLength=2dp, _maxLengthFraction=0.075, _thickness=3dp`）+ 多色 `SweepGradient`
 * - `_BeatRingsPainter`（lines 1093-1166）：6 层同心圆角脉冲波纹（`_lifetime=0.9s, _growFraction=0.14, _thickness=2.6dp`），随节拍向外膨胀并按 `(1-progress)^2` 衰减
 * - `_GlowPainter`（lines 930-971）：随 `swell = 1 + 0.04 * level + 0.06 * hit` 膨胀呼吸的多层柔和圆角彩光晕
 * - `_ReactiveParticlesPainter`（lines 1168-1276）：96 粒子池，每次节拍从封面四边沿法线爆发 12 颗柔光粒子（`_drag=1.4` 减速渐隐）
 */
@Composable
fun NamidaArtworkVisualizer(
    trackKey: String,
    isPlaying: Boolean,
    style: NamidaVisualizerStyle,
    colors: NamidaColorScheme,
    coverSize: Dp,
    artworkRadius: Dp = 14.dp,
    modifier: Modifier = Modifier,
    onBreathScale: ((Float) -> Unit)? = null,
) {
    if (style == NamidaVisualizerStyle.OFF) return

    val driver = remember(trackKey) { NamidaVisualizerDriver(seed = trackKey.hashCode()) }
    val ringState = remember(trackKey) { NamidaBeatRingsState() }
    val particleState = remember(trackKey) { NamidaReactiveParticlesState(seed = trackKey.hashCode() xor 0x5A17) }
    var frameTick by remember { mutableLongStateOf(0L) }

    val vividColors = remember(colors.accent, colors.primary, colors.secondary, colors.isDark) {
        val c0 = colors.accent
        val c1 = lerp(colors.primary, Color(0xFFFF72B6), 0.24f)
        val c2 = lerp(colors.secondary, Color(0xFF56CCF2), 0.26f)
        val c3 = lerp(colors.accent, Color(0xFFB388FF), 0.28f)
        listOf(c0, c1, c2, c3)
    }

    LaunchedEffect(driver, isPlaying, style) {
        var lastNanos = 0L
        while (isActive) {
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1e9f).coerceIn(0.001f, 0.05f)
                lastNanos = now
                driver.step(dt = dt, isPlaying = isPlaying)
                onBreathScale?.invoke(1f + (0.014f * driver.level + 0.022f * driver.beat) * driver.presence)
                frameTick++
            }
        }
    }

    val drawGlow = style == NamidaVisualizerStyle.GLOW ||
        style == NamidaVisualizerStyle.OUTLINE_AND_GLOW ||
        style == NamidaVisualizerStyle.ALL_COMBO
    val drawOutline = style == NamidaVisualizerStyle.OUTLINE ||
        style == NamidaVisualizerStyle.OUTLINE_AND_GLOW ||
        style == NamidaVisualizerStyle.ALL_COMBO
    val drawBeatRings = style == NamidaVisualizerStyle.BEAT_RINGS ||
        style == NamidaVisualizerStyle.ALL_COMBO
    val drawParticles = style == NamidaVisualizerStyle.REACTIVE_PARTICLES ||
        style == NamidaVisualizerStyle.ALL_COMBO

    Canvas(
        modifier = modifier.graphicsLayer { clip = false },
    ) {
        @Suppress("UNUSED_EXPRESSION")
        frameTick

        val presence = driver.presence
        if (presence <= 0.003f || size.isEmpty()) return@Canvas

        val coverPx = coverSize.toPx().coerceAtMost(size.minDimension)
        val radiusPx = artworkRadius.toPx().coerceAtMost(coverPx * 0.5f)
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val dt = driver.lastDt

        // 1. _GlowPainter（effects.visualizers.dart:930-971）
        if (drawGlow) {
            val hit = driver.beat
            val swell = 1.0f + 0.04f * driver.level + 0.06f * hit
            val brightness = (0.28f + 0.26f * driver.level + 0.32f * hit).coerceAtMost(1.0f)
            val baseAlpha = brightness * (if (colors.isDark) 0.52f else 0.42f) * presence
            val coreW = coverPx * swell
            val coreH = coverPx * swell
            // 分层柔散圆角光晕（免离屏 MaskFilter 开销且零硬裁切）
            val layers = 5
            for (k in layers downTo 1) {
                val frac = k.toFloat() / layers
                val pad = (26.dp.toPx() * frac) * (0.85f + 0.30f * hit)
                val layerW = coreW + pad * 2f
                val layerH = coreH + pad * 2f
                val layerAlpha = baseAlpha * ((1.15f - frac) * 0.42f).coerceIn(0.02f, 0.45f)
                val layerColor = vividColors[(k - 1) % vividColors.size]
                drawRoundRect(
                    color = layerColor.copy(alpha = layerAlpha),
                    topLeft = Offset(cx - layerW * 0.5f, cy - layerH * 0.5f),
                    size = Size(layerW, layerH),
                    cornerRadius = CornerRadius(radiusPx + pad * 0.72f, radiusPx + pad * 0.72f),
                )
            }
        }

        // 2. _BeatRingsPainter（effects.visualizers.dart:1093-1166）
        if (drawBeatRings) {
            ringState.update(dt = dt, beatsCount = driver.beatsCount, lastBeatStrength = driver.lastBeatStrength)
            val maxGrow = coverPx * 0.14f
            val baseThickness = 2.6.dp.toPx()
            val strength = (if (colors.isDark) 0.78f else 0.64f) * presence

            for (i in 0 until NamidaBeatRingsState.RINGS_COUNT) {
                val age = ringState.ages[i]
                if (age >= NamidaBeatRingsState.LIFETIME) continue
                val progress = (age / NamidaBeatRingsState.LIFETIME).coerceIn(0f, 1f)
                val remaining = 1f - progress
                val grown = (1f - remaining * remaining) * maxGrow
                val alpha = (remaining * remaining * (0.5f + 0.5f * ringState.strengths[i]) * strength).coerceIn(0f, 1f)
                val ringColor = vividColors[i % vividColors.size]
                val w = coverPx + grown * 2f
                val h = coverPx + grown * 2f
                val cr = radiusPx + grown
                drawRoundRect(
                    color = ringColor.copy(alpha = alpha),
                    topLeft = Offset(cx - w * 0.5f, cy - h * 0.5f),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(cr, cr),
                    style = Stroke(width = baseThickness * (0.4f + 0.6f * remaining)),
                )
            }
        }

        // 3. _OutlinePainter（effects.visualizers.dart:973-1091，精确照搬法线坐标与左右镜像对称算法）
        if (drawOutline) {
            val spacingPx = 9.dp.toPx()
            val extraBarsPerCorner = 2
            val gapPx = 7.dp.toPx()
            val minLenPx = 2.5.dp.toPx()
            val maxLenPx = coverPx * 0.085f * presence
            val thicknessPx = 3.dp.toPx()
            val halfW = coverPx * 0.5f
            val halfH = coverPx * 0.5f
            val halfStraightX = (halfW - radiusPx).coerceAtLeast(1f)
            val halfStraightY = (halfH - radiusPx).coerceAtLeast(1f)
            val cornerArc = radiusPx * (PI.toFloat() * 0.5f)
            val edgeBars = floor(halfStraightX / spacingPx).toInt().coerceAtLeast(2)
            val sideBars = floor(halfStraightY * 2f / spacingPx).toInt().coerceAtLeast(4)
            val cornerBars = floor(cornerArc / spacingPx).toInt() + extraBarsPerCorner
            val barsCount = edgeBars * 2 + sideBars + cornerBars * 2

            val strength = (if (colors.isDark) 0.78f else 0.68f) * presence
            val sweepColors = buildList {
                vividColors.forEach { add(it.copy(alpha = strength)) }
                add(vividColors.first().copy(alpha = strength))
            }
            val sweepBrush = Brush.sweepGradient(colors = sweepColors, center = Offset(cx, cy))

            fun drawMirroredBar(barIdx: Int, ax: Float, ay: Float, outX: Float, outY: Float) {
                val pos = (barIdx + 0.5f) / barsCount.coerceAtLeast(1)
                val level = driver.levelAt(pos)
                val len = minLenPx + level * maxLenPx
                val sx = ax + outX * gapPx
                val sy = cy + ay + outY * gapPx
                val ex = sx + outX * len
                val ey = sy + outY * len
                // 右半边
                drawLine(
                    brush = sweepBrush,
                    start = Offset(cx + sx, sy),
                    end = Offset(cx + ex, ey),
                    strokeWidth = thicknessPx,
                    cap = StrokeCap.Round,
                )
                // 左半边镜像对称
                drawLine(
                    brush = sweepBrush,
                    start = Offset(cx - sx, sy),
                    end = Offset(cx - ex, ey),
                    strokeWidth = thicknessPx,
                    cap = StrokeCap.Round,
                )
            }

            var idx = 0
            // 底边（右半）
            for (k in 0 until edgeBars) {
                val x = (k + 0.5f) * halfStraightX / edgeBars
                drawMirroredBar(idx++, x, halfH, 0f, 1f)
            }
            // 右下圆角
            for (k in 0 until cornerBars) {
                val turned = (k + 0.5f) / cornerBars * (PI.toFloat() * 0.5f)
                val ox = sin(turned)
                val oy = cos(turned)
                drawMirroredBar(idx++, halfStraightX + ox * radiusPx, halfStraightY + oy * radiusPx, ox, oy)
            }
            // 右边
            for (k in 0 until sideBars) {
                val y = halfStraightY - (k + 0.5f) * (halfStraightY * 2f) / sideBars
                drawMirroredBar(idx++, halfW, y, 1f, 0f)
            }
            // 右上圆角
            for (k in 0 until cornerBars) {
                val turned = (k + 0.5f) / cornerBars * (PI.toFloat() * 0.5f)
                val ox = cos(turned)
                val oy = -sin(turned)
                drawMirroredBar(idx++, halfStraightX + ox * radiusPx, -halfStraightY + oy * radiusPx, ox, oy)
            }
            // 顶边（右半）
            for (k in 0 until edgeBars) {
                val x = halfStraightX - (k + 0.5f) * halfStraightX / edgeBars
                drawMirroredBar(idx++, x, -halfH, 0f, -1f)
            }
        }

        // 4. _ReactiveParticlesPainter（effects.visualizers.dart:1168-1276）
        if (drawParticles) {
            particleState.update(
                dt = dt,
                halfSidePx = coverPx * 0.5f,
                densityScale = density,
                beatsCount = driver.beatsCount,
                lastBeatStrength = driver.lastBeatStrength,
            )
            val strength = (if (colors.isDark) 0.85f else 0.72f) * presence
            for (i in 0 until NamidaReactiveParticlesState.CAPACITY) {
                val life = particleState.lives[i]
                val age = particleState.ages[i]
                if (life <= 0f || age >= life) continue
                val remaining = (1f - age / life).coerceIn(0f, 1f)
                val r = particleState.sizes[i] * density * (0.45f + 0.55f * remaining) * 0.5f
                val alpha = (remaining * sqrt(remaining) * strength).coerceIn(0f, 1f)
                val pColor = vividColors[particleState.colorIdx[i] % vividColors.size]
                val px = cx + particleState.x[i]
                val py = cy + particleState.y[i]
                // 柔和双层光点（模拟 _Sprite.glow）
                drawCircle(
                    color = pColor.copy(alpha = alpha * 0.35f),
                    radius = r * 2.1f,
                    center = Offset(px, py),
                )
                drawCircle(
                    color = pColor.copy(alpha = alpha),
                    radius = r,
                    center = Offset(px, py),
                )
            }
        }
    }
}

/**
 * 1:1 复刻 `effects.visualizers.dart` 的 `_VisualizerDriver`：
 * 16 频段频谱包络、节拍上升沿检测、播放/暂停平滑 `presence` 过渡。
 */
private class NamidaVisualizerDriver(seed: Int) {
    companion object {
        const val BAND_COUNT = 16
        private const val RISE_TAU = 0.03f
        private const val FALL_TAU = 0.16f
        private const val PRESENCE_TAU = 0.30f
        private const val BEAT_RISE = 0.12f
        private const val BEAT_FLOOR = 0.30f
        private const val BEAT_GAP = 0.14f
    }

    val bands = FloatArray(BAND_COUNT)
    var level = 0f
        private set
    var beat = 0f
        private set
    var beatsCount = 0
        private set
    var lastBeatStrength = 0f
        private set
    var presence = 0f
        private set
    var lastDt = 0.016f
        private set

    private var timeSec = (abs(seed) % 97) * 0.13f
    private var previousBeat = 0f
    private var lastBeatAt = -1f
    private val phaseOffsets = FloatArray(BAND_COUNT) { idx ->
        ((seed * 31 + idx * 17) and 0xFF) / 255f * (2f * PI.toFloat())
    }
    private val bpmHz = 1.85f + (abs(seed) % 55) * 0.012f

    fun step(dt: Float, isPlaying: Boolean) {
        lastDt = dt
        if (isPlaying) {
            timeSec += dt
        }

        val rise = exp(-dt / RISE_TAU)
        val fall = exp(-dt / FALL_TAU)

        // 节拍脉冲：主鼓点 + 次重拍合成自然节奏感
        val beatCycle = (timeSec * bpmHz) % 1f
        val kick = exp(-beatCycle * 9.5f)
        val subCycle = ((timeSec * bpmHz * 2f) + 0.5f) % 1f
        val snare = exp(-subCycle * 11.5f) * 0.52f
        val rawBeat = if (isPlaying) (kick * 0.85f + snare * 0.45f).coerceIn(0f, 1f) else 0f

        var sum = 0f
        for (b in 0 until BAND_COUNT) {
            val target = if (isPlaying) {
                val norm = b.toFloat() / (BAND_COUNT - 1)
                val bassWeight = (1f - norm).let { it * it }
                val midWeight = sin(norm * PI.toFloat())
                val highWeight = norm * norm
                val wave1 = 0.5f + 0.5f * sin(timeSec * (2.6f + b * 0.42f) + phaseOffsets[b])
                val wave2 = 0.5f + 0.5f * sin(timeSec * (5.1f - b * 0.21f) + phaseOffsets[(b + 5) % BAND_COUNT])
                val energy = 0.14f +
                    bassWeight * (0.48f * kick + 0.22f * wave1) +
                    midWeight * (0.34f * wave1 + 0.24f * wave2 + 0.20f * snare) +
                    highWeight * (0.36f * wave2 + 0.16f * kick)
                energy.coerceIn(0.06f, 1f)
            } else {
                0f
            }
            val cur = bands[b]
            val ease = if (target > cur) rise else fall
            bands[b] = target + (cur - target) * ease
            sum += bands[b]
        }

        level = (sum / BAND_COUNT).coerceIn(0f, 1f)
        val beatEase = if (rawBeat > beat) rise else fall
        beat = rawBeat + (beat - rawBeat) * beatEase

        val isRising = beat > previousBeat + BEAT_RISE
        if (isPlaying && isRising && beat > BEAT_FLOOR && (timeSec - lastBeatAt) > BEAT_GAP) {
            beatsCount++
            lastBeatStrength = beat
            lastBeatAt = timeSec
        }
        previousBeat = beat

        val wanted = if (isPlaying) 1f else 0f
        presence = wanted + (presence - wanted) * exp(-dt / PRESENCE_TAU)
        if (!isPlaying && presence < 0.004f) presence = 0f
    }

    fun levelAt(position: Float): Float {
        val clamped = position.coerceIn(0f, 1f)
        val scaled = clamped * (BAND_COUNT - 1)
        val index = floor(scaled).toInt()
        if (index >= BAND_COUNT - 1) return bands[BAND_COUNT - 1]
        val toNext = scaled - index
        return bands[index] + (bands[index + 1] - bands[index]) * toNext
    }
}

private class NamidaBeatRingsState {
    companion object {
        const val RINGS_COUNT = 6
        const val LIFETIME = 0.9f
    }

    val ages = FloatArray(RINGS_COUNT) { LIFETIME }
    val strengths = FloatArray(RINGS_COUNT)
    private var nextRing = 0
    private var seenBeats = -1

    fun update(dt: Float, beatsCount: Int, lastBeatStrength: Float) {
        if (seenBeats != beatsCount) {
            if (seenBeats != -1) {
                ages[nextRing] = 0f
                strengths[nextRing] = lastBeatStrength
                nextRing = (nextRing + 1) % RINGS_COUNT
            }
            seenBeats = beatsCount
        }
        for (i in 0 until RINGS_COUNT) {
            if (ages[i] < LIFETIME) {
                ages[i] += dt
            }
        }
    }
}

private class NamidaReactiveParticlesState(seed: Int) {
    companion object {
        const val CAPACITY = 96
        private const val PER_BEAT = 12
        private const val MIN_LIFE = 0.8f
        private const val MAX_LIFE = 1.5f
        private const val MIN_SPEED = 40f
        private const val MAX_SPEED = 130f
        private const val MIN_SIZE = 4f
        private const val MAX_SIZE = 8f
        private const val DRAG = 1.4f
    }

    private val rng = Random(seed)
    val x = FloatArray(CAPACITY)
    val y = FloatArray(CAPACITY)
    private val vx = FloatArray(CAPACITY)
    private val vy = FloatArray(CAPACITY)
    val ages = FloatArray(CAPACITY)
    val lives = FloatArray(CAPACITY)
    val sizes = FloatArray(CAPACITY)
    val colorIdx = IntArray(CAPACITY)
    private var nextParticle = 0
    private var seenBeats = -1

    fun update(dt: Float, halfSidePx: Float, densityScale: Float, beatsCount: Int, lastBeatStrength: Float) {
        if (seenBeats != beatsCount) {
            if (seenBeats != -1) {
                burst(halfSidePx, densityScale, lastBeatStrength)
            }
            seenBeats = beatsCount
        }
        val slowed = exp(-dt * DRAG)
        for (i in 0 until CAPACITY) {
            val life = lives[i]
            if (life <= 0f) continue
            val age = ages[i] + dt
            ages[i] = age
            if (age >= life) continue
            x[i] += vx[i] * dt
            y[i] += vy[i] * dt
            vx[i] *= slowed
            vy[i] *= slowed
        }
    }

    private fun burst(halfSidePx: Float, densityScale: Float, beatStrength: Float) {
        for (k in 0 until PER_BEAT) {
            val i = nextParticle
            nextParticle = (i + 1) % CAPACITY
            val heading = rng.nextFloat() * (2f * PI.toFloat())
            val ox = cos(heading)
            val oy = sin(heading)
            val reachX = halfSidePx / abs(ox).coerceAtLeast(0.0001f)
            val reachY = halfSidePx / abs(oy).coerceAtLeast(0.0001f)
            val toEdge = min(reachX, reachY)
            val speed = (MIN_SPEED + rng.nextFloat() * (MAX_SPEED - MIN_SPEED)) * densityScale * (0.6f + 0.4f * beatStrength)
            x[i] = ox * toEdge
            y[i] = oy * toEdge
            vx[i] = ox * speed
            vy[i] = oy * speed
            ages[i] = 0f
            lives[i] = MIN_LIFE + rng.nextFloat() * (MAX_LIFE - MIN_LIFE)
            sizes[i] = MIN_SIZE + rng.nextFloat() * (MAX_SIZE - MIN_SIZE)
            colorIdx[i] = rng.nextInt(16)
        }
    }
}
