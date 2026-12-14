package com.anibox.mobile.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 1:1 复刻桌面端 BlindBoxPackModal.tsx + BlindBoxStageEngine.ts 完整三维拆包舞台：
 * - 4 色李萨如动态流动网格渐变背景（AGSL RuntimeShader / Canvas 平滑回退）
 * - 240Hz 子步进阻尼弹簧物理引擎：右侧旋入、呼吸漂浮、跟手 3D 倾角、摇包验包
 * - 随机锯齿撕裂曲线 + 顶部卷曲掀飞封条 + 28 道彩虹流光喷射 + 撕口火花 + 袋身重力坠落
 * - 5 张典藏卡从袋口弹出 → 3D 螺旋轨道旋转 → 扇形弧面展台 → 点击/划过连续翻牌 → 3D 弹簧放大把玩全息反光
 * - 礼花纸屑 + 稀有度扩散冲击波 + 舞台微震 + 荣耀横幅 + 实时 PCM 音效合成
 */
@Composable
fun BlindBoxPackModal(
    session: FnSession?,
    repository: FnMediaRepository?,
    theme: BlindBoxPackTheme,
    libItems: List<FnMediaItem>,
    trendingItems: List<DiscoverMediaItem>,
    libIndex: Map<String, FnMediaItem>,
    onThemeChange: (BlindBoxPackTheme) -> Unit = {},
    onOpenLib: (FnMediaItem) -> Unit,
    onOpenTmdb: (DiscoverMediaItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val density = LocalDensity.current

    val soundPlayer = remember(context) { BlindBoxSoundPlayer(context) }
    DisposableEffect(soundPlayer) {
        onDispose { soundPlayer.destroy() }
    }

    val controller = remember(soundPlayer) {
        BlindBoxStageController(sound = soundPlayer, initialTheme = theme)
    }
    val recentKeys = remember { mutableSetOf<String>() }

    var muted by remember { mutableStateOf(soundPlayer.isMuted) }
    var mode by remember {
        mutableStateOf(
            if (libItems.isNotEmpty()) BlindBoxFilterMode.UNWATCHED
            else if (trendingItems.isNotEmpty()) BlindBoxFilterMode.TRENDING
            else BlindBoxFilterMode.UNWATCHED
        )
    }

    val dealNextPack: (BlindBoxFilterMode, BlindBoxPackTheme) -> Unit = { targetMode, nextTheme ->
        val totalCap = (libItems.size + trendingItems.size).coerceAtLeast(1)
        if (recentKeys.size >= maxOf(5, (totalCap * 0.7f).toInt())) {
            recentKeys.clear()
        }
        val roll = drawBlindBoxPack(
            libItems = libItems,
            trendingItems = trendingItems,
            libIndex = libIndex,
            mode = targetMode,
            recentKeys = recentKeys,
            count = 5,
        )
        roll.entries.forEach { recentKeys += it.key }
        controller.startFreshPack(roll, nextTheme)
        onThemeChange(nextTheme)
    }

    // 首次进入发第一包
    LaunchedEffect(Unit) {
        dealNextPack(mode, theme)
    }

    // 60/120fps 帧循环驱动 240Hz 子步进物理引擎
    LaunchedEffect(controller) {
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                val dt = if (lastNs == 0L) 0.016f else (ns - lastNs) / 1_000_000_000f
                lastNs = ns
                controller.stepFrame(dt)
            }
        }
    }

    val hasAnyPool = libItems.isNotEmpty() || trendingItems.isNotEmpty()
    val activeTheme = controller.currentTheme
    val zoomedEntry = controller.getZoomedEntry()
    val tick = controller.frameTick

    Dialog(
        onDismissRequest = {
            if (zoomedEntry != null) controller.clearZoom() else onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 1. 桌面端同款通透浅色 4 色李萨如动态网格渐变背景（60-blindbox-pack.css:491，无黑幕遮罩）
            BlindBoxMeshBackground(
                colors = BLIND_BOX_STAGE_MESH_PALETTE,
                darkScrimAlpha = 0f,
                active = true,
                modifier = Modifier.fillMaxSize(),
            )

            // 2. 主内容容器
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(top = 10.dp, bottom = 16.dp),
            ) {
                // 中央 3D 舞台（铺满整个安全区，供卡包、流光、5 张卡螺旋轨道与粒子自由施展）
                if (!hasAnyPool) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "当前卡池暂无可抽取作品，请先连接媒体库或稍后刷新",
                            fontSize = 13.sp,
                            color = Color.White.copy(alpha = 0.82f),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 32.dp),
                        )
                    }
                } else {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                @Suppress("UNUSED_EXPRESSION")
                                tick
                                translationX = controller.impactOffsetX
                                translationY = controller.impactOffsetY
                            }
                            .pointerInput(controller.phase, zoomedEntry) {
                                detectTapGestures {
                                    if (controller.zoomedCardKey != null) {
                                        controller.clearZoom()
                                    }
                                }
                            }
                            .pointerInput(controller.phase, zoomedEntry) {
                                detectDragGestures(
                                    onDragEnd = {
                                        if (controller.zoomedCardKey != null) {
                                            controller.zoomTiltX = 0f
                                            controller.zoomTiltY = 0f
                                        }
                                    },
                                    onDragCancel = {
                                        controller.zoomTiltX = 0f
                                        controller.zoomTiltY = 0f
                                    },
                                    onDrag = { change, dragAmount ->
                                        if (controller.zoomedCardKey != null) {
                                            // 放大检视时手指拖动 3D 倾斜把玩全息反光
                                            change.consume()
                                            controller.zoomTiltY = (controller.zoomTiltY + dragAmount.x * 0.14f).coerceIn(-22f, 22f)
                                            controller.zoomTiltX = (controller.zoomTiltX - dragAmount.y * 0.14f).coerceIn(-18f, 18f)
                                        } else if (controller.phase == BlindBoxStagePhase.SPREAD) {
                                            // 扇形展台划过卡背连续翻开
                                            change.consume()
                                            controller.handleSpreadSwipe(change.position)
                                        }
                                    },
                                )
                            },
                    ) {
                        val stageW = with(density) { maxWidth.toPx() }
                        val stageH = with(density) { maxHeight.toPx() }
                        val packWidthDp = (maxWidth * 0.56f).coerceIn(196.dp, 244.dp)
                        val packHeightDp = packWidthDp / 0.69f
                        val packWPx = with(density) { packWidthDp.toPx() }
                        val packHPx = with(density) { packHeightDp.toPx() }
                        val cardBaseWidthDp = packWidthDp * 0.84f

                        LaunchedEffect(stageW, stageH, packWPx, packHPx) {
                            controller.updateStageSize(stageW, stageH, packWPx, packHPx)
                        }

                        // 2a. 卡包柔光背衬 + 摇包稀有度光晕
                        if (controller.packVisible) {
                            val auraCol = if (controller.peekAuraAlpha > 0.02f) {
                                controller.peekAuraColor
                            } else if (controller.currentRoll?.isGodPack == true) {
                                Color(0xFFFFC63A)
                            } else {
                                activeTheme.highlight
                            }
                            val auraStrength = if (controller.peekAuraAlpha > 0.02f) {
                                0.52f * controller.peekAuraAlpha
                            } else {
                                0.30f
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .offset(y = (-24).dp)
                                    .size(340.dp)
                                    .background(
                                        Brush.radialGradient(
                                            listOf(auraCol.copy(alpha = auraStrength), Color.Transparent)
                                        )
                                    ),
                            )
                        }

                        // 2b. 地面椭圆投影
                        val shadowAlpha = when {
                            controller.phase == BlindBoxStagePhase.ENTER || controller.phase == BlindBoxStagePhase.IDLE ->
                                (1f - abs(controller.packX.x) / 360f).coerceIn(0f, 1f)
                            controller.packFallActive ->
                                (1f - controller.packFallY / 220f).coerceIn(0f, 1f)
                            else -> 0f
                        }
                        if (shadowAlpha > 0.01f) {
                            val shadowScale = (1f - controller.packY.x / 400f).coerceIn(0.65f, 1.25f)
                            Box(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .offset(y = packHeightDp * 0.5f + 16.dp)
                                    .width(packWidthDp * 0.86f)
                                    .height(26.dp)
                                    .graphicsLayer {
                                        @Suppress("UNUSED_EXPRESSION")
                                        tick
                                        translationX = controller.packX.x
                                        scaleX = shadowScale
                                        scaleY = shadowScale
                                        alpha = shadowAlpha * 0.65f
                                    }
                                    .background(
                                        Brush.radialGradient(
                                            listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                                        )
                                    ),
                            )
                        }

                        // 2c. 28 道彩虹流光束（Light Jet）
                        BlindBoxLightJetCanvas(
                            controller = controller,
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(1f),
                        )

                        // 2d. 5 张 3D 典藏影视卡（螺旋出包 → 扇形展台 → 3D 放大检视）
                        val stageCenterOffsetY = -stageH * 0.04f
                        controller.cards.forEach { card ->
                            val isZoomed = controller.zoomedCardKey == card.entry.key
                            val isDimmed = controller.zoomedCardKey != null && !isZoomed
                            val cardZIndex = when {
                                isZoomed -> 40f
                                isDimmed -> 2f + card.idx * 0.1f
                                card.phase == BlindBoxCardPhase.ORBIT -> 5f + card.depthRank
                                else -> 5f + (controller.cards.size - card.idx)
                            }
                            val isFree = card.phase == BlindBoxCardPhase.FANNED || card.phase == BlindBoxCardPhase.ORBIT
                            val rx = if (isFree) card.rx.x else controller.packRx.x
                            val tiltRy = if (isFree) card.ry.x else controller.packRy.x
                            val totalRy = tiltRy + card.flip.x

                            Box(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .zIndex(cardZIndex)
                                    .width(cardBaseWidthDp)
                                    .graphicsLayer {
                                        @Suppress("UNUSED_EXPRESSION")
                                        tick
                                        translationX = card.x.x
                                        translationY = stageCenterOffsetY + card.y.x
                                        rotationZ = card.rz.x
                                        rotationX = rx
                                        rotationY = totalRy
                                        val perspScale = (1400f / (1400f - card.z.x).coerceAtLeast(360f)).coerceIn(0.68f, 1.35f)
                                        scaleX = card.s.x * perspScale
                                        scaleY = card.s.x * perspScale
                                        alpha = if (isDimmed) 0.42f else 1f
                                        cameraDistance = 14f * density.density
                                    }
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        enabled = card.phase == BlindBoxCardPhase.FANNED,
                                    ) {
                                        controller.onCardClicked(card)
                                    },
                            ) {
                                BlindBoxCardView(
                                    session = session,
                                    repository = repository,
                                    entry = card.entry,
                                    flipDeg = card.flip.x,
                                    tiltX = rx,
                                    tiltY = tiltRy,
                                    holoPhase = controller.clockSec * 0.5f,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }

                        // 2e. 立体镀铝补充包（袋身 + 顶部卷曲掀飞封条）
                        if (controller.packVisible || controller.stripFlightActive) {
                            val fallY = if (controller.packFallActive) controller.packFallY else 0f
                            val sq = controller.squeeze.x
                            val tipFrac = if (controller.tearDir > 0) controller.tearP.x else 1f - controller.tearP.x
                            val tipYFrac = sampleTearY(controller.tearYNormalized, tipFrac)
                            val rollIsGod = controller.currentRoll?.isGodPack == true

                            // 袋身
                            if (controller.packVisible) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .zIndex(12f)
                                        .width(packWidthDp)
                                        .aspectRatio(0.69f)
                                        .graphicsLayer {
                                            @Suppress("UNUSED_EXPRESSION")
                                            tick
                                            translationX = controller.packX.x
                                            translationY = stageCenterOffsetY + controller.packY.x + fallY
                                            rotationX = controller.packRx.x
                                            rotationY = controller.packRy.x
                                            rotationZ = controller.packRz.x
                                            scaleX = 1f + 0.03f * sq
                                            scaleY = 1f - 0.06f * sq
                                            cameraDistance = 14f * density.density
                                        }
                                        .shadow(
                                            elevation = if (controller.tearP.x > 0.02f) 14.dp else 26.dp,
                                            shape = FoilPackShape(),
                                        )
                                        .pointerInput(controller.currentRoll) {
                                            detectTapGestures {
                                                controller.onPackTap()
                                            }
                                        }
                                        .pointerInput(controller.currentRoll) {
                                            detectDragGestures(
                                                onDragStart = { pos ->
                                                    val inStage = Offset(
                                                        stageW * 0.5f - packWPx * 0.5f + pos.x,
                                                        stageH * 0.46f - packHPx * 0.5f + pos.y,
                                                    )
                                                    val localYFrac = (pos.y / packHPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                                    controller.onPackDragStart(inStage, localYFrac)
                                                },
                                                onDragEnd = { controller.onPackDragEnd() },
                                                onDragCancel = { controller.onPackDragEnd() },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    val inStage = Offset(
                                                        stageW * 0.5f - packWPx * 0.5f + change.position.x,
                                                        stageH * 0.46f - packHPx * 0.5f + change.position.y,
                                                    )
                                                    controller.onPackDrag(dragAmount, inStage)
                                                },
                                            )
                                        },
                                ) {
                                    FoilPouchFace(
                                        theme = activeTheme,
                                        tagText = if (rollIsGod) "GOD PACK" else "${activeTheme.name} ${activeTheme.code}",
                                        compact = false,
                                        ouch = controller.isHoldingTear,
                                        isGodPack = rollIsGod,
                                        glintX = (-controller.packRy.x * 0.08f).coerceIn(-1.5f, 1.5f),
                                        rotationYDeg = controller.packRy.x,
                                        gazeOffset = controller.gazeOffset,
                                        tearProgress = controller.tearP.x,
                                        tearDir = controller.tearDir,
                                        tearYNormalized = controller.tearYNormalized,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }

                            // 顶部卷曲掀飞封条（.bbox-tear-flap）
                            if (controller.tearP.x > 0.005f || controller.stripFlightActive) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .zIndex(14f)
                                        .width(packWidthDp)
                                        .aspectRatio(0.69f)
                                        .graphicsLayer {
                                            @Suppress("UNUSED_EXPRESSION")
                                            tick
                                            if (controller.stripFlightActive) {
                                                translationX = controller.packX.x + controller.stripFlightX
                                                translationY = stageCenterOffsetY + controller.packY.x + controller.stripFlightY
                                                rotationZ = controller.stripFlightRz * controller.tearDir
                                                rotationX = controller.stripFlightRx
                                            } else {
                                                translationX = controller.packX.x
                                                translationY = stageCenterOffsetY + controller.packY.x
                                                transformOrigin = TransformOrigin(tipFrac.coerceIn(0f, 1f), tipYFrac.coerceIn(0.05f, 0.25f))
                                                rotationZ = controller.packRz.x + controller.tearZAngle.x * controller.tearDir
                                                rotationX = controller.packRx.x + controller.tearXAngle.x
                                                rotationY = controller.packRy.x
                                            }
                                            cameraDistance = 14f * density.density
                                        },
                                ) {
                                    FoilTearFlapLayer(
                                        theme = activeTheme,
                                        isGodPack = rollIsGod,
                                        progress = if (controller.stripFlightActive) 1f else controller.tearP.x,
                                        dir = controller.tearDir,
                                        tearYNormalized = controller.tearYNormalized,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }

                        // 2f. 礼花纸屑 + 撕口火花 + 稀有度扩散冲击波层
                        BlindBoxEffectsCanvas(
                            controller = controller,
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(50f),
                        )
                    }
                }

                // 3. 顶部工具条（1:1 复刻桌面端半透明白玻璃胶囊 + 蓝渐变高亮，60-blindbox-pack.css:517-571）
                val boxInk = Color(0xFF0A1F44)
                val boxInk2 = Color(0xFF4E6A8F)
                val boxGlass = Color(0xADFFFFFF)
                val boxGlassStrong = Color(0xD6FFFFFF)
                val boxGlassLine = Color(0xE0FFFFFF)
                val accentBrush = Brush.linearGradient(listOf(Color(0xFF1573C4), Color(0xFF0D74CE)))

                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(boxGlass)
                            .border(1.dp, boxGlassLine, RoundedCornerShape(999.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        BlindBoxFilterMode.entries.forEach { m ->
                            val selected = mode == m
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .then(
                                        if (selected) Modifier.background(accentBrush)
                                        else Modifier.background(Color.Transparent)
                                    )
                                    .clickable {
                                        if (!selected) {
                                            mode = m
                                            soundPlayer.click()
                                            dealNextPack(m, activeTheme)
                                        }
                                    }
                                    .padding(horizontal = 11.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = m.label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) Color.White else boxInk2,
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(boxGlass)
                            .border(1.dp, boxGlassLine, RoundedCornerShape(999.dp))
                            .padding(3.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .clickable { muted = soundPlayer.toggleMute() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = if (muted) "取消静音" else "静音",
                                tint = boxInk,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .clickable {
                                    soundPlayer.click()
                                    onDismiss()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭拆包舞台",
                                tint = boxInk,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                // 4. 荣耀横幅（神包 / UR / 隐藏款，60-blindbox-pack.css:574-608）
                AnimatedVisibility(
                    visible = controller.banner != null,
                    enter = fadeIn() + slideInVertically { -it / 2 },
                    exit = fadeOut() + slideOutVertically { -it / 2 },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 54.dp),
                ) {
                    controller.banner?.let { b ->
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(boxGlassStrong)
                                .border(1.dp, Color(0xC7ECC66C), RoundedCornerShape(999.dp))
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = b.kicker,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.6.sp,
                                color = Color(0xFFA97A12),
                            )
                            Text(
                                text = b.title,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF6B4A10),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // 5. 底部提示与白玻璃操作 Dock（60-blindbox-pack.css:1382-1457）
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (zoomedEntry != null) {
                            listOf(zoomedEntry.title, zoomedEntry.metaLine).filter { it.isNotBlank() }.joinToString("  ")
                        } else {
                            controller.hint
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = boxInk,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(boxGlass)
                            .border(1.dp, boxGlassLine, RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when {
                            zoomedEntry != null -> {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(accentBrush)
                                        .clickable {
                                            soundPlayer.click()
                                            onDismiss()
                                            zoomedEntry.libraryItem?.let(onOpenLib)
                                                ?: zoomedEntry.discoverItem?.let(onOpenTmdb)
                                        }
                                        .padding(horizontal = 18.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                        Text("查看详情", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(boxGlassStrong)
                                        .border(1.dp, boxGlassLine, RoundedCornerShape(999.dp))
                                        .clickable { controller.clearZoom() }
                                        .padding(horizontal = 18.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("返回卡组", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = boxInk)
                                }
                            }

                            controller.phase == BlindBoxStagePhase.ENTER || controller.phase == BlindBoxStagePhase.IDLE -> {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(boxGlassStrong)
                                        .border(1.dp, boxGlassLine, RoundedCornerShape(999.dp))
                                        .clickable { controller.shakePackPeek() }
                                        .padding(horizontal = 20.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("摇包验包", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = boxInk)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(accentBrush)
                                        .clickable { controller.onPackTap() }
                                        .padding(horizontal = 20.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("直接拆包", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                }
                            }

                            controller.phase == BlindBoxStagePhase.SPREAD -> {
                                val remaining = controller.unrevealedCount
                                if (remaining > 0) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(accentBrush)
                                            .clickable {
                                                soundPlayer.click()
                                                val pending = controller.cards
                                                    .filter { !it.revealed }
                                                    .sortedBy { it.entry.rarity.rank }
                                                scope.launch {
                                                    pending.forEachIndexed { idx, c ->
                                                        if (idx > 0) delay(145L)
                                                        if (!c.revealed) controller.flipCard(c)
                                                    }
                                                }
                                            }
                                            .padding(horizontal = 18.dp, vertical = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                            Text("一键翻开 ($remaining)", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        }
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .then(
                                            if (remaining == 0) Modifier.background(accentBrush)
                                            else Modifier
                                                .background(boxGlassStrong)
                                                .border(1.dp, boxGlassLine, RoundedCornerShape(999.dp))
                                        )
                                        .clickable {
                                            soundPlayer.click()
                                            val candidates = BLIND_BOX_THEMES.filter { it != activeTheme }
                                            val nextTheme = candidates.randomOrNull() ?: BLIND_BOX_THEMES.first()
                                            dealNextPack(mode, nextTheme)
                                        }
                                        .padding(horizontal = 18.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Refresh,
                                            null,
                                            tint = if (remaining == 0) Color.White else boxInk,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Text(
                                            "再来一包",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (remaining == 0) Color.White else boxInk,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
