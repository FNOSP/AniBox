package com.anibox.mobile.ui.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.random.Random

/** 240Hz 子步进阻尼弹簧（1:1 复刻 BlindBoxStageEngine.ts SpringValue） */
class SpringValue(
    initial: Float = 0f,
    response: Float = 0.5f,
    bounce: Float = 0f,
) {
    var x: Float = initial
    var to: Float = initial
    var v: Float = 0f
    var k: Float = 0f
    var c: Float = 0f

    init {
        configure(response, bounce)
    }

    fun configure(response: Float, bounce: Float = 0f): SpringValue {
        val r = response.coerceAtLeast(0.02f)
        val omega = (2f * PI.toFloat()) / r
        k = omega * omega
        c = (4f * PI.toFloat() * (1f - bounce)) / r
        return this
    }

    fun snap(value: Float) {
        x = value
        to = value
        v = 0f
    }

    fun step(dt: Float) {
        v += (k * (to - x) - c * v) * dt
        x += v * dt
    }
}

enum class BlindBoxStagePhase {
    ENTER,
    IDLE,
    OPEN,
    SPREAD,
}

enum class BlindBoxCardPhase {
    INSIDE,
    EJECTED,
    ORBIT,
    FANNED,
}

data class BlindBoxBanner(
    val kicker: String,
    val title: String,
)

data class FanSlot(
    val x: Float,
    val y: Float,
    val z: Float,
    val rz: Float,
    val s: Float,
)

class StageCardState(
    val entry: BlindBoxCardEntry,
    val idx: Int,
    val slot: Int,
    initX: Float,
    initY: Float,
    initZ: Float,
    initRz: Float,
) {
    var phase: BlindBoxCardPhase = BlindBoxCardPhase.INSIDE
    var revealed: Boolean = false
    var flippedAt: Float = -10f
    var depthRank: Int = idx + 1

    val x = SpringValue(initX, 0.55f, 0.22f)
    val y = SpringValue(initY, 0.55f, 0.22f)
    val z = SpringValue(initZ, 0.55f, 0.22f)
    val rx = SpringValue(0f, 0.55f, 0.22f)
    val ry = SpringValue(0f, 0.55f, 0.22f)
    val rz = SpringValue(initRz, 0.55f, 0.22f)
    val s = SpringValue(0.92f, 0.55f, 0.22f)
    val flip = SpringValue(180f, 0.46f, 0.24f)

    var fan: FanSlot? = null
    var orbitStart: Float = 0f
    var startX: Float = 0f
    var startY: Float = 0f
    var ejectVy: Float = 0f
    var startRz: Float = 0f
    var ringAngle: Float = 0f
    var endAngle: Float = 0f

    fun allSprings(): List<SpringValue> = listOf(x, y, z, rx, ry, rz, s, flip)
}

class ShockRingParticle(
    val x: Float,
    val y: Float,
    val r0: Float,
    val r1: Float,
    var age: Float,
    val life: Float,
    val color: Color,
    val width: Float,
)

class SparkParticle(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    val gravity: Float,
    var age: Float,
    val life: Float,
    val scale: Float,
    var rot: Float,
    val spin: Float,
    val color: Color,
)

class ConfettiBit(
    val shapeIdx: Int, // 0: circle, 1: rect, 2: star
    val color: Color,
    var insidePouch: Boolean = true,
    var lx: Float = 50f,
    var ly: Float = 15f,
    var lz: Float = 5f,
    var x: Float = 0f,
    var y: Float = 0f,
    var z: Float = 0f,
    var vx: Float = 0f,
    var vy: Float = 0f,
    var vz: Float = 0f,
    var upSpeed: Float = 1200f,
    var spreadAngle: Float = 0f,
    var burstSpeed: Float = 1200f,
    var rot: Float = 0f,
    var spin: Float = 0f,
    var dragCoeff: Float = 0.01f,
    var flutterAmp: Float = 1200f,
    var driftX: Float = 0f,
    var scale: Float = 1f,
    var phase: Float = 0f,
    var age: Float = -1f,
    var alive: Boolean = true,
)

class LightJetRibbon(
    val midX: Float,
    val angle: Float,
    val ux: Float,
    val uy: Float,
    val phase: Float,
    val color: Color,
    var active: Boolean = false,
    val growth: SpringValue = SpringValue(0f, 0.38f, 0.28f),
)

class LightJetMote(
    var bandIdx: Int = -1,
    var u: Float = Random.nextFloat(),
    val v: Float = Random.nextFloat() * 0.6f + 0.2f,
    val speed: Float = 0.35f + Random.nextFloat() * 0.25f,
    val radius: Float = 2.6f + Random.nextFloat() * 2.4f,
)

val BLIND_BOX_RAINBOW_COLORS = listOf(
    Color(0xFFFF3D6E),
    Color(0xFFFF8A3D),
    Color(0xFFFFD34D),
    Color(0xFF4FD9A0),
    Color(0xFF4FB2FF),
    Color(0xFF8B6CFF),
    Color(0xFFFF5CC8),
)

/**
 * 1:1 复刻桌面端 BlindBoxStageEngine.ts 的完整拆包舞台物理引擎与状态机。
 */
class BlindBoxStageController(
    private val sound: BlindBoxSoundPlayer,
    initialTheme: BlindBoxPackTheme,
) {
    companion object {
        const val TEAR_SEGMENTS = 36
        const val RIBBON_COUNT = 28
        const val ORBIT_DURATION = 1.15f
    }

    // 对外观察的 UI 快照状态
    var phase by mutableStateOf(BlindBoxStagePhase.ENTER)
        private set
    var currentTheme by mutableStateOf(initialTheme)
        private set
    var currentRoll by mutableStateOf<BlindBoxPackRoll?>(null)
        private set
    var hint by mutableStateOf("按住顶部封口横向拖动撕开，或直接点击拆包")
        private set
    var banner by mutableStateOf<BlindBoxBanner?>(null)
        private set
    var zoomedCardKey by mutableStateOf<String?>(null)
        private set
    var unrevealedCount by mutableIntStateOf(5)
        private set
    var frameTick by mutableLongStateOf(0L)
        private set

    // 舞台与卡包尺寸（像素）
    var stageWidthPx: Float = 1080f
    var stageHeightPx: Float = 1920f
    var packWidthPx: Float = 620f
    var packHeightPx: Float = 898f
    var cardBaseWidthPx: Float = 520f

    // 卡包位姿弹簧
    val packX = SpringValue(0f, 0.7f, 0.28f)
    val packY = SpringValue(0f, 0.7f, 0.28f)
    val packRx = SpringValue(0f, 0.7f, 0.28f)
    val packRy = SpringValue(0f, 0.7f, 0.28f)
    val packRz = SpringValue(0f, 0.7f, 0.28f)
    val squeeze = SpringValue(0f, 0.3f, 0.45f)

    // 撕拉状态弹簧
    val tearP = SpringValue(0f, 0.10f, 0f)
    val tearZAngle = SpringValue(0f, 0.28f, 0.35f)
    val tearXAngle = SpringValue(0f, 0.30f, 0.20f)
    val jetGlow = SpringValue(0f, 0.45f, 0f)
    var tearDir: Int = 1
        private set
    private var prevTearP: Float = 0f
    var tearYNormalized: FloatArray = FloatArray(TEAR_SEGMENTS + 1) { 0.115f }
        private set

    // 交互与表情状态
    var isHoldingTear by mutableStateOf(false)
        private set
    var isTearing by mutableStateOf(false)
        private set
    var packVisible by mutableStateOf(true)
        private set
    var gazeOffset by mutableStateOf(Offset.Zero)
        private set

    // 摇包验包光晕
    var peekAuraColor by mutableStateOf(Color.Transparent)
        private set
    var peekAuraAlpha by mutableFloatStateOf(0f)
        private set
    private var peekAuraEndSec: Float = 0f

    // 封条掀飞与袋身坠落
    var stripFlightActive: Boolean = false
        private set
    var stripFlightX: Float = 0f
    var stripFlightY: Float = 0f
    var stripFlightVx: Float = 0f
    var stripFlightVy: Float = 0f
    var stripFlightRz: Float = 0f
    var stripFlightVrz: Float = 0f
    var stripFlightRx: Float = 0f
    var stripFlightVrx: Float = 0f

    var packFallActive: Boolean = false
        private set
    var packFallY: Float = 0f
    var packFallVy: Float = 0f

    // 舞台震动（Stage Impact）
    var impactOffsetX: Float = 0f
        private set
    var impactOffsetY: Float = 0f
        private set
    private var impactEndSec: Float = 0f
    private var impactStrength: Float = 0f

    // 彩虹流光、卡牌与粒子
    val jetRibbons = mutableListOf<LightJetRibbon>()
    val jetMotes = List(10) { LightJetMote() }
    val cards = mutableListOf<StageCardState>()
    val shockRings = mutableListOf<ShockRingParticle>()
    val sparkParticles = mutableListOf<SparkParticle>()
    val confettiBits = mutableListOf<ConfettiBit>()

    // 内部计时器与触摸状态
    var clockSec: Float = 0f
        private set
    var openedAtSec: Float = 0f
        private set
    private var enterEndSec: Float = 0f
    private var bannerEndSec: Float = 0f
    private var orbitStartedAt: Float = 0f
    private var nextIdleNudgeSec: Float = 4.6f
    private var lastShakeAtSec: Float = -2f
    private var sparkCarry: Float = 0f
    private var jetDrained: Boolean = false

    // 放大卡片时的触控倾斜把玩
    var zoomTiltX: Float = 0f
    var zoomTiltY: Float = 0f
    // 触摸倾斜目标（在卡包上拖动/按住时）
    private var pointerNormX: Float = 0f
    private var pointerNormY: Float = 0f
    private var pointerActive: Boolean = false
    private var dragStartP: Float = 0f
    private var dragAccumX: Float = 0f
    private var dragAccumY: Float = 0f
    private var dragMoved: Boolean = false
    private var dragStartedInTearZone: Boolean = true

    fun updateStageSize(widthPx: Float, heightPx: Float, packW: Float, packH: Float) {
        if (widthPx <= 1f || heightPx <= 1f) return
        stageWidthPx = widthPx
        stageHeightPx = heightPx
        packWidthPx = packW
        packHeightPx = packH
        cardBaseWidthPx = packW * 0.84f
        for (c in cards) {
            if (c.fan != null) {
                c.fan = computeFanSlot(c)
            }
        }
    }

    fun startFreshPack(roll: BlindBoxPackRoll, theme: BlindBoxPackTheme) {
        cards.clear()
        shockRings.clear()
        sparkParticles.clear()
        confettiBits.clear()
        zoomedCardKey = null
        zoomTiltX = 0f
        zoomTiltY = 0f

        currentRoll = roll
        currentTheme = theme
        phase = BlindBoxStagePhase.ENTER
        unrevealedCount = roll.entries.size
        banner = null
        bannerEndSec = 0f
        hint = "按住顶部封口横向拖动撕开，或直接点击拆包"

        packVisible = true
        isHoldingTear = false
        isTearing = false
        packFallActive = false
        packFallY = 0f
        packFallVy = 0f
        stripFlightActive = false
        orbitStartedAt = 0f
        jetDrained = false
        prevTearP = 0f
        tearDir = 1
        peekAuraAlpha = 0f
        peekAuraEndSec = 0f

        generateTearLine()
        initLightJet()
        preloadConfetti(roll.isGodPack)

        listOf(packX, packY, packRx, packRy, packRz).forEach {
            it.configure(0.70f, 0.28f)
            it.snap(0f)
        }
        squeeze.configure(0.30f, 0.45f).snap(0f)
        tearP.configure(0.10f, 0f).snap(0f)
        tearZAngle.configure(0.28f, 0.35f).snap(0f)
        tearXAngle.configure(0.30f, 0.20f).snap(0f)
        jetGlow.configure(0.45f, 0f).snap(0f)

        // 右侧立体旋入舞台（对齐 BlindBoxStageEngine.ts:1178）
        packX.x = stageWidthPx * 0.52f
        packY.x = -42f
        packRy.x = -190f
        packRz.x = 14f

        enterEndSec = clockSec + 0.68f
        sound.packArrive()
        frameTick++
    }

    private fun generateTearLine() {
        val slope = rand(-0.042f, 0.042f)
        val arch = rand(-0.022f, 0.022f)
        val waveFreq = rand(1.6f, 3.2f)
        val wavePhase = rand(0f, 2f * PI.toFloat())
        val waveAmp = rand(0.003f, 0.009f)
        val startY = rand(0.108f, 0.132f)
        var drift = 0f
        val arr = FloatArray(TEAR_SEGMENTS + 1)
        for (i in 0..TEAR_SEGMENTS) {
            val normX = (i.toFloat() / TEAR_SEGMENTS) * 2f - 1f
            drift = (drift + rand(-0.002f, 0.002f) + if (Random.nextFloat() < 0.07f) rand(-0.010f, 0.010f) else 0f)
                .coerceIn(-0.018f, 0.018f)
            val microTooth = rand(-0.0035f, 0.0035f) + if (Random.nextFloat() < 0.15f) rand(-0.009f, 0.009f) else 0f
            val baseY = startY + slope * normX + arch * (1f - normX * normX) +
                waveAmp * sin(normX * waveFreq * PI.toFloat() + wavePhase) + drift
            arr[i] = (baseY + microTooth).coerceIn(0.082f, 0.185f)
        }
        tearYNormalized = arr
    }

    private fun initLightJet() {
        jetRibbons.clear()
        val colorOffset = Random.nextInt(BLIND_BOX_RAINBOW_COLORS.size)
        for (j in 0 until RIBBON_COUNT) {
            val frac = (j + 0.5f) / RIBBON_COUNT
            val spread = (frac - 0.5f) * 1.18f + rand(-0.015f, 0.015f)
            val angle = atan2(spread, 1f)
            jetRibbons += LightJetRibbon(
                midX = frac,
                angle = angle,
                ux = sin(angle),
                uy = -cos(angle),
                phase = j * 0.35f + rand(-0.1f, 0.1f),
                color = BLIND_BOX_RAINBOW_COLORS[(j + colorOffset) % BLIND_BOX_RAINBOW_COLORS.size],
            )
        }
        jetMotes.forEach { it.bandIdx = -1 }
    }

    private fun preloadConfetti(isGodPack: Boolean) {
        confettiBits.clear()
        val count = if (isGodPack) 140 else 96
        val palette = if (isGodPack) {
            listOf(
                Color(0xFFFFD454),
                Color(0xFFFFF4B8),
                Color(0xFFFF66DC),
                Color(0xFF5CE6FF),
                Color(0xFFA288FF),
                Color.White,
            )
        } else {
            BLIND_BOX_RAINBOW_COLORS + Color.White
        }
        for (i in 0 until count) {
            confettiBits += ConfettiBit(
                shapeIdx = i % 3,
                color = palette[i % palette.size],
                alive = false,
            )
        }
    }

    private fun launchConfetti() {
        confettiBits.forEachIndexed { i, bit ->
            val lx = rand(8f, 92f)
            val termVel = 260f + 400f * Random.nextFloat().pow(1.5f)
            bit.alive = true
            bit.insidePouch = true
            bit.lx = lx
            bit.ly = sampleTearY(tearYNormalized, lx / 100f) * 100f + rand(1f, 14f)
            bit.lz = rand(4f, 7f)
            bit.upSpeed = rand(900f, 2200f)
            bit.spreadAngle = ((lx - 50f) / 50f + rand(-0.45f, 0.45f)) * 0.72f
            bit.burstSpeed = rand(520f, 1950f)
            bit.rot = rand(0f, 360f)
            bit.spin = rand(-640f, 640f)
            bit.dragCoeff = 2200f / (termVel * termVel)
            bit.flutterAmp = rand(650f, 1600f)
            bit.driftX = sign(lx - 50f) * rand(-120f, 520f)
            bit.scale = rand(0.9f, 1.75f)
            bit.phase = rand(0f, 2f * PI.toFloat())
            bit.age = if (i < 36) 0f else -rand(0f, 0.22f)
        }
    }

    fun onPackDragStart(touchInStage: Offset, localYFrac: Float = 0.15f) {
        if (phase == BlindBoxStagePhase.ENTER) {
            phase = BlindBoxStagePhase.IDLE
            squeeze.v -= 6f
            listOf(packX, packY, packRx, packRy, packRz).forEach { it.configure(0.28f, 0.25f) }
        }
        if (phase != BlindBoxStagePhase.IDLE) return
        pointerActive = true
        updatePointerNorm(touchInStage)
        dragStartP = tearP.to
        dragAccumX = 0f
        dragAccumY = 0f
        dragMoved = false
        // 顶部 34% 封口区域（或已经撕开一部分）直接进入撕拉；中下部允许先 3D 立体倾斜把玩，大幅横向划动同样触发撕拉
        dragStartedInTearZone = localYFrac <= 0.34f || tearP.to > 0.02f
        sound.grab()
    }

    fun onPackDrag(dragAmount: Offset, touchInStage: Offset) {
        if (phase != BlindBoxStagePhase.IDLE) return
        updatePointerNorm(touchInStage)
        dragAccumX += dragAmount.x
        dragAccumY += dragAmount.y

        if (!dragMoved) {
            if (hypot(dragAccumX.toDouble(), dragAccumY.toDouble()) < 10.0) return
            dragMoved = true
            tearP.configure(0.10f, 0f)
        }

        // 中下部按住把玩时，只有在明显横向大幅滑动（> 42px）时才开始撕口，否则自由 3D 倾斜赏玩
        if (!dragStartedInTearZone && tearP.to <= 0.001f) {
            if (abs(dragAccumX) < 44f || abs(dragAccumX) < abs(dragAccumY) * 1.15f) {
                return
            }
            dragStartedInTearZone = true
        }

        if (tearP.to <= 0.001f) {
            if (abs(dragAccumX) < 12f || abs(dragAccumX) < abs(dragAccumY) * 0.5f) return
            tearDir = if (dragAccumX < 0f) -1 else 1
        }

        if (!isHoldingTear) {
            sound.ouch()
        }
        isHoldingTear = true
        isTearing = true
        peekAuraAlpha = 0f

        val deltaP = (if (dragStartP > 0f) abs(dragAccumX) else dragAccumX * tearDir) / (packWidthPx * 0.82f)
        tearP.to = (dragStartP + deltaP).coerceIn(tearP.to, 1f)
        tearZAngle.to = 6f + tearP.to * 15f + (-dragAccumY * 0.12f).coerceIn(-6f, 22f)
        tearXAngle.to = -(8f + tearP.to * 24f) - (-dragAccumY * 0.16f).coerceIn(0f, 24f)
    }

    fun onPackDragEnd() {
        pointerActive = false
        gazeOffset = Offset.Zero
        if (phase != BlindBoxStagePhase.IDLE) return
        if (!dragMoved) return
        if (tearP.to > 0.52f) {
            autoCompleteTear(0.18f)
            return
        }
        sound.let { if (isHoldingTear) it.relief() else it.boing() }
        isHoldingTear = false
        isTearing = false
        tearZAngle.to = 3f + tearP.to * 10f
        tearXAngle.to = -tearP.to * 14f
    }

    fun onPackTap() {
        if (phase == BlindBoxStagePhase.ENTER) {
            phase = BlindBoxStagePhase.IDLE
            listOf(packX, packY, packRx, packRy, packRz).forEach { it.configure(0.28f, 0.25f) }
        }
        if (phase != BlindBoxStagePhase.IDLE) return
        if (tearP.to <= 0.001f) {
            tearDir = if (Random.nextBoolean()) 1 else -1
        }
        if (!isHoldingTear) sound.ouch()
        isHoldingTear = true
        isTearing = true
        peekAuraAlpha = 0f
        autoCompleteTear(if (tearP.to > 0f) 0.18f else 0.44f)
    }

    private fun autoCompleteTear(responseSec: Float) {
        tearP.configure(responseSec, 0f)
        tearP.to = 1f
        tearZAngle.to = rand(14f, 30f)
        tearXAngle.to = -rand(20f, 44f)
    }

    fun shakePackPeek() {
        val roll = currentRoll ?: return
        if ((phase != BlindBoxStagePhase.IDLE && phase != BlindBoxStagePhase.ENTER) || tearP.to > 0.05f) return
        if (clockSec - lastShakeAtSec < 0.32f) return
        lastShakeAtSec = clockSec
        if (phase == BlindBoxStagePhase.ENTER) phase = BlindBoxStagePhase.IDLE

        val topRarity = roll.topRarity
        val auraCol = if (roll.isGodPack) Color(0xCCFFC63A) else topRarity.auraColor
        val dir = if (Random.nextBoolean()) 1f else -1f

        packRz.v += dir * (210f + roll.maxRank * 35f)
        packX.v += dir * 240f
        packY.v -= 150f
        squeeze.v += 11f

        sound.shake(roll.maxRank)
        peekAuraColor = auraCol
        peekAuraAlpha = 1f
        peekAuraEndSec = clockSec + 1.35f

        val sparkCol = if (roll.isGodPack) Color(0xFFFFD454) else topRarity.shockColor
        val colors = if (roll.isGodPack) {
            listOf(Color(0xFFFFD454), Color(0xFFFF66DC), Color(0xFF5CE6FF), Color.White)
        } else {
            listOf(sparkCol, Color.White)
        }
        repeat(4) {
            val sx = stageWidthPx * 0.5f + packX.x + rand(-packWidthPx * 0.34f, packWidthPx * 0.34f)
            val sy = stageHeightPx * 0.46f + packY.x - packHeightPx * 0.38f
            emitSparks(
                sx = sx,
                sy = sy,
                count = 4 + roll.maxRank,
                colors = colors,
                speedMin = 90f,
                speedMax = 280f + roll.maxRank * 35f,
                gravity = 420f,
            )
        }

        val label = if (roll.isGodPack) "高分全闪气息" else topRarity.peekName
        hint = "验包感应：封口透出【$label】"
    }

    private fun triggerPackBurst() {
        val roll = currentRoll ?: return
        phase = BlindBoxStagePhase.OPEN
        openedAtSec = clockSec
        peekAuraAlpha = 0f
        tearP.snap(1f)

        if (roll.isGodPack) {
            showBanner("HIGH SCORE PACK", "高分神作盲盒包 惊喜连发", 3.4f)
        }

        packRx.configure(0.30f, 0f).to = 0f
        packRy.configure(0.30f, 0f).to = 0f

        // 顶部封条抛物线飞出
        stripFlightActive = true
        stripFlightX = 0f
        stripFlightY = 0f
        stripFlightVx = tearDir * 280f
        stripFlightVy = -1880f
        stripFlightRz = tearZAngle.x
        stripFlightVrz = 520f
        stripFlightRx = tearXAngle.x
        stripFlightVrx = -320f

        packY.v += 320f
        packRz.v -= tearDir * 40f

        launchConfetti()

        val mx = stageWidthPx * 0.5f + packX.x
        val my = stageHeightPx * 0.46f + packY.x - packHeightPx * 0.34f
        shockRings += ShockRingParticle(
            x = mx,
            y = my,
            r0 = packWidthPx * 0.22f,
            r1 = packWidthPx * 1.38f,
            age = 0f,
            life = 0.46f,
            color = if (roll.isGodPack) Color(0xFFFFD454) else Color(0xFF5CE6FF),
            width = 9f,
        )
        shockRings += ShockRingParticle(
            x = mx,
            y = my,
            r0 = packWidthPx * 0.18f,
            r1 = packWidthPx * 1.68f,
            age = -0.05f,
            life = 0.52f,
            color = Color(0xFFFF66DC),
            width = 6f,
        )
        emitSparks(
            sx = mx,
            sy = my,
            count = 32,
            colors = listOf(Color(0xFFFFD454), Color.White, Color(0xFF5CE6FF), Color(0xFFFF66DC), Color(0xFF4FD9A0)),
            speedMin = 180f,
            speedMax = 640f,
            gravity = 540f,
            scaleMin = 0.8f,
            scaleMax = 1.55f,
        )
        triggerStageImpact(if (roll.isGodPack) BlindBoxRarity.HIDDEN else BlindBoxRarity.UR)

        spawnPackCards(roll)
        sound.burst(roll.isGodPack)
        hint = "点击或划过卡背翻开盲盒"
    }

    private fun spawnPackCards(roll: BlindBoxPackRoll) {
        cards.clear()
        val maxTearY = tearYNormalized.maxOrNull() ?: 0.13f
        val startY = packY.x + packHeightPx * (maxTearY + 0.38f - 0.5f)
        roll.entries.forEachIndexed { idx, entry ->
            cards += StageCardState(
                entry = entry,
                idx = idx,
                slot = roll.entries.size - 1 - idx,
                initX = packX.x,
                initY = startY,
                initZ = 3.5f - idx * 1.75f,
                initRz = packRz.x,
            )
        }
        unrevealedCount = cards.size
    }

    private fun computeFanSlot(c: StageCardState): FanSlot {
        val total = cards.size.coerceAtLeast(1)
        val offsetIdx = c.slot - (total - 1) / 2f
        val vw = stageWidthPx
        val vh = stageHeightPx
        val baseW = cardBaseWidthPx.coerceAtLeast(240f)

        // 竖屏窄视口下采用紧凑叠层扇形，一屏完整展示 5 张卡，不溢出屏幕左右边界
        val isPortrait = vw < vh * 0.9f
        val s = if (isPortrait) {
            ((vw * 0.44f) / baseW).coerceIn(0.46f, 0.78f)
        } else {
            ((vw - 96f) / (baseW * (1f + max(1, total - 1) * 1.04f))).coerceIn(0.56f, 1.0f)
        }
        val scaledW = baseW * s
        val maxHalfSpan = (vw * 0.5f - scaledW * 0.54f).coerceAtLeast(20f)
        val halfEnds = ((total - 1) / 2f).coerceAtLeast(1f)
        val idealStep = if (isPortrait) {
            min(scaledW * 0.58f, maxHalfSpan / halfEnds)
        } else {
            min(scaledW * 1.06f, maxHalfSpan / halfEnds)
        }
        val isTight = idealStep < scaledW * 0.96f

        return FanSlot(
            x = offsetIdx * idealStep,
            y = -vh * 0.02f + offsetIdx * offsetIdx * (if (isTight) 16f else 8f) * s,
            z = if (isTight) offsetIdx * 28f else 0f,
            rz = offsetIdx * (if (isTight) 7.2f else 2.2f),
            s = s,
        )
    }

    private fun beginCardOrbit() {
        orbitStartedAt = clockSec
        sound.swirl(ORBIT_DURATION.toDouble())
        val total = cards.size.coerceAtLeast(1)
        for (c in cards) {
            val f = computeFanSlot(c)
            c.fan = f
            c.phase = BlindBoxCardPhase.ORBIT
            c.orbitStart = clockSec + c.idx * 0.03f
            c.startX = c.x.x
            c.startY = c.y.x
            c.ejectVy = c.y.v
            c.startRz = c.rz.x
            c.ringAngle = (-c.slot * 2f * PI.toFloat()) / total
            c.endAngle = (PI.toFloat() / 2f) - (c.slot - (total - 1) / 2f) * 0.55f
            c.s.to = f.s
            listOf(c.x, c.y, c.z, c.rx, c.ry, c.rz).forEach { sp ->
                sp.k = 0f
                sp.c = 0f
                sp.v = 0f
            }
        }
    }

    fun flipCardByKey(key: String) {
        val card = cards.firstOrNull { it.entry.key == key } ?: return
        flipCard(card)
    }

    fun flipCard(c: StageCardState) {
        if (c.revealed) return
        c.revealed = true
        c.flippedAt = clockSec
        val rarity = c.entry.rarity

        c.flip.configure(if (rarity.rank >= 4) 0.58f else 0.44f, 0.25f)
        c.flip.to = 0f
        c.z.v += if (rarity.rank >= 4) 480f else 240f
        c.y.v -= if (rarity.rank >= 4) 220f else 120f

        sound.cardFlip(rarity)
        spawnFlipBurst(c)
        triggerStageImpact(rarity)

        if (rarity.rank >= 5) {
            showBanner(
                kicker = if (rarity == BlindBoxRarity.HIDDEN) "HIDDEN RARE HIT" else "UR RARE HIT",
                title = "${if (rarity == BlindBoxRarity.HIDDEN) "秘藏编号款" else "全息虹彩"}  ${c.entry.title}",
                durationSec = 2.8f,
            )
        }

        unrevealedCount = cards.count { !it.revealed }
        if (unrevealedCount == 0) {
            hint = "点击任意已翻开卡牌放大检视并前往详情页"
        }
    }

    fun onCardClicked(c: StageCardState) {
        if (c.phase != BlindBoxCardPhase.FANNED) return
        if (!c.revealed) {
            flipCard(c)
            return
        }
        if (clockSec - c.flippedAt < 0.22f) return
        sound.click()
        if (zoomedCardKey == c.entry.key) {
            zoomedCardKey = null
        } else {
            zoomedCardKey = c.entry.key
            zoomTiltX = 0f
            zoomTiltY = 0f
        }
    }

    fun clearZoom() {
        if (zoomedCardKey != null) {
            sound.click()
            zoomedCardKey = null
            zoomTiltX = 0f
            zoomTiltY = 0f
        }
    }

    fun getZoomedEntry(): BlindBoxCardEntry? =
        cards.firstOrNull { it.entry.key == zoomedCardKey }?.entry

    /** 在扇形展台上划过手指时自动命中并连续翻开未翻开的卡背 */
    fun handleSpreadSwipe(touchInStage: Offset) {
        if (phase != BlindBoxStagePhase.SPREAD || zoomedCardKey != null) return
        val cxStage = stageWidthPx * 0.5f
        val cyStage = stageHeightPx * 0.46f
        // 按视觉层级从上到下命中
        val sorted = cards.filter { it.phase == BlindBoxCardPhase.FANNED }.sortedByDescending { it.z.x }
        for (c in sorted) {
            val w = cardBaseWidthPx * c.s.x
            val h = w * 1.4f
            val cardCx = cxStage + c.x.x
            val cardCy = cyStage + c.y.x
            if (abs(touchInStage.x - cardCx) <= w * 0.46f && abs(touchInStage.y - cardCy) <= h * 0.46f) {
                if (!c.revealed) {
                    flipCard(c)
                }
                break
            }
        }
    }

    private fun spawnFlipBurst(c: StageCardState) {
        val rarity = c.entry.rarity
        if (rarity.rank <= 1 && c.entry.foilVariant == null) return
        val sx = stageWidthPx * 0.5f + c.x.x
        val sy = stageHeightPx * 0.46f + c.y.x
        val baseR = packWidthPx * 0.30f

        when (rarity) {
            BlindBoxRarity.HIDDEN -> {
                listOf(Color(0xFFFF5CD6), Color(0xFFFFD454), Color(0xFF5CE6FF)).forEachIndexed { i, col ->
                    shockRings += ShockRingParticle(
                        x = sx,
                        y = sy,
                        r0 = baseR * 0.35f,
                        r1 = baseR * (2.3f + i * 0.45f),
                        age = -i * 0.055f,
                        life = 0.58f,
                        color = col,
                        width = 9f - i * 1.6f,
                    )
                }
                emitSparks(
                    sx = sx,
                    sy = sy,
                    count = 36,
                    colors = listOf(Color(0xFFFFD454), Color(0xFFFF66DC), Color(0xFF5CE6FF), Color.White, Color(0xFFA98CFF)),
                    speedMin = 170f,
                    speedMax = 620f,
                    gravity = 520f,
                    scaleMin = 0.85f,
                    scaleMax = 1.65f,
                )
            }
            BlindBoxRarity.UR -> {
                listOf(Color(0xFFFFD454), Color.White).forEachIndexed { i, col ->
                    shockRings += ShockRingParticle(
                        x = sx,
                        y = sy,
                        r0 = baseR * 0.35f,
                        r1 = baseR * (2.05f + i * 0.35f),
                        age = -i * 0.05f,
                        life = 0.50f,
                        color = col,
                        width = 8f - i * 2f,
                    )
                }
                emitSparks(
                    sx = sx,
                    sy = sy,
                    count = 26,
                    colors = listOf(Color(0xFFFFD454), Color(0xFFFFF3B0), Color(0xFFFF9E44), Color.White),
                    speedMin = 150f,
                    speedMax = 520f,
                    gravity = 560f,
                    scaleMin = 0.75f,
                    scaleMax = 1.45f,
                )
            }
            else -> {
                val col = rarity.shockColor
                shockRings += ShockRingParticle(
                    x = sx,
                    y = sy,
                    r0 = baseR * 0.35f,
                    r1 = baseR * 1.65f,
                    age = 0f,
                    life = 0.42f,
                    color = col,
                    width = 6f,
                )
                emitSparks(
                    sx = sx,
                    sy = sy,
                    count = if (rarity.rank >= 3) 20 else 12,
                    colors = listOf(col, Color.White),
                    speedMin = 110f,
                    speedMax = 380f,
                    gravity = 620f,
                )
            }
        }
    }

    private fun triggerStageImpact(rarity: BlindBoxRarity) {
        if (rarity.rank < 5) return
        impactStrength = if (rarity == BlindBoxRarity.HIDDEN) 16f else 10f
        impactEndSec = clockSec + 0.32f
    }

    private fun showBanner(kicker: String, title: String, durationSec: Float) {
        banner = BlindBoxBanner(kicker, title)
        bannerEndSec = clockSec + durationSec
    }

    private fun emitSparks(
        sx: Float,
        sy: Float,
        count: Int,
        colors: List<Color>,
        speedMin: Float = 120f,
        speedMax: Float = 420f,
        gravity: Float = 680f,
        lifeMin: Float = 0.26f,
        lifeMax: Float = 0.62f,
        scaleMin: Float = 0.55f,
        scaleMax: Float = 1.25f,
    ) {
        repeat(count) {
            val ang = rand(0f, 2f * PI.toFloat())
            val spd = rand(speedMin, speedMax)
            sparkParticles += SparkParticle(
                x = sx,
                y = sy,
                vx = cos(ang) * spd,
                vy = sin(ang) * spd - rand(20f, 90f),
                gravity = gravity,
                age = 0f,
                life = rand(lifeMin, lifeMax),
                scale = rand(scaleMin, scaleMax),
                rot = rand(0f, 2f * PI.toFloat()),
                spin = rand(-8f, 8f),
                color = colors[Random.nextInt(colors.size)],
            )
        }
    }

    private fun updatePointerNorm(touchInStage: Offset) {
        pointerNormX = ((touchInStage.x / stageWidthPx.coerceAtLeast(1f)) * 2f - 1f).coerceIn(-1f, 1f)
        pointerNormY = ((touchInStage.y / stageHeightPx.coerceAtLeast(1f)) * 2f - 1f).coerceIn(-1f, 1f)
        gazeOffset = Offset(pointerNormX, pointerNormY)
    }

    /** 每帧主循环（240Hz 子步进积分 + 粒子与光束更新） */
    fun stepFrame(dtRaw: Float) {
        val dt = dtRaw.coerceIn(0.001f, 0.05f)
        clockSec += dt

        if (phase == BlindBoxStagePhase.ENTER && clockSec >= enterEndSec) {
            phase = BlindBoxStagePhase.IDLE
        }
        if (banner != null && clockSec >= bannerEndSec) {
            banner = null
        }
        if (peekAuraAlpha > 0f && clockSec >= peekAuraEndSec) {
            peekAuraAlpha = (peekAuraAlpha - dt * 2.6f).coerceAtLeast(0f)
        }
        if (clockSec < impactEndSec) {
            val remain = ((impactEndSec - clockSec) / 0.32f).coerceIn(0f, 1f)
            val mag = impactStrength * remain
            impactOffsetX = sin(clockSec * 92f) * mag
            impactOffsetY = cos(clockSec * 78f) * mag * 0.7f
        } else {
            impactOffsetX = 0f
            impactOffsetY = 0f
        }

        // 卡包待机/撕拉目标位姿
        squeeze.to = if (isTearing && phase == BlindBoxStagePhase.IDLE) 1f else 0f
        if (phase == BlindBoxStagePhase.ENTER || phase == BlindBoxStagePhase.IDLE) {
            val tiltDamp = if (isTearing) 0.35f else 1f
            packY.to = sin(clockSec * 1.4f) * 14f
            packRy.to = if (pointerActive) pointerNormX * 28f * tiltDamp else sin(clockSec * 0.75f) * 7.5f
            packRx.to = if (pointerActive) -pointerNormY * 18f * tiltDamp - squeeze.x * 5f else cos(clockSec * 0.6f) * 3.5f
            packRz.to = sin(clockSec * 0.9f) * 1.8f - if (isTearing && tearP.x > 0f) tearDir * tearP.x * 3.2f else 0f

            if (phase == BlindBoxStagePhase.IDLE && !pointerActive && tearP.to < 1f && clockSec > nextIdleNudgeSec) {
                packRz.v += (if (Random.nextBoolean()) 1f else -1f) * 68f
                if (tearP.to > 0f) tearZAngle.v += 110f
                nextIdleNudgeSec = clockSec + rand(4.2f, 7.0f)
            }
        }

        // 240Hz 子步进弹簧积分
        val allSprings = ArrayList<SpringValue>(64)
        allSprings += packX
        allSprings += packY
        allSprings += packRx
        allSprings += packRy
        allSprings += packRz
        allSprings += squeeze
        allSprings += tearP
        allSprings += tearZAngle
        allSprings += tearXAngle
        allSprings += jetGlow
        for (r in jetRibbons) allSprings += r.growth
        for (c in cards) allSprings.addAll(c.allSprings())

        val substeps = max(1, ceil(dt * 240f).toInt())
        val subDt = dt / substeps
        repeat(substeps) {
            for (sp in allSprings) sp.step(subDt)
        }

        // 撕裂进度反馈：摩擦音效 + 撕口火花 + 流光激活 + 到达终点引爆
        if (phase == BlindBoxStagePhase.IDLE && tearP.x > 0f) {
            val p = tearP.x.coerceIn(0f, 1f)
            val dp = p - prevTearP
            prevTearP = p
            if (dp > 0.001f) {
                sound.ripPulse((dp / dt / 2.2f).coerceIn(0f, 1f))
                packRz.v += rand(-1f, 1f) * min(dp, 0.02f) * 760f
                packY.v += dp * 380f
                tearZAngle.v += dp * 260f
                squeeze.v += dp * 16f
                for (r in jetRibbons) if (r.active) r.growth.v += dp * 5.5f

                sparkCarry += dp * 40f
                val emitCount = min(5, sparkCarry.toInt())
                if (emitCount > 0) {
                    sparkCarry -= emitCount
                    val tipFrac = if (tearDir > 0) p else 1f - p
                    val tipYFrac = sampleTearY(tearYNormalized, tipFrac)
                    val sx = stageWidthPx * 0.5f + packX.x + (tipFrac - 0.5f) * packWidthPx
                    val sy = stageHeightPx * 0.46f + packY.x + (tipYFrac - 0.5f) * packHeightPx
                    emitSparks(
                        sx = sx,
                        sy = sy,
                        count = emitCount,
                        colors = listOf(Color.White, Color(0xFFDCE8FF), Color(0xFFFFD454), Color(0xFF5CE6FF), Color(0xFFFF66DC)),
                        speedMin = 70f,
                        speedMax = 240f,
                        gravity = 640f,
                        lifeMin = 0.18f,
                        lifeMax = 0.40f,
                        scaleMin = 0.45f,
                        scaleMax = 0.95f,
                    )
                }
            }
            if (p > 0.985f && tearP.to >= 1f) {
                triggerPackBurst()
            }
        }

        // 彩虹流光生长与消散
        val released = phase == BlindBoxStagePhase.OPEN || phase == BlindBoxStagePhase.SPREAD
        if (released && clockSec - openedAtSec > 0.92f) {
            jetDrained = true
        }
        jetGlow.to = if ((phase == BlindBoxStagePhase.IDLE && tearP.x > 0.01f) || (released && !jetDrained)) 1f else 0f
        if (jetGlow.x > 0.004f || jetGlow.to > 0f) {
            val tipFrac = if (tearDir > 0) tearP.x else 1f - tearP.x
            for (r in jetRibbons) {
                if (phase == BlindBoxStagePhase.IDLE && tearP.x > 0f) {
                    if (if (tearDir > 0) r.midX < tipFrac else r.midX > tipFrac) {
                        r.active = true
                    }
                } else if (released) {
                    r.active = true
                }
                r.growth.to = if (r.active) 1f else 0f
            }
            val activeIndices = jetRibbons.indices.filter { jetRibbons[it].active }
            for (m in jetMotes) {
                m.u += dt * m.speed
                if (m.u > 1f || m.bandIdx !in jetRibbons.indices || !jetRibbons[m.bandIdx].active) {
                    if (m.u > 1f) m.u -= 1f
                    m.bandIdx = if (activeIndices.isNotEmpty()) activeIndices[Random.nextInt(activeIndices.size)] else -1
                }
            }
        }

        // 封条抛物线飞离
        if (stripFlightActive) {
            stripFlightVy += 2600f * dt
            stripFlightX += stripFlightVx * dt
            stripFlightY += stripFlightVy * dt
            stripFlightRz += stripFlightVrz * dt
            stripFlightRx += stripFlightVrx * dt
            if (clockSec - openedAtSec > 1.35f) {
                stripFlightActive = false
            }
        }

        // 袋身重力坠落
        if (phase == BlindBoxStagePhase.OPEN && !packFallActive && clockSec - openedAtSec > 0.02f) {
            packFallActive = true
            packFallY = 0f
            packFallVy = 1500f * (packHeightPx / 420f) * 0.65f
        }
        if (packFallActive) {
            packFallVy += 2800f * dt
            packFallY += packFallVy * dt
            packRz.to = tearDir * 9f
            if (packFallY > stageHeightPx) {
                packVisible = false
            }
        }

        // 5 张卡：弹出 → 螺旋轨道 → 扇形展台
        if (phase == BlindBoxStagePhase.OPEN && orbitStartedAt == 0f && cards.isNotEmpty() && cards.all { it.phase == BlindBoxCardPhase.EJECTED }) {
            val maxTearY = tearYNormalized.maxOrNull() ?: 0.13f
            val mouthY = packY.x + (if (packFallActive) packFallY else 0f) + packHeightPx * (maxTearY - 0.5f)
            val approxCardH = cardBaseWidthPx * 1.4f
            if (cards.all { it.y.x + approxCardH * 0.34f < mouthY }) {
                beginCardOrbit()
            }
        }

        for (c in cards) {
            val sinceOpen = clockSec - openedAtSec
            if (c.phase == BlindBoxCardPhase.INSIDE && sinceOpen > c.idx * 0.022f) {
                c.phase = BlindBoxCardPhase.EJECTED
                c.s.to = 1f
                c.y.k = 0f
                c.y.c = 1.2f
                c.y.v = -rand(1180f, 1360f) * (packHeightPx / 420f) * 0.62f
            } else if (c.phase == BlindBoxCardPhase.ORBIT) {
                stepCardOrbit(c)
            } else if (c.phase == BlindBoxCardPhase.FANNED) {
                val f = c.fan ?: computeFanSlot(c).also { c.fan = it }
                val isZoomed = zoomedCardKey == c.entry.key
                val anyZoomed = zoomedCardKey != null
                val idleWave = clockSec * 0.85f + c.idx * 1.9f

                if (isZoomed) {
                    val targetScale = min(
                        (stageWidthPx * 0.72f) / cardBaseWidthPx,
                        (stageHeightPx * 0.54f) / (cardBaseWidthPx * 1.4f),
                    ).coerceIn(0.85f, 1.38f)
                    c.x.to = 0f
                    c.y.to = -stageHeightPx * 0.02f
                    c.z.to = 220f
                    c.rz.to = 0f
                    c.s.to = targetScale
                    c.rx.to = zoomTiltX
                    c.ry.to = zoomTiltY
                } else if (anyZoomed) {
                    c.x.to = f.x * 1.12f
                    c.y.to = f.y + 42f
                    c.z.to = -180f
                    c.rz.to = f.rz
                    c.s.to = f.s * 0.84f
                    c.rx.to = 0f
                    c.ry.to = 0f
                } else {
                    c.x.to = f.x
                    c.s.to = f.s
                    c.y.to = f.y + sin(idleWave * 1.2f) * 8f
                    c.z.to = f.z
                    c.rz.to = f.rz
                    c.rx.to = cos(idleWave * 0.9f) * 4f
                    c.ry.to = sin(idleWave) * 7f
                }
            }
        }

        // Z 轴深度排序
        cards.sortedBy { it.z.x }.forEachIndexed { rankIdx, c -> c.depthRank = rankIdx + 1 }

        if (phase == BlindBoxStagePhase.OPEN && orbitStartedAt > 0f && clockSec > orbitStartedAt + ORBIT_DURATION + 0.16f) {
            phase = BlindBoxStagePhase.SPREAD
        }

        // 更新特效粒子
        stepParticles(dt)
        frameTick++
    }

    private fun stepCardOrbit(c: StageCardState) {
        val f = c.fan ?: return
        val u = ((clockSec - c.orbitStart) / ORBIT_DURATION).coerceIn(0f, 1f)
        val easeTurn = 1f - (1f - u) * (1f - u)
        val blendFan = smoothStep(0.52f, 1f, u)
        val ringWeight = sin(min(1f, u / 0.42f) * (PI.toFloat() / 2f)) * (1f - blendFan)

        val angle = c.endAngle + (1f - easeTurn) * (c.ringAngle - c.endAngle + PI.toFloat() * 2.5f)
        val sinA = sin(angle)
        val cosA = cos(angle)
        val radiusX = min(stageWidthPx * 0.34f, 400f)
        val elapsedOrbit = max(0f, clockSec - c.orbitStart)
        val decelY = c.startY + (c.ejectVy / 9f) * (1f - exp(-9f * elapsedOrbit))
        val centerY = decelY + (-stageHeightPx * 0.02f - decelY) * smoothStep(0f, 0.42f, u)

        c.x.x = c.startX * (1f - blendFan) + f.x * blendFan + cosA * radiusX * ringWeight
        c.y.x = centerY * (1f - blendFan) + f.y * blendFan + sinA * radiusX * 0.22f * ringWeight
        c.z.x = f.z * blendFan + sinA * 260f * ringWeight
        c.rz.x = c.startRz * (1f - blendFan) + f.rz * blendFan - cosA * 8f * ringWeight
        c.ry.x = -cosA * 26f * ringWeight
        c.rx.x = 7f * ringWeight

        if (u >= 1f) {
            c.phase = BlindBoxCardPhase.FANNED
            listOf(c.x, c.y, c.z, c.rx, c.ry, c.rz, c.s).forEach { it.configure(0.48f, 0.22f) }
            sound.cardLand(c.slot)
        }
    }

    private fun stepParticles(dt: Float) {
        val ringIt = shockRings.iterator()
        while (ringIt.hasNext()) {
            val r = ringIt.next()
            r.age += dt
            if (r.age >= r.life) ringIt.remove()
        }

        val sparkIt = sparkParticles.iterator()
        while (sparkIt.hasNext()) {
            val sp = sparkIt.next()
            sp.age += dt
            if (sp.age >= sp.life) {
                sparkIt.remove()
                continue
            }
            sp.vy += sp.gravity * dt
            sp.x += sp.vx * dt
            sp.y += sp.vy * dt
            sp.rot += sp.spin * dt
        }

        for (bit in confettiBits) {
            if (!bit.alive) continue
            bit.age += dt
            if (bit.age < 0f) continue
            if (bit.insidePouch) {
                bit.ly -= (bit.upSpeed * dt * 100f) / packHeightPx.coerceAtLeast(100f)
                bit.x = packX.x + ((bit.lx - 50f) / 100f) * packWidthPx
                bit.y = packY.x + (if (packFallActive) packFallY else 0f) + ((bit.ly - 50f) / 100f) * packHeightPx
                bit.z = bit.lz
                if (bit.ly < sampleTearY(tearYNormalized, bit.lx / 100f) * 100f - 1f) {
                    bit.insidePouch = false
                    bit.vx = sin(bit.spreadAngle) * bit.burstSpeed + bit.driftX
                    bit.vy = -cos(bit.spreadAngle) * bit.burstSpeed
                    bit.vz = rand(-180f, 220f)
                }
            } else {
                val speed = hypot(hypot(bit.vx.toDouble(), bit.vy.toDouble()), bit.vz.toDouble()).toFloat()
                val drag = exp(-bit.dragCoeff * speed * dt)
                bit.vx *= drag
                bit.vy = bit.vy * drag + 1650f * dt
                bit.vz *= drag
                bit.x += (bit.vx + sin(bit.age * 7f + bit.phase) * bit.flutterAmp * 0.14f) * dt
                bit.y += bit.vy * dt
                bit.z += bit.vz * dt
            }
            bit.rot += bit.spin * dt
            if (stageHeightPx * 0.46f + bit.y > stageHeightPx + 80f || bit.age > 4.8f) {
                bit.alive = false
            }
        }
    }

    private fun rand(min: Float, max: Float): Float = min + Random.nextFloat() * (max - min)

    private fun smoothStep(a: Float, b: Float, x: Float): Float {
        val k = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return k * k * (3f - 2f * k)
    }
}
