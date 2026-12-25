package com.anibox.mobile.ui.home.styles

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import com.anibox.mobile.ui.theme.GlasmioMotion
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.TransparentRefreshIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import com.anibox.mobile.ui.detail.MultiRatingsRow
import com.anibox.mobile.ui.profile.RatingDisplayPrefStore
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.AniBoxPullRefreshCapsule
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.PullRefreshFeedback
import com.anibox.mobile.ui.components.prefetchFnImage
import com.anibox.mobile.ui.components.MediaActionSheetMode
import com.anibox.mobile.ui.components.MediaActionTarget
import com.anibox.mobile.ui.components.MediaCardActionHost
import com.anibox.mobile.ui.components.MediaItemCard
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace
import kotlin.math.absoluteValue

/**
 * 方案 A / B / C 统一首页容器（仅切换顶部轮播展示方式，复用下方「继续观看 + 媒体库 + 具体库」）。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeShowcaseLayout(
    style: HomeStyle,
    feed: ResolvedHomeFeed,
    repository: FnMediaRepository?,
    session: FnSession?,
    scrollToTopSignal: Int = 0,
    isRefreshing: Boolean = false,
    refreshFeedback: PullRefreshFeedback = PullRefreshFeedback.NONE,
    autoPlayActive: Boolean = true,
    onRefresh: () -> Unit = {},
    onOpenPlayer: (String?) -> Unit,
    onRestartPlayer: (String) -> Unit = { onOpenPlayer(it) },
    onOpenDetail: (String) -> Unit,
    onOpenLibrary: (String, String) -> Unit = { _, _ -> },
    onOpenLibraryFolder: (String, String, FnMediaItem) -> Unit = { _, _, _ -> },
    headerOverlay: @Composable () -> Unit,
) {
    val palette = AniBoxColors.palette
    val listState = rememberLazyListState()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val itemHeights = remember { HashMap<Int, Int>() }
    val gapPx = with(density) { 20.dp.roundToPx() }
    val layout = LocalAniBoxLayout.current
    val useRippleHero = layout.isTablet || style == HomeStyle.PORTRAIT_FULL
    val pagerState = rememberPagerState(pageCount = { feed.slides.size })
    val rippleState = rememberHeroRippleCarouselState(pageCount = feed.slides.size)
    val activeHeroIndex = if (useRippleHero) {
        (if (rippleState.isTransitioning && rippleState.progress >= 0.5f) rippleState.toPage else rippleState.currentPage)
            .coerceIn(0, feed.slides.lastIndex)
    } else {
        pagerState.currentPage.coerceIn(0, feed.slides.lastIndex)
    }
    val activeSlide = feed.slides[activeHeroIndex]
    var activeLib by remember(feed.libraries) { mutableStateOf(feed.libraries.firstOrNull().orEmpty()) }
    var actionTarget by remember { mutableStateOf<MediaActionTarget?>(null) }
    val posters = feed.postersByLibrary[activeLib].orEmpty()

    // 监听应用前后台状态 + 轮播可见性：切后台、离开首页或向下滚动滑出轮播区时暂停自动轮播与进度点动画
    val isHeroVisible by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex == 0 }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    var isAppResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isAppResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 仅在首条最新片目真正变更（且未在手动拖拽）时归位到第 1 张，避免打断正常滑动动画
    val isPagerDragged by pagerState.interactionSource.collectIsDraggedAsState()
    val isHeroDragged = if (useRippleHero) rippleState.isDragging else isPagerDragged
    val firstSlideId = feed.slides.firstOrNull()?.id.orEmpty()
    var lastFirstSlideId by remember { mutableStateOf(firstSlideId) }
    LaunchedEffect(firstSlideId) {
        if (firstSlideId.isNotEmpty() && firstSlideId != lastFirstSlideId) {
            lastFirstSlideId = firstSlideId
            if (useRippleHero) {
                if (rippleState.currentPage != 0 && !rippleState.isDragging) {
                    rippleState.jumpToPage(0, this)
                }
            } else if (pagerState.currentPage != 0 && !isPagerDragged) {
                pagerState.scrollToPage(0)
            }
        }
    }

    // 8 秒自动轮播：绝对不要把 currentPage 或 isScrollInProgress 放进 key！
    // 否则 animateScrollToPage 滚过 50% 中线导致 currentPage 变化时，会把自己 cancel 掉卡在半屏！
    LaunchedEffect(isHeroDragged, feed.slides.size, autoPlayActive, isAppResumed, isHeroVisible, useRippleHero) {
        if (feed.slides.size < 2 || !autoPlayActive || !isAppResumed || !isHeroVisible || isHeroDragged) {
            return@LaunchedEffect
        }
        while (true) {
            delay(8000L)
            if (useRippleHero) {
                rippleState.animateNext(this)
            } else {
                val nextPage = (pagerState.currentPage + 1) % feed.slides.size
                pagerState.animateScrollToPage(
                    page = nextPage,
                    animationSpec = tween(
                        durationMillis = 650,
                        easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
                    ),
                )
            }
        }
    }

    // 仅在跨越首可见项索引边界时异步采样区块高度，彻底消除滑动每帧读取 layoutInfo 触发的整页 1127 行重组风暴
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.layoutInfo.totalItemsCount }
            .collect {
                listState.layoutInfo.visibleItemsInfo.forEach { info ->
                    itemHeights[info.index] = info.size
                }
            }
    }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) {
            var exactPx = listState.firstVisibleItemScrollOffset.toFloat()
            val fallbackHeroPx = with(density) { 366.dp.toPx() }
            val fallbackContinuePx = with(density) { 196.dp.toPx() }
            for (i in 0 until listState.firstVisibleItemIndex) {
                val h = itemHeights[i]?.toFloat() ?: when (i) {
                    0 -> fallbackHeroPx
                    1 -> fallbackContinuePx
                    else -> with(density) { 420.dp.toPx() }
                }
                exactPx += h + gapPx
            }
            if (exactPx > 0f) {
                listState.animateScrollBy(
                    value = -exactPx,
                    animationSpec = tween(
                        durationMillis = 720,
                        easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f),
                    ),
                )
            }
        }
    }

    val ambientEasing = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
    val glow by animateColorAsState(
        targetValue = activeSlide.dominant,
        animationSpec = tween(durationMillis = 750, easing = ambientEasing),
        label = "glow",
    )
    val glowSecondary by animateColorAsState(
        targetValue = activeSlide.secondary,
        animationSpec = tween(durationMillis = 750, easing = ambientEasing),
        label = "glowSecondary",
    )
    val tabletBg = if (palette.isDark) Color(0xFF0A0C10) else Color(0xFFF3F5F9)
    val baseBg = if (layout.isTablet) tabletBg else palette.bg0

    // 预热全部轮播条目的 96px 模糊氛围底图（8 张合计 < 0.3MB），确保切页 0ms 命中并同步 750ms 溶图过渡
    LaunchedEffect(feed.slides, session?.accountCacheKey) {
        if (!layout.isTablet && session != null && repository != null) {
            feed.slides.forEach { s ->
                prefetchFnImage(
                    repository = repository,
                    session = session,
                    path = s.posterPath ?: s.imagePath,
                    width = 96,
                    blurRadiusPx = 10,
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (layout.isTablet) tabletBg else if (palette.isDark) Color(0xFF141C2B) else Color(0xFFE7EFFC)),
    ) {
        if (!layout.isTablet) {
            // 手机端保留柔和模糊彩色氛围海报底图（后台一次性预模糊 + 交叉淡入零闪烁切换）
            FnPosterImage(
                repository = repository,
                session = session,
                path = activeSlide.posterPath ?: activeSlide.imagePath,
                width = 96,
                blurRadiusPx = 10,
                crossfadeOnPathChange = true,
                fallbackColorA = activeSlide.dominant,
                fallbackColorB = activeSlide.deep,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (palette.isDark) 0.68f else 0.56f),
            )
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            glow.copy(alpha = if (palette.isDark) 0.34f else 0.24f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.25f),
                        radius = size.width * 1.15f,
                    ),
                    radius = size.width * 1.15f,
                    center = Offset(size.width * 0.5f, size.height * 0.25f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            glowSecondary.copy(alpha = if (palette.isDark) 0.20f else 0.16f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.85f, size.height * 0.78f),
                        radius = size.width * 0.9f,
                    ),
                    radius = size.width * 0.9f,
                    center = Offset(size.width * 0.85f, size.height * 0.78f),
                )
            }
            // 整屏柔和半透明玻璃雾罩：浅色通透柔光白雾 / 深色通透深海蓝灰雾
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (palette.isDark) {
                            Brush.verticalGradient(
                                0f to Color(0x66162033),
                                0.45f to Color(0x94131B2B),
                                1f to Color(0xBA0F1624),
                            )
                        } else {
                            Brush.verticalGradient(
                                0f to Color(0x6AEBF2FC),
                                0.45f to Color(0x9CEEF3FA),
                                1f to Color(0xBCE8EEF9),
                            )
                        }
                    ),
            )
        }

        val pullRefreshState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            state = pullRefreshState,
            modifier = Modifier.fillMaxSize(),
            indicator = {
                AniBoxPullRefreshCapsule(
                    state = pullRefreshState,
                    isRefreshing = isRefreshing,
                    feedback = refreshFeedback,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            },
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = if (style == HomeStyle.PORTRAIT_FULL || layout.isTablet) 0.dp else 72.dp,
                    bottom = if (layout.isTablet) 48.dp else 124.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(if (layout.isTablet) 14.dp else layout.sectionGap),
            ) {
            item {
                val heroAutoPlayPaused = !autoPlayActive || !isAppResumed || !isHeroVisible || isHeroDragged
                if (layout.isTablet) {
                    DesktopStyleHomeHero(
                        slides = feed.slides,
                        rippleState = rippleState,
                        baseBg = baseBg,
                        repository = repository,
                        session = session,
                        autoPlayPaused = heroAutoPlayPaused,
                        cycleDurationMs = 8000,
                        onOpenPlayer = onOpenPlayer,
                        onOpenDetail = onOpenDetail,
                    )
                } else when (style) {
                    HomeStyle.POSTER_GALLERY -> PosterGalleryHero(
                        slides = feed.slides,
                        activeSlide = activeSlide,
                        pagerState = pagerState,
                        repository = repository,
                        session = session,
                        onOpenPlayer = { onOpenPlayer(activeSlide.id) },
                        onOpenDetail = { onOpenDetail(activeSlide.id) },
                    )

                    HomeStyle.WIDE_BANNER -> WideBannerHero(
                        slides = feed.slides,
                        activeSlide = activeSlide,
                        pagerState = pagerState,
                        repository = repository,
                        session = session,
                        onOpenPlayer = { onOpenPlayer(activeSlide.id) },
                        onOpenDetail = { onOpenDetail(activeSlide.id) },
                    )

                    HomeStyle.PORTRAIT_FULL -> Box(modifier = Modifier.fillMaxWidth()) {
                        HomeHeroBanner(
                            slides = feed.slides,
                            rippleState = rippleState,
                            baseBg = baseBg,
                            repository = repository,
                            session = session,
                            autoPlayPaused = heroAutoPlayPaused,
                            cycleDurationMs = 8000,
                            onOpenDetail = onOpenDetail,
                        )
                        // 顶部柔和渐隐状态栏保护罩，确保白色状态栏时间与电量图标在任意颜色海报上均清晰可读
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(68.dp)
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color.Black.copy(alpha = 0.44f),
                                        0.6f to Color.Black.copy(alpha = 0.16f),
                                        1f to Color.Transparent,
                                    ),
                                ),
                        )
                    }
                }
            }

            // 继续观看
            if (feed.continues.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(AniBoxSpace.sm)) {
                        Text(
                            text = "继续观看",
                            fontSize = layout.spScaled(17f),
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                            modifier = Modifier.padding(horizontal = layout.horizontalPadding),
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = layout.horizontalPadding),
                            horizontalArrangement = Arrangement.spacedBy(if (layout.isTablet) 16.dp else AniBoxSpace.md),
                        ) {
                            items(feed.continues, key = { it.id }) { c ->
                                val openContinueActions = {
                                    if (feed.isRealData) {
                                        actionTarget = MediaActionTarget(
                                            guid = c.id,
                                            title = c.title,
                                            subtitle = "${c.episode} ${c.remain}".trim(),
                                            type = "Episode",
                                            isFavorite = c.isFavorite,
                                            watched = c.watched,
                                            mode = MediaActionSheetMode.CONTINUE_WATCHING,
                                        )
                                    }
                                }
                                Column(
                                    modifier = Modifier
                                        .width(layout.continueCardWidth)
                                        .combinedClickable(
                                            onClick = { onOpenPlayer(c.id) },
                                            onLongClick = openContinueActions,
                                        ),
                                    verticalArrangement = Arrangement.spacedBy(AniBoxSpace.xs),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(16f / 9f)
                                            .clip(RoundedCornerShape(AniBoxRadius.md)),
                                    ) {
                                        FnPosterImage(
                                            repository = repository,
                                            session = session,
                                            path = c.imagePath,
                                            width = 640,
                                            fallbackColorA = c.colorA,
                                            fallbackColorB = c.colorB,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                        if (feed.isRealData) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(4.dp)
                                                    .size(28.dp)
                                                    .clip(CircleShape)
                                                    .clickable { openContinueActions() },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.MoreHoriz,
                                                    contentDescription = "更多操作",
                                                    tint = Color.White.copy(alpha = 0.72f),
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomStart)
                                                .fillMaxWidth()
                                                .height(3.dp)
                                                .background(Color.White.copy(0.24f)),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxHeight()
                                                    .fillMaxWidth(c.progress)
                                                    .background(palette.primary),
                                            )
                                        }
                                    }
                                    Text(c.title, fontSize = layout.spScaled(13f), fontWeight = FontWeight.SemiBold, color = palette.text0, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${c.episode}  ${c.remain}".trim(), fontSize = layout.spScaled(12f), color = palette.text2, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // 媒体库：干净标题行（与「继续观看」一致）+ 下划线 Tab + 自适应列海报 + 底部「查看全部」磨砂按钮
            item {
                val indicatorColor = if (palette.isDark) Color.White else Color(0xFF161A23)
                Column(
                    verticalArrangement = Arrangement.spacedBy(AniBoxSpace.md),
                ) {
                    Text(
                        text = "媒体库",
                        fontSize = layout.spScaled(17f),
                        fontWeight = FontWeight.Bold,
                        color = palette.text0,
                        modifier = Modifier.padding(horizontal = layout.horizontalPadding),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = layout.horizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(if (layout.isTablet) 24.dp else AniBoxSpace.xl),
                    ) {
                        items(feed.libraries, key = { it }) { lib ->
                            val selected = lib == activeLib
                            val libTextColor by animateColorAsState(
                                targetValue = if (selected) palette.text0 else palette.text2,
                                animationSpec = tween(180),
                                label = "homeLibText_$lib",
                            )
                            val libBarWidth by animateDpAsState(
                                targetValue = if (selected) 20.dp else 0.dp,
                                animationSpec = spring(dampingRatio = 0.82f, stiffness = 520f),
                                label = "homeLibBar_$lib",
                            )
                            Column(
                                modifier = Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { activeLib = lib },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = lib,
                                    fontSize = 14.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = libTextColor,
                                )
                                Box(
                                    modifier = Modifier
                                        .width(libBarWidth)
                                        .height(2.5.dp)
                                        .clip(RoundedCornerShape(AniBoxRadius.pill))
                                        .background(indicatorColor),
                                )
                            }
                        }
                    }
                    val activeLibGuid = feed.libraryGuidByName[activeLib].orEmpty()
                    AnimatedContent(
                        targetState = activeLib,
                        transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                        label = "homeLibraryTabSwitch",
                    ) { libName ->
                        val tabPosters = feed.postersByLibrary[libName].orEmpty()
                        val tabLibGuid = feed.libraryGuidByName[libName].orEmpty()
                        if (tabPosters.isNotEmpty()) {
                            LibraryPosterGrid(
                                posters = tabPosters,
                                repository = repository,
                                session = session,
                                onClickPoster = { p ->
                                    when (p.type) {
                                        "Directory", "Folder" -> {
                                            if (tabLibGuid.isNotBlank()) {
                                                val folder = p.rawItem ?: FnMediaItem(
                                                    guid = p.id,
                                                    title = p.title,
                                                    type = p.type,
                                                    posterPath = p.imagePath,
                                                )
                                                onOpenLibraryFolder(tabLibGuid, libName, folder)
                                            }
                                        }
                                        "LiveChannel" -> onOpenPlayer(p.id)
                                        else -> onOpenDetail(p.id)
                                    }
                                },
                                onMorePoster = if (feed.isRealData) {
                                    { p ->
                                        actionTarget = MediaActionTarget(
                                            guid = p.id,
                                            title = p.title,
                                            subtitle = p.tag,
                                            type = p.type,
                                            isFavorite = p.rawItem?.isFavorite == true,
                                            watched = p.rawItem?.watched == true,
                                            mode = MediaActionSheetMode.LIBRARY_CARD,
                                        )
                                    }
                                } else {
                                    null
                                },
                            )
                        } else if (feed.isRealData) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = AniBoxSpace.lg, vertical = AniBoxSpace.xl),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "当前媒体库暂无条目",
                                    fontSize = 13.sp,
                                    color = palette.text2,
                                )
                            }
                        }
                    }
                    if (activeLibGuid.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = AniBoxSpace.lg)
                                .padding(top = AniBoxSpace.xs)
                                .height(42.dp)
                                .liquidGlassSurface(cornerRadius = AniBoxRadius.md, isDark = palette.isDark)
                                .clickable {
                                    onOpenLibrary(activeLibGuid, activeLib)
                                },
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "查看全部「$activeLib」",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text1,
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = palette.text1,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
        }

        headerOverlay()

        if (repository != null) {
            MediaCardActionHost(
                target = actionTarget,
                session = session,
                repository = repository,
                onDismiss = { actionTarget = null },
                onPlayContinue = { guid -> onOpenPlayer(guid) },
                onRestartPlay = { guid -> onRestartPlayer(guid) },
                onMutated = onRefresh,
            )
        }
    }
}

/** 方案 A：竖版 2:3 官方海报画廊 + 下方独立信息区（不切脸、不糊字、不发灰） */
@Composable
private fun PosterGalleryHero(
    slides: List<ShowcaseSlide>,
    activeSlide: ShowcaseSlide,
    pagerState: androidx.compose.foundation.pager.PagerState,
    repository: FnMediaRepository?,
    session: FnSession?,
    onOpenPlayer: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        HorizontalPager(
            state = pagerState,
            contentPadding = PaddingValues(horizontal = 64.dp),
            pageSpacing = 12.dp,
            modifier = Modifier.fillMaxWidth(),
        ) { page ->
            val s = slides[page]
            val offset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction).absoluteValue
            val scale = lerp(0.88f, 1f, 1f - offset.coerceIn(0f, 1f))
            Box(
                modifier = Modifier
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .shadow(
                        elevation = 18.dp,
                        shape = RoundedCornerShape(20.dp),
                        ambientColor = s.dominant.copy(alpha = 0.45f),
                        spotColor = Color.Black.copy(alpha = 0.35f),
                    )
                    .clip(RoundedCornerShape(20.dp))
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(20.dp))
                    .clickable(onClick = onOpenDetail),
            ) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = s.posterPath ?: s.imagePath,
                    width = 780,
                    fallbackColorA = s.dominant,
                    fallbackColorB = s.deep,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        SlideMetaAndActions(
            slide = activeSlide,
            repository = repository,
            session = session,
            centered = true,
            onDarkBackground = palette.isDark,
            onOpenPlayer = onOpenPlayer,
            onOpenDetail = onOpenDetail,
        )
        PagerDots(count = slides.size, current = pagerState.currentPage)
    }
}

/** 方案 B：16:9 完整横幅画报（零裁切、画框内零文字遮挡）+ 图片下方独立信息栏 */
@Composable
private fun WideBannerHero(
    slides: List<ShowcaseSlide>,
    activeSlide: ShowcaseSlide,
    pagerState: androidx.compose.foundation.pager.PagerState,
    repository: FnMediaRepository?,
    session: FnSession?,
    onOpenPlayer: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HorizontalPager(
            state = pagerState,
            contentPadding = PaddingValues(horizontal = 16.dp),
            pageSpacing = 12.dp,
            modifier = Modifier.fillMaxWidth(),
        ) { page ->
            val s = slides[page]
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .shadow(
                        elevation = 16.dp,
                        shape = RoundedCornerShape(18.dp),
                        ambientColor = s.dominant.copy(alpha = 0.42f),
                        spotColor = Color.Black.copy(alpha = 0.32f),
                    )
                    .clip(RoundedCornerShape(18.dp))
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(18.dp))
                    .clickable(onClick = onOpenDetail),
            ) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = s.imagePath ?: s.posterPath,
                    width = 1280,
                    fallbackColorA = s.dominant,
                    fallbackColorB = s.deep,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
            SlideMetaAndActions(
                slide = activeSlide,
                repository = repository,
                session = session,
                centered = false,
                onDarkBackground = palette.isDark,
                onOpenPlayer = onOpenPlayer,
                onOpenDetail = onOpenDetail,
            )
        }
        PagerDots(count = slides.size, current = pagerState.currentPage)
    }
}

/** 首页轮播：1:1 复刻参考图（全宽横幅剧照 + 左下透明 Logo 与一行简介 + 右下同线分页点） */
@Composable
private fun PortraitFullBleedHero(
    slides: List<ShowcaseSlide>,
    pagerState: androidx.compose.foundation.pager.PagerState,
    baseBg: Color,
    repository: FnMediaRepository?,
    session: FnSession?,
    onOpenPlayer: () -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    val context = LocalContext.current
    val ratingPref by RatingDisplayPrefStore.observe(context).collectAsState()

    Box(modifier = Modifier.fillMaxWidth()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f),
        ) { page ->
            val s = slides[page]
            val showMultiRatings = ratingPref.showOnHomeBanner &&
                ratingPref.enabledSources.isNotEmpty() &&
                (s.ratings.any { it.source in ratingPref.enabledSources } ||
                    (s.voteAverage > 0.0 && "tmdb" in ratingPref.enabledSources))
            val lineText = remember(s.meta, s.subtitle, s.overview, showMultiRatings) {
                buildList {
                    s.meta.split("  ").map { it.trim() }.filter { it.isNotEmpty() }.forEach { part ->
                        if (!showMultiRatings || !part.endsWith("分")) add(part)
                    }
                    val typeLabel = when (s.subtitle) {
                        "TV" -> "剧集"
                        "Movie" -> "电影"
                        else -> ""
                    }
                    if (typeLabel.isNotEmpty() && !contains(typeLabel)) add(typeLabel)
                    if (s.overview.isNotBlank()) add(s.overview.take(18))
                }.joinToString(" / ")
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onOpenDetail(s.id) },
            ) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = s.imagePath ?: s.posterPath,
                    width = 1280,
                    fallbackColorA = s.dominant,
                    fallbackColorB = s.deep,
                    modifier = Modifier.fillMaxSize(),
                )
                // 底部轻柔深色暗角：保证左下白字与右下白点清晰，同时不洗灰画面
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.52f to Color.Transparent,
                                0.80f to Color.Black.copy(alpha = 0.42f),
                                1f to Color.Black.copy(alpha = 0.72f),
                            )
                        ),
                )

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(horizontal = AniBoxSpace.lg, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!s.logoPath.isNullOrBlank()) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = s.logoPath,
                            width = 800,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            fallbackColorA = Color.Transparent,
                            fallbackColorB = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth(0.50f)
                                .height(54.dp),
                        )
                    } else {
                        Text(
                            text = s.title,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(0.68f),
                        )
                    }

                    if (showMultiRatings) {
                        MultiRatingsRow(
                            ratings = s.ratings,
                            fallbackTmdb = s.voteAverage.takeIf { it > 0.0 },
                            enabledSources = ratingPref.enabledSources,
                            textColor = Color.White,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = lineText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White.copy(alpha = 0.92f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            repeat(slides.size) { i ->
                                val active = pagerState.currentPage == i
                                Box(
                                    modifier = Modifier
                                        .height(4.dp)
                                        .width(if (active) 12.dp else 4.dp)
                                        .clip(RoundedCornerShape(AniBoxRadius.pill))
                                        .background(
                                            if (active) Color.White else Color.White.copy(alpha = 0.45f)
                                        ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlideMetaAndActions(
    slide: ShowcaseSlide,
    repository: FnMediaRepository?,
    session: FnSession?,
    centered: Boolean,
    onDarkBackground: Boolean,
    onOpenPlayer: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val isDark = onDarkBackground
    val titleColor = if (isDark) Color.White else palette.textPrimary
    val metaColor = if (isDark) Color.White.copy(alpha = 0.80f) else palette.textSecondary
    val tagBg = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.06f)

    val context = LocalContext.current
    val ratingPref by RatingDisplayPrefStore.observe(context).collectAsState()
    val showMultiRatings = ratingPref.showOnHomeBanner &&
        ratingPref.enabledSources.isNotEmpty() &&
        slide.ratings.any { it.source in ratingPref.enabledSources }

    // 极简杂志大片风格：去掉冗余按钮（点击海报即进详情），只留 Logo + 微标签 + 多平台评分 + 单行简介
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!slide.logoPath.isNullOrBlank()) {
            FnPosterImage(
                repository = repository,
                session = session,
                path = slide.logoPath,
                width = 800,
                contentScale = ContentScale.Fit,
                fallbackColorA = Color.Transparent,
                fallbackColorB = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth(0.68f)
                    .height(52.dp),
            )
        } else {
            Text(
                text = slide.title,
                fontSize = if (centered) 21.sp else 18.sp,
                fontWeight = FontWeight.Bold,
                color = titleColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
            )
        }

        val chips = remember(slide.meta, slide.subtitle, showMultiRatings) {
            buildList {
                slide.meta.split("  ").map { it.trim() }.filter { it.isNotEmpty() }.forEach { part ->
                    if (!showMultiRatings || !part.endsWith("分")) add(part)
                }
                val typeLabel = when (slide.subtitle) {
                    "TV" -> "剧集"
                    "Movie" -> "电影"
                    else -> ""
                }
                if (typeLabel.isNotEmpty() && !contains(typeLabel)) add(typeLabel)
            }.take(3)
        }
        if (chips.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                chips.forEach { tag ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(AniBoxRadius.sm))
                            .background(tagBg)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = tag,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = titleColor.copy(alpha = 0.88f),
                        )
                    }
                }
            }
        }

        if (showMultiRatings) {
            MultiRatingsRow(
                ratings = slide.ratings,
                fallbackTmdb = slide.voteAverage.takeIf { it > 0.0 },
                enabledSources = ratingPref.enabledSources,
                textColor = titleColor,
                centered = centered,
            )
        }

        if (slide.overview.isNotBlank()) {
            Text(
                text = slide.overview,
                fontSize = 12.sp,
                color = metaColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                modifier = Modifier.fillMaxWidth(0.88f),
            )
        }
    }
}

@Composable
private fun LibraryPosterGrid(
    posters: List<ShowcasePoster>,
    repository: FnMediaRepository?,
    session: FnSession?,
    onClickPoster: (ShowcasePoster) -> Unit,
    onMorePoster: ((ShowcasePoster) -> Unit)? = null,
) {
    val layout = LocalAniBoxLayout.current
    val cols = layout.posterGridColumns
    val hGap = if (layout.isTablet) 16.dp else 10.dp
    Column(
        modifier = Modifier.padding(horizontal = layout.horizontalPadding),
        verticalArrangement = Arrangement.spacedBy(if (layout.isTablet) 16.dp else AniBoxSpace.md),
    ) {
        posters.chunked(cols).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(hGap),
            ) {
                row.forEach { p ->
                    MediaItemCard(
                        title = p.title,
                        type = p.type,
                        imagePath = p.imagePath,
                        repository = repository,
                        session = session,
                        fallbackColorA = p.colorA,
                        fallbackColorB = p.colorB,
                        imageWidth = 500,
                        onClick = { onClickPoster(p) },
                        onMoreClick = onMorePoster?.let { cb -> { cb(p) } },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(cols - row.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun PagerDots(count: Int, current: Int) {
    val palette = AniBoxColors.palette
    val activeDot = if (palette.isDark) Color.White.copy(alpha = 0.90f) else Color(0xCC171C26)
    val idleDot = if (palette.isDark) Color.White.copy(alpha = 0.30f) else Color.Black.copy(alpha = 0.18f)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(count) { i ->
            val active = current == i
            Box(
                modifier = Modifier
                    .height(4.dp)
                    .width(if (active) 16.dp else 4.dp)
                    .clip(RoundedCornerShape(AniBoxRadius.pill))
                    .background(if (active) activeDot else idleDot),
            )
        }
    }
}
