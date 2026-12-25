package com.anibox.mobile.ui.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import com.anibox.mobile.ui.theme.GlasmioMotion
import com.anibox.mobile.ui.theme.glasmioPressScale
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.DiscoverShelfDef
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.DiscoverClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.SkeletonBox
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.components.rememberAppStarted
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * 手机端 Polaris 精选发现流：
 * 1. 今日焦点趋势横幅轮播
 * 2. 热门排行榜（带大号排名角标）
 * 3. 今日新番放送（Bangumi 实时同步）
 * 4. 地区与高分精选
 * 5. 平台与片厂精选
 */
@Composable
fun DiscoverFlowContent(
    session: FnSession?,
    repository: FnMediaRepository?,
    marqueeItems: List<DiscoverMediaItem>,
    rankTab: DiscoverShelfDef,
    rankItems: List<DiscoverMediaItem>,
    todayBgmItems: List<BgmCalendarItem>,
    ambientTab: DiscoverShelfDef,
    ambientItems: List<DiscoverMediaItem>,
    brandTab: DiscoverShelfDef,
    brandItems: List<DiscoverMediaItem>,
    traktShows: List<DiscoverMediaItem>,
    traktMovies: List<DiscoverMediaItem>,
    loadingKeys: Set<String>,
    libIndex: Map<String, FnMediaItem>,
    onSelectRankTab: (DiscoverShelfDef) -> Unit,
    onSelectAmbientTab: (DiscoverShelfDef) -> Unit,
    onSelectBrandTab: (DiscoverShelfDef) -> Unit,
    onJumpToCalendar: () -> Unit,
    onClickTmdb: (DiscoverMediaItem) -> Unit,
    onClickBgm: (BgmCalendarItem) -> Unit,
    scrollToTopSignal: Int = 0,
    topContentPadding: Dp = 4.dp,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val listState = rememberLazyListState()

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) {
            listState.animateScrollToItem(0)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = topContentPadding, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // 1. 今日焦点趋势横幅轮播
        if (marqueeItems.isNotEmpty()) {
            item {
                MarqueeBannerPager(
                    session = session,
                    repository = repository,
                    items = marqueeItems.take(6),
                    libIndex = libIndex,
                    onClickItem = onClickTmdb,
                )
            }
        } else if (DiscoverClient.MARQUEE_SHELF.key in loadingKeys) {
            item {
                DiscoverShelfSkeleton(heightDp = 190, isBanner = true)
            }
        }

        // 2. 热门排行榜书架
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DiscoverShelfHeader(
                    title = "热门排行榜",
                    tabs = DiscoverClient.RANK_TABS,
                    selected = rankTab,
                    onSelect = onSelectRankTab,
                )
                AnimatedContent(
                    targetState = rankTab.key,
                    transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                    label = "rankShelfSwitch",
                ) { tabKey ->
                    if (rankItems.isEmpty() && tabKey in loadingKeys) {
                        DiscoverShelfSkeleton(heightDp = 186)
                    } else {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            itemsIndexed(rankItems.take(15), key = { _, it -> "${tabKey}_${it.tmdbId}" }) { idx, item ->
                                DiscoverPosterTile(
                                    session = session,
                                    repository = repository,
                                    title = item.title,
                                    subtitle = item.year.ifBlank { if (item.mediaType == "movie") "电影" else "剧集" },
                                    posterUrl = item.posterUrl,
                                    score = item.voteAverage,
                                    rankNumber = idx + 1,
                                    inLibrary = DiscoverMatcher.findInLib(libIndex, item) != null,
                                    onClick = { onClickTmdb(item) },
                                    modifier = Modifier.width(LocalAniBoxLayout.current.posterRailCardWidth),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. 今日新番放送横向书架
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "今日新番放送",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text0,
                    )
                    Text(
                        text = "全部时间表",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.primary,
                        modifier = Modifier
                            .clickable(onClick = onJumpToCalendar)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
                if (todayBgmItems.isEmpty() && "bgm" in loadingKeys) {
                    DiscoverShelfSkeleton(heightDp = 186)
                } else if (todayBgmItems.isEmpty()) {
                    Text(
                        text = "今日暂无放送数据",
                        fontSize = 12.sp,
                        color = palette.text2,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(todayBgmItems, key = { "bgm_${it.id}" }) { bgm ->
                            DiscoverPosterTile(
                                session = session,
                                repository = repository,
                                title = bgm.displayTitle,
                                subtitle = if (bgm.rank > 0) "Rank #${bgm.rank}" else bgm.airDate,
                                posterUrl = bgm.imageUrl,
                                score = bgm.score,
                                rankNumber = null,
                                inLibrary = DiscoverMatcher.findInLib(libIndex, bgm) != null,
                                onClick = { onClickBgm(bgm) },
                                modifier = Modifier.width(114.dp),
                            )
                        }
                    }
                }
            }
        }

        // 4. 地区与高分精选
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DiscoverShelfHeader(
                    title = "地区与高分精选",
                    tabs = DiscoverClient.AMBIENT_TABS,
                    selected = ambientTab,
                    onSelect = onSelectAmbientTab,
                )
                AnimatedContent(
                    targetState = ambientTab.key,
                    transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                    label = "ambientShelfSwitch",
                ) { tabKey ->
                    if (ambientItems.isEmpty() && tabKey in loadingKeys) {
                        DiscoverShelfSkeleton(heightDp = 186)
                    } else {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(ambientItems, key = { "${tabKey}_${it.tmdbId}" }) { item ->
                                DiscoverPosterTile(
                                    session = session,
                                    repository = repository,
                                    title = item.title,
                                    subtitle = item.year,
                                    posterUrl = item.posterUrl,
                                    score = item.voteAverage,
                                    rankNumber = null,
                                    inLibrary = DiscoverMatcher.findInLib(libIndex, item) != null,
                                    onClick = { onClickTmdb(item) },
                                    modifier = Modifier.width(LocalAniBoxLayout.current.posterRailCardWidth),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5. 平台与片厂精选
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DiscoverShelfHeader(
                    title = "平台与片厂精选",
                    tabs = DiscoverClient.BRAND_TABS,
                    selected = brandTab,
                    onSelect = onSelectBrandTab,
                )
                AnimatedContent(
                    targetState = brandTab.key,
                    transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                    label = "brandShelfSwitch",
                ) { tabKey ->
                    if (brandItems.isEmpty() && tabKey in loadingKeys) {
                        DiscoverShelfSkeleton(heightDp = 186)
                    } else {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(brandItems, key = { "${tabKey}_${it.tmdbId}" }) { item ->
                                DiscoverPosterTile(
                                    session = session,
                                    repository = repository,
                                    title = item.title,
                                    subtitle = item.year,
                                    posterUrl = item.posterUrl,
                                    score = item.voteAverage,
                                    rankNumber = null,
                                    inLibrary = DiscoverMatcher.findInLib(libIndex, item) != null,
                                    onClick = { onClickTmdb(item) },
                                    modifier = Modifier.width(LocalAniBoxLayout.current.posterRailCardWidth),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 6. Trakt 实时风向标（热门剧集 Top 10 / 热门电影 Top 10）
        item {
            DiscoverTraktChartsSection(
                session = session,
                repository = repository,
                shows = traktShows,
                movies = traktMovies,
                loading = "trakt" in loadingKeys,
                libIndex = libIndex,
                onClickItem = onClickTmdb,
            )
        }
    }
}

@Composable
private fun MarqueeBannerPager(
    session: FnSession?,
    repository: FnMediaRepository?,
    items: List<DiscoverMediaItem>,
    libIndex: Map<String, FnMediaItem>,
    onClickItem: (DiscoverMediaItem) -> Unit,
) {
    val isAppStarted = rememberAppStarted()
    val pagerState = rememberPagerState(pageCount = { items.size })
    LaunchedEffect(items.size, isAppStarted) {
        if (items.size <= 1 || !isAppStarted) return@LaunchedEffect
        while (true) {
            delay(5200L)
            if (!pagerState.isScrollInProgress) {
                pagerState.animateScrollToPage((pagerState.currentPage + 1) % items.size)
            }
        }
    }

    val layout = LocalAniBoxLayout.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalPager(
            state = pagerState,
            pageSize = if (layout.isTablet) PageSize.Fixed(390.dp) else PageSize.Fill,
            contentPadding = PaddingValues(horizontal = if (layout.isTablet) 24.dp else 16.dp),
            pageSpacing = 12.dp,
            modifier = Modifier.fillMaxWidth(),
        ) { page ->
            val item = items[page]
            val inLib = DiscoverMatcher.findInLib(libIndex, item) != null
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (layout.isTablet) Modifier.height(206.dp) else Modifier.aspectRatio(16f / 9f),
                    )
                    .clip(RoundedCornerShape(16.dp))
                    .background(AniBoxColors.palette.bg2)
                    .clickable { onClickItem(item) },
            ) {
                val img = item.backdropUrl ?: item.posterUrl
                if (!img.isNullOrBlank()) {
                    FnPosterImage(
                        repository = repository,
                        session = session,
                        path = img,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.42f to Color(0x22000000),
                                1f to Color(0xD80A0D14),
                            )
                        ),
                )
                if (inLib) {
                    InLibraryBadge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp),
                    )
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = item.title,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (item.voteAverage > 0.1) {
                            ScorePill(score = item.voteAverage)
                        }
                    }
                    if (item.overview.isNotBlank()) {
                        Text(
                            text = item.overview,
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.82f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            repeat(items.size) { i ->
                val active = pagerState.currentPage == i
                Box(
                    modifier = Modifier
                        .padding(horizontal = 3.dp)
                        .height(4.dp)
                        .width(if (active) 16.dp else 5.dp)
                        .clip(CircleShape)
                        .background(
                            if (active) AniBoxColors.palette.primary else AniBoxColors.palette.text3.copy(alpha = 0.45f)
                        ),
                )
            }
        }
    }
}

@Composable
private fun DiscoverShelfHeader(
    title: String,
    tabs: List<DiscoverShelfDef>,
    selected: DiscoverShelfDef,
    onSelect: (DiscoverShelfDef) -> Unit,
) {
    val palette = AniBoxColors.palette
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = palette.text0,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(tabs, key = { it.key }) { def ->
                val active = def.key == selected.key
                val inactiveBg = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)
                val chipBg by animateColorAsState(
                    targetValue = if (active) palette.primary else inactiveBg,
                    animationSpec = tween(200),
                    label = "shelfChipBg_${def.key}",
                )
                val chipFg by animateColorAsState(
                    targetValue = if (active) palette.primaryOn else palette.text1,
                    animationSpec = tween(200),
                    label = "shelfChipFg_${def.key}",
                )
                Box(
                    modifier = Modifier
                        .glasmioPressScale(pressedScale = 0.94f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(chipBg)
                        .clickable { onSelect(def) }
                        .padding(horizontal = 13.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = def.label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = chipFg,
                    )
                }
            }
        }
    }
}

@Composable
fun DiscoverPosterTile(
    session: FnSession?,
    repository: FnMediaRepository?,
    title: String,
    subtitle: String,
    posterUrl: String?,
    score: Double,
    rankNumber: Int?,
    inLibrary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = modifier.clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.bg2),
        ) {
            if (!posterUrl.isNullOrBlank()) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = posterUrl,
                    width = 360,
                    modifier = Modifier.matchParentSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = palette.text3,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(28.dp),
                )
            }

            if (rankNumber != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            when (rankNumber) {
                                1 -> Color(0xFFE5A000)
                                2 -> Color(0xFF7D8FA3)
                                3 -> Color(0xFFB86B35)
                                else -> Color(0xB312151C)
                            }
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = rankNumber.toString(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
            }

            if (inLibrary) {
                InLibraryBadge(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )
            }

            if (score > 0.1) {
                ScorePill(
                    score = score,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                )
            }
        }

        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text0,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun InLibraryBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xD92B8A4E))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = "已在库",
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
    }
}

@Composable
private fun ScorePill(
    score: Double,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xB80E1118))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Star,
            contentDescription = null,
            tint = Color(0xFFF5B400),
            modifier = Modifier.size(11.dp),
        )
        Text(
            text = String.format(Locale.US, "%.1f", score),
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
    }
}

@Composable
private fun DiscoverShelfSkeleton(heightDp: Int, isBanner: Boolean = false) {
    val isDark = AniBoxColors.palette.isDark
    if (isBanner) {
        SkeletonBox(
            isDark = isDark,
            cornerRadius = 18.dp,
            modifier = Modifier
                .fillMaxWidth()
                .height(heightDp.dp)
                .padding(horizontal = 16.dp),
        )
    } else {
        val cardWidth = LocalAniBoxLayout.current.posterRailCardWidth
        val posterHeight = (heightDp - 34).coerceAtLeast(120).dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            repeat(4) {
                Column(
                    modifier = Modifier.width(cardWidth),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SkeletonBox(
                        isDark = isDark,
                        cornerRadius = 12.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(posterHeight),
                    )
                    SkeletonBox(
                        isDark = isDark,
                        cornerRadius = 5.dp,
                        modifier = Modifier
                            .fillMaxWidth(0.76f)
                            .height(11.dp),
                    )
                    SkeletonBox(
                        isDark = isDark,
                        cornerRadius = 5.dp,
                        modifier = Modifier
                            .fillMaxWidth(0.45f)
                            .height(9.dp),
                    )
                }
            }
        }
    }
}
