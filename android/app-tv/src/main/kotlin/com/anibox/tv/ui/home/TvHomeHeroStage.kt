package com.anibox.tv.ui.home

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MultiRatingItem
import com.anibox.core.network.TmdbHeroEnrich
import com.anibox.tv.app.TvImageCache
import com.anibox.tv.ui.components.LocalTvLitePerformance
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvMotion
import com.anibox.tv.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay

/**
 * 桌面端放映厅（SpotlightHero）1:1 复刻版 TV 首页首屏舞台：
 * - 打开默认全屏沉浸（dockProgress = 0）：全幅高清横版剧照、左下 2:3 竖版立卡海报 + 透明 Logo/大标题 +
 *   无框元信息条（暖金星标评分 / 年份 / 斜杠题材 / 绿点连载胶囊 / 集数）+ 两行简介 + 纯白双行播放药丸 +
 *   暗透「详情 ↗」药丸 + 右侧竖排进度点（7×28dp 激活胶囊含 7s 进度条）；
 * - 遥控器按下键进入停泊展开态（dockProgress = 1，临界阻尼弹簧 stiffness=250）：
 *   1. 全屏主剧照以右上角为原点缩至右上小图（scale ≈ 0.66..0.73），同步展开 9 段 Smoothstep 左/下双轴透明羽化；
 *   2. 底层显现 160×90 预模糊同源氛围底板（0% 实时 blur 频闪）+ 7 段柔暗纱；
 *   3. 左下海报立卡与信息块平滑上抬让位、右侧竖排进度点同步上移避让；
 *   4. 底部贴底「继续观看控制台」（标题+计数胶囊 + 一屏 5 卡纯净 16:9 剧照无进度条）滑入展现并自动落焦；
 * - 在「继续观看」按上键返回 Hero 操作区并平滑弹回全屏沉浸态。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvHomeHeroStage(
    items: List<FnMediaItem>,
    continueWatching: List<FnMediaItem>,
    heroRatings: Map<String, List<MultiRatingItem>>,
    heroEnrich: Map<String, TmdbHeroEnrich>,
    repository: FnMediaRepository,
    session: FnSession,
    viewportHeight: Dp,
    autoPlayActive: Boolean,
    isDocked: Boolean,
    onDockedChange: (Boolean) -> Unit,
    onContinueFocusChanged: (Boolean) -> Unit = {},
    playButtonFocusRequester: FocusRequester,
    onPlay: (FnMediaItem) -> Unit,
    onOpenDetail: (FnMediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val density = LocalDensity.current
    val reduced = rememberReducedMotion()
    val lite = LocalTvLitePerformance.current
    val hasContinue = continueWatching.isNotEmpty()

    var activeIndex by remember(items.size) { mutableIntStateOf(0) }
    var cycleKey by remember { mutableIntStateOf(0) }
    var slideDir by remember { mutableIntStateOf(1) }
    var heroControlFocused by remember { mutableStateOf(false) }
    var railFocused by remember { mutableStateOf(false) }
    var continueFocused by remember { mutableStateOf(false) }
    var focusContinueTick by remember { mutableIntStateOf(0) }
    var focusHeroTick by remember { mutableIntStateOf(0) }

    val detailFocusRequester = remember { FocusRequester() }
    val railFocusRequester = remember { FocusRequester() }
    val continueFirstFocusRequester = remember { FocusRequester() }

    val safeIndex = activeIndex.coerceIn(0, items.lastIndex)
    val item = items[safeIndex]
    val enrich = heroEnrich[item.guid]
    val backdropPath = item.backdropPath ?: item.posterPath
    val posterPath = enrich?.posterUrl?.takeIf { it.isNotBlank() } ?: item.posterPath.orEmpty()
    val logoPath = item.logoPath?.takeIf { it.isNotBlank() } ?: enrich?.logoUrl

    val spotlightMeta = remember(item, enrich) { resolveSpotlightMeta(item, enrich) }
    val resumeMatch = remember(item, continueWatching) { matchHeroContinue(item, continueWatching) }
    val playSpec = remember(item, spotlightMeta, resumeMatch) {
        formatSpotlightPlayButton(item, spotlightMeta, resumeMatch)
    }

    fun jumpTo(target: Int, dir: Int? = null) {
        if (items.size < 2) return
        val normalized = ((target % items.size) + items.size) % items.size
        if (normalized == safeIndex) return
        slideDir = dir ?: if (normalized > safeIndex) 1 else -1
        activeIndex = normalized
        cycleKey++
    }

    fun stepBy(delta: Int) = jumpTo(safeIndex + delta, if (delta >= 0) 1 else -1)

    // 自动轮播时钟（与桌面端 AUTO_MS = 7000 严格同源；焦点停留操作区或进度点时暂停）
    val autoPaused = !autoPlayActive || heroControlFocused || railFocused || continueFocused
    LaunchedEffect(items.size, cycleKey, autoPaused) {
        if (items.size <= 1 || autoPaused) return@LaunchedEffect
        delay(TvSpotlightMetrics.AutoCycleMs)
        stepBy(1)
    }

    // 预热前后相邻剧照的 160×90 预模糊底图，确保停泊态切页 0ms 无黑屏
    LaunchedEffect(safeIndex, items.size) {
        if (items.size < 2) return@LaunchedEffect
        val next = items[(safeIndex + 1) % items.size]
        val prev = items[(safeIndex - 1 + items.size) % items.size]
        TvImageCache.loadBlurredHero(repository, session, next.backdropPath ?: next.posterPath)
        TvImageCache.loadBlurredHero(repository, session, prev.backdropPath ?: prev.posterPath)
    }

    // 当前作品 160×90 预模糊底图（全屏态不显示，过渡与停泊态即时承接双轴羽化）
    var blurredBitmap by remember(backdropPath) {
        mutableStateOf(TvImageCache.peekBlurredHero(session, backdropPath))
    }
    LaunchedEffect(backdropPath) {
        if (backdropPath.isNullOrBlank()) {
            blurredBitmap = null
            return@LaunchedEffect
        }
        val loaded = TvImageCache.loadBlurredHero(repository, session, backdropPath)
        if (loaded != null) blurredBitmap = loaded
    }

    // 展开态聚焦「继续观看」首卡 / 返回全屏态聚焦播放药丸（在状态重组后一帧执行）
    LaunchedEffect(focusContinueTick) {
        if (focusContinueTick > 0 && isDocked && hasContinue) {
            delay(40L)
            runCatching { continueFirstFocusRequester.requestFocus() }
        }
    }
    LaunchedEffect(focusHeroTick) {
        if (focusHeroTick > 0) {
            runCatching { playButtonFocusRequester.requestFocus() }
        }
    }

    // 临界阻尼物理弹簧 dockProgress（0 = 全屏沉浸，1 = 右上羽化小图 + 左侧信息 + 底部继续观看）
    val dockProgress by animateFloatAsState(
        targetValue = if (isDocked && hasContinue) 1f else 0f,
        animationSpec = if (reduced) {
            snap()
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = TvSpotlightMetrics.DockSpringStiffness,
            )
        },
        label = "tv_sphot_dock_p",
    )

    val viewportHeightPx = with(density) { viewportHeight.toPx().coerceAtLeast(360f) }
    val defaultContHeightPx = with(density) { 188.dp.toPx() }
    var contHeightPx by remember { mutableFloatStateOf(defaultContHeightPx) }
    val contHeightDp = with(density) { contHeightPx.toDp() }
    val dockScale = remember(viewportHeightPx, contHeightPx, density) {
        val overlapPx = with(density) { 42.dp.toPx() }
        ((viewportHeightPx - contHeightPx + overlapPx) / viewportHeightPx).coerceIn(0.66f, 0.73f)
    }
    val deckRestGapPx = with(density) { 20.dp.toPx() }
    val continueHiddenExtraPx = with(density) { 26.dp.toPx() }
    val railOffsetCompensationPx = with(density) { 16.dp.toPx() }

    val openCurrentDetail = {
        onOpenDetail(
            item.copy(
                logoPath = item.logoPath?.takeIf { it.isNotBlank() } ?: enrich?.logoUrl,
                tmdbId = if (item.tmdbId > 0) item.tmdbId else (enrich?.tmdbId ?: 0),
                genres = if (enrich != null && enrich.genres.isNotEmpty()) enrich.genres else item.genres,
            ),
        )
    }

    val playCurrentHero = {
        val target = resumeMatch?.targetItem ?: item
        onPlay(
            target.copy(
                logoPath = target.logoPath?.takeIf { it.isNotBlank() } ?: logoPath,
                backdropPath = target.backdropPath ?: backdropPath,
            ),
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(viewportHeight)
            .clipToBounds()
            .background(TvSpotlightMetrics.CinemaCanvas)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.ChannelUp -> {
                        stepBy(-1)
                        true
                    }
                    Key.ChannelDown -> {
                        stepBy(1)
                        true
                    }
                    else -> false
                }
            },
    ) {
        // ── 0. 底层 160×90 预模糊同源氛围底板（全屏态完全隐藏零蒙灰，过渡/停泊态浮现托底）──
        if (!lite && dockProgress > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = (dockProgress * 3.2f).coerceIn(0f, 1f) },
            ) {
                AnimatedContent(
                    targetState = blurredBitmap,
                    transitionSpec = {
                        fadeIn(tween(if (reduced) 1 else 600)) togetherWith
                            fadeOut(tween(if (reduced) 1 else 600))
                    },
                    contentKey = { it?.hashCode() ?: 0 },
                    label = "tv_sphot_blur_bg",
                ) { bmp: Bitmap? ->
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(modifier = Modifier.fillMaxSize().background(TvSpotlightMetrics.CinemaCanvas))
                    }
                }
                // 桌面端同款 7 段柔和可读性暗纱（54-spotlight-home.css:163-177）
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.00f to Color(0x470A0C12),
                                0.45f to Color(0x4D0A0C12),
                                0.58f to Color(0x6B0A0B10),
                                0.72f to Color(0x990A0B10),
                                0.86f to Color(0xCC0A0A0E),
                                0.96f to Color(0xEB0A0A0E),
                                1.00f to Color(0xF50A0A0E),
                            ),
                        ),
                )
            }
        }

        // ── 1. 顶层高清剧照壳：右上原点物理弹簧缩放 + 9 段 Smoothstep 左/下双轴透明羽化 ──
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    transformOrigin = TransformOrigin(1f, 0f)
                    val s = 1f - dockProgress * (1f - dockScale)
                    scaleX = s
                    scaleY = s
                }
                .tvSpotlightFeather(
                    featherProgressProvider = { computeSpotlightFeatherProgress(dockProgress) },
                ),
        ) {
            AnimatedContent(
                targetState = item,
                transitionSpec = {
                    val dur = if (reduced) 80 else 600
                    if (isDocked || reduced) {
                        fadeIn(tween(dur, easing = TvMotion.EaseOutApple)) togetherWith
                            fadeOut(tween(dur, easing = TvMotion.EaseInApple))
                    } else {
                        (fadeIn(tween(dur, easing = TvMotion.EaseOutApple)) +
                            slideInHorizontally(tween(dur, easing = TvMotion.EaseOutApple)) { fullW ->
                                (fullW * 0.06f * slideDir).toInt()
                            }) togetherWith fadeOut(tween(420, easing = TvMotion.EaseInApple))
                    }
                },
                contentKey = { it.guid },
                label = "tv_sphot_main_backdrop",
            ) { target ->
                TvPosterImage(
                    repository = repository,
                    session = session,
                    path = target.backdropPath ?: target.posterPath,
                    width = 1600,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // ── 2. 顶部极柔暗角 + 底部 9 段轻暗雾（对齐 54-spotlight-home.css:446-472） ──
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.00f to Color(0x8008090D),
                        0.11f to Color(0x2908090D),
                        0.24f to Color.Transparent,
                        1.00f to Color.Transparent,
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = (1f - dockProgress * 0.65f).coerceIn(0f, 1f) }
                .background(
                    Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        0.42f to Color.Transparent,
                        0.52f to Color(0x140A0A0E),
                        0.62f to Color(0x300A0A0E),
                        0.72f to Color(0x570A0A0E),
                        0.81f to Color(0x850A0A0E),
                        0.90f to Color(0xB80A0A0E),
                        0.96f to Color(0xE00A0A0E),
                        1.00f to Color(0xF50A0A0E),
                    ),
                ),
        )

        // ── 2.5 无框柔糊浅底暗托（画在全屏坐标系中并随 deck 同步升降，半径完全自然归零，绝无局部矩形裁切横线）──
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val deckBottomPx = if (hasContinue) contHeightPx + 10.dp.toPx() else 30.dp.toPx()
                    val deckShiftY = if (hasContinue) {
                        (1f - dockProgress) * (contHeightPx - deckRestGapPx).coerceAtLeast(0f)
                    } else {
                        0f
                    }
                    val cx = size.width * 0.27f
                    val cy = size.height - deckBottomPx - 98.dp.toPx() + deckShiftY
                    val radius = (size.height * 0.44f).coerceAtLeast(180f)
                    withTransform({
                        scale(scaleX = 1.55f, scaleY = 0.82f, pivot = Offset(cx, cy))
                    }) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                0.00f to Color(0x75080A0F),
                                0.35f to Color(0x52080A0F),
                                0.65f to Color(0x21080A0F),
                                0.88f to Color(0x08080A0F),
                                1.00f to Color.Transparent,
                                center = Offset(cx, cy),
                                radius = radius,
                            ),
                            radius = radius,
                            center = Offset(cx, cy),
                        )
                    }
                },
        )

        // ── 3. 左下无框柔糊浅底主舞台（2:3 竖版立卡海报 + 右侧透明 Logo / 元信息 / 简介 / 双操作药丸）──
        val deckBottomPad = if (hasContinue) contHeightDp + 10.dp else 30.dp
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = TvMetrics.OverscanHorizontal, bottom = deckBottomPad)
                .fillMaxWidth(0.56f)
                .graphicsLayer {
                    if (hasContinue) {
                        translationY = (1f - dockProgress) * (contHeightPx - deckRestGapPx).coerceAtLeast(0f)
                    }
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionDown && hasContinue) {
                        if (!isDocked) {
                            onDockedChange(true)
                        }
                        focusContinueTick++
                        true
                    } else {
                        false
                    }
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRestorer()
                    .focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                if (posterPath.isNotBlank()) {
                    TvSpotlightPosterCard(
                        posterPath = posterPath,
                        repository = repository,
                        session = session,
                        onClick = openCurrentDetail,
                        onFocusChange = { heroControlFocused = it },
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                    horizontalAlignment = Alignment.Start,
                ) {
                    // 1) 透明片名 Logo 或柔和渐变大标题
                    if (!logoPath.isNullOrBlank()) {
                        TvPosterImage(
                            repository = repository,
                            session = session,
                            path = logoPath,
                            width = 960,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.BottomStart,
                            transparentFallback = true,
                            modifier = Modifier
                                .fillMaxWidth(0.80f)
                                .height(62.dp),
                        )
                    } else {
                        Text(
                            text = item.title,
                            fontSize = 30.sp,
                            lineHeight = 34.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                brush = Brush.linearGradient(
                                    0.32f to Color.White,
                                    1.00f to Color.White.copy(alpha = 0.76f),
                                ),
                                shadow = Shadow(
                                    color = Color.Black.copy(alpha = 0.50f),
                                    offset = Offset(0f, 6f),
                                    blurRadius = 18f,
                                ),
                            ),
                        )
                    }

                    // 2) 无框元信息条（评分 / 年份 / 斜杠题材 / 连载状态胶囊 / 集数）
                    TvSpotlightMetaBar(meta = spotlightMeta)

                    // 3) 2 行电影简介
                    if (item.overview.isNotBlank()) {
                        Text(
                            text = item.overview,
                            color = Color(0xE0F6F8FD),
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                shadow = Shadow(
                                    color = Color.Black.copy(alpha = 0.58f),
                                    offset = Offset(0f, 1.5f),
                                    blurRadius = 12f,
                                ),
                            ),
                        )
                    }

                    // 4) 纯白双行播放药丸 + 通透暗灰「详情 ↗」药丸（与桌面端 100% 同构）
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TvSpotlightPlayPill(
                            spec = playSpec,
                            onClick = playCurrentHero,
                            onFocusChange = { heroControlFocused = it },
                            modifier = Modifier.focusRequester(playButtonFocusRequester),
                        )

                        TvSpotlightDetailPill(
                            onClick = openCurrentDetail,
                            onFocusChange = { heroControlFocused = it },
                            modifier = Modifier
                                .focusRequester(detailFocusRequester)
                                .focusProperties {
                                    if (items.size > 1) {
                                        right = railFocusRequester
                                    }
                                },
                        )
                    }
                }
            }
        }

        // ── 4. 右侧竖排进度点（激活态拉长 7×28dp 竖胶囊含 7s 进度填充，遥控器可右移切轮播）──
        TvSpotlightRailDock(
            count = items.size,
            activeIndex = safeIndex,
            cycleKey = cycleKey,
            paused = autoPaused,
            onSelect = { targetIdx -> jumpTo(targetIdx) },
            onStep = { delta -> stepBy(delta) },
            onMoveLeft = { runCatching { detailFocusRequester.requestFocus() } },
            onFocusChange = { railFocused = it },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 26.dp)
                .graphicsLayer {
                    if (hasContinue) {
                        translationY = -dockProgress * (contHeightPx * 0.5f - railOffsetCompensationPx).coerceAtLeast(0f)
                    }
                }
                .focusRequester(railFocusRequester),
        )

        // ── 5. 首屏底部「继续观看控制台」（全屏态沉底透明禁用焦点，停泊态随弹簧平滑滑入展露）──
        if (hasContinue) {
            TvSpotlightContinueConsole(
                items = continueWatching,
                repository = repository,
                session = session,
                interactive = isDocked,
                firstCardFocusRequester = continueFirstFocusRequester,
                onResume = onPlay,
                onMoveUpToHero = {
                    onDockedChange(false)
                    focusHeroTick++
                },
                onFocusWithinRow = { focused ->
                    continueFocused = focused
                    onContinueFocusChanged(focused)
                    if (focused && !isDocked) {
                        onDockedChange(true)
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { sz ->
                        if (sz.height > 0) contHeightPx = sz.height.toFloat()
                    }
                    .graphicsLayer {
                        translationY = (1f - dockProgress) * (contHeightPx + continueHiddenExtraPx)
                        alpha = ((dockProgress - 0.10f) / 0.80f).coerceIn(0f, 1f)
                    },
            )
        }
    }
}
