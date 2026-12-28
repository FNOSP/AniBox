package com.anibox.tv.ui.discover

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.BgmCalendarDay
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.DiscoverShelfDef
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.DiscoverClient
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPivotRow
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import java.time.LocalDate
import java.util.Locale

/**
 * Polaris 大屏精选发现流（今日趋势横幅 + 热门榜单 + 今日新番 + 地区高分 + 平台片厂）。
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun TvDiscoverFlowPane(
    session: FnSession?,
    bgmDays: List<BgmCalendarDay>,
    refreshTick: Int,
    matchInLibrary: (DiscoverMediaItem) -> FnMediaItem?,
    matchBgmInLibrary: (BgmCalendarItem) -> FnMediaItem?,
    onClickTmdb: (DiscoverMediaItem) -> Unit,
    onClickBgm: (BgmCalendarItem) -> Unit,
    onJumpCalendar: () -> Unit,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val shelfCache = remember { mutableStateMapOf<String, List<DiscoverMediaItem>>() }
    var rankTab by remember { mutableStateOf(DiscoverClient.RANK_TABS.first()) }
    var ambientTab by remember { mutableStateOf(DiscoverClient.AMBIENT_TABS.first()) }
    var brandTab by remember { mutableStateOf(DiscoverClient.BRAND_TABS.first()) }
    var loadingInitial by remember { mutableStateOf(true) }

    LaunchedEffect(refreshTick) {
        val force = refreshTick > 0
        if (force) shelfCache.clear()
        loadingInitial = shelfCache.isEmpty()
        supervisorScope {
            val m = async { container.discoverClient.fetchShelf(DiscoverClient.MARQUEE_SHELF, force = force) }
            val r = async { container.discoverClient.fetchShelf(rankTab, force = force) }
            val a = async { container.discoverClient.fetchShelf(ambientTab, force = force) }
            val b = async { container.discoverClient.fetchShelf(brandTab, force = force) }
            shelfCache[DiscoverClient.MARQUEE_SHELF.key] = m.await()
            shelfCache[rankTab.key] = r.await()
            shelfCache[ambientTab.key] = a.await()
            shelfCache[brandTab.key] = b.await()
        }
        loadingInitial = false
    }

    LaunchedEffect(rankTab.key) {
        if (shelfCache[rankTab.key].isNullOrEmpty()) {
            shelfCache[rankTab.key] = container.discoverClient.fetchShelf(rankTab)
        }
    }
    LaunchedEffect(ambientTab.key) {
        if (shelfCache[ambientTab.key].isNullOrEmpty()) {
            shelfCache[ambientTab.key] = container.discoverClient.fetchShelf(ambientTab)
        }
    }
    LaunchedEffect(brandTab.key) {
        if (shelfCache[brandTab.key].isNullOrEmpty()) {
            shelfCache[brandTab.key] = container.discoverClient.fetchShelf(brandTab)
        }
    }

    val marqueeItems = shelfCache[DiscoverClient.MARQUEE_SHELF.key].orEmpty()
    val rankItems = shelfCache[rankTab.key].orEmpty()
    val ambientItems = shelfCache[ambientTab.key].orEmpty()
    val brandItems = shelfCache[brandTab.key].orEmpty()
    val todayWeekday = LocalDate.now().dayOfWeek.value
    val todayBgm = remember(bgmDays, todayWeekday) {
        bgmDays.firstOrNull { it.weekdayId == todayWeekday }?.items.orEmpty()
    }

    if (loadingInitial && marqueeItems.isEmpty() && rankItems.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
        }
        return
    }

    val listState = rememberLazyListState()
    val flowBringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 76.dp, bottomMargin = 96.dp)
    CompositionLocalProvider(LocalBringIntoViewSpec provides flowBringSpec) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .tvDpadEdgeScroll(listState)
            .tvVerticalFadingEdge(
                listState = listState,
                topFadeHeight = 26.dp,
                bottomFadeHeight = 46.dp,
            ),
        contentPadding = PaddingValues(top = 14.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        // 1. 今日焦点趋势宽幅横幅
        if (marqueeItems.isNotEmpty()) {
            item(key = "disc_marquee") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "今日焦点趋势",
                        color = palette.textPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = TvMetrics.OverscanHorizontal),
                    )
                    TvPivotRow {
                        items(marqueeItems.take(8), key = { "mq_${it.tmdbId}" }) { item ->
                            val inLib = matchInLibrary(item) != null
                            TvFocusCard(
                                onClick = { onClickTmdb(item) },
                                shape = RoundedCornerShape(TvMetrics.RadiusLg),
                                focusedScale = 1.045f,
                                modifier = Modifier
                                    .width(432.dp)
                                    .height(242.dp),
                            ) {
                                Box(modifier = Modifier.fillMaxSize()) {
                                    TvPosterImage(
                                        repository = container.mediaRepository,
                                        session = session,
                                        path = item.backdropUrl ?: item.posterUrl,
                                        width = 860,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(
                                                Brush.verticalGradient(
                                                    0.2f to Color.Transparent,
                                                    1f to Color.Black.copy(alpha = 0.88f),
                                                ),
                                            ),
                                    )
                                    if (inLib) {
                                        InLibBadge(
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .padding(14.dp),
                                        )
                                    }
                                    Column(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(18.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Text(
                                            text = item.title,
                                            color = Color.White,
                                            fontSize = 22.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            if (item.year.isNotBlank()) {
                                                Text(item.year, color = palette.textSecondary, fontSize = 15.sp)
                                            }
                                            if (item.voteAverage > 0.0) {
                                                Text(
                                                    text = String.format(Locale.US, "TMDB %.1f", item.voteAverage),
                                                    color = palette.gold,
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.SemiBold,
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

        // 2. 热门排行榜（带大号排名角标）
        item(key = "disc_rank") {
            DiscoverShelfBlock(
                title = "热门排行榜",
                tabs = DiscoverClient.RANK_TABS,
                selected = rankTab,
                onSelectTab = { rankTab = it },
            ) {
                TvPivotRow {
                    itemsIndexed(rankItems.take(15), key = { _, it -> "rk_${rankTab.key}_${it.tmdbId}" }) { idx, item ->
                        TvDiscoverPosterCard(
                            title = item.title,
                            imageUrl = item.posterUrl ?: item.backdropUrl,
                            score = item.voteAverage,
                            subLabel = item.year.ifBlank { if (item.mediaType == "movie") "电影" else "剧集" },
                            inLibrary = matchInLibrary(item) != null,
                            rankNumber = idx + 1,
                            session = session,
                            onClick = { onClickTmdb(item) },
                        )
                    }
                }
            }
        }

        // 3. 今日新番放送
        if (todayBgm.isNotEmpty()) {
            item(key = "disc_bgm_today") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = TvMetrics.OverscanHorizontal),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "今日新番放送",
                            color = palette.textPrimary,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        TvActionPill(
                            onClick = onJumpCalendar,
                            horizontalPadding = 18.dp,
                            verticalPadding = 8.dp,
                        ) { _, fg ->
                            Text("完整放送表", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            TvAnimatedIcon(Icons.Rounded.ChevronRight, null, tint = fg, modifier = Modifier.size(20.dp))
                        }
                    }
                    TvPivotRow {
                        items(todayBgm, key = { "bgm_t_${it.id}" }) { bgm ->
                            TvDiscoverPosterCard(
                                title = bgm.displayTitle,
                                imageUrl = bgm.imageUrl,
                                score = bgm.score,
                                subLabel = bgm.airTimeLabel.ifBlank { bgm.nextEpisodeLabel.ifBlank { "今日更新" } },
                                inLibrary = matchBgmInLibrary(bgm) != null,
                                rankNumber = null,
                                session = session,
                                onClick = { onClickBgm(bgm) },
                            )
                        }
                    }
                }
            }
        }

        // 4. 地区与高分精选
        item(key = "disc_ambient") {
            DiscoverShelfBlock(
                title = "地区与高分精选",
                tabs = DiscoverClient.AMBIENT_TABS,
                selected = ambientTab,
                onSelectTab = { ambientTab = it },
            ) {
                TvPivotRow {
                    items(ambientItems.take(18), key = { "amb_${ambientTab.key}_${it.tmdbId}" }) { item ->
                        TvDiscoverPosterCard(
                            title = item.title,
                            imageUrl = item.posterUrl ?: item.backdropUrl,
                            score = item.voteAverage,
                            subLabel = item.year,
                            inLibrary = matchInLibrary(item) != null,
                            rankNumber = null,
                            session = session,
                            onClick = { onClickTmdb(item) },
                        )
                    }
                }
            }
        }

        // 5. 平台与片厂精选
        item(key = "disc_brand") {
            DiscoverShelfBlock(
                title = "平台与片厂精选",
                tabs = DiscoverClient.BRAND_TABS,
                selected = brandTab,
                onSelectTab = { brandTab = it },
            ) {
                TvPivotRow {
                    items(brandItems.take(18), key = { "br_${brandTab.key}_${it.tmdbId}" }) { item ->
                        TvDiscoverPosterCard(
                            title = item.title,
                            imageUrl = item.posterUrl ?: item.backdropUrl,
                            score = item.voteAverage,
                            subLabel = item.year,
                            inLibrary = matchInLibrary(item) != null,
                            rankNumber = null,
                            session = session,
                            onClick = { onClickTmdb(item) },
                        )
                    }
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
private fun DiscoverShelfBlock(
    title: String,
    tabs: List<DiscoverShelfDef>,
    selected: DiscoverShelfDef,
    onSelectTab: (DiscoverShelfDef) -> Unit,
    content: @Composable () -> Unit,
) {
    val palette = TvThemeTokens.palette
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(
                modifier = Modifier
                    .weight(1f)
                    .focusRestorer()
                    .focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                tabs.forEach { tab ->
                    TvActionPill(
                        onClick = { onSelectTab(tab) },
                        selected = tab.key == selected.key,
                        horizontalPadding = 16.dp,
                        verticalPadding = 8.dp,
                    ) { _, fg ->
                        Text(tab.label, color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        content()
    }
}

@Composable
internal fun TvDiscoverPosterCard(
    title: String,
    imageUrl: String?,
    score: Double,
    subLabel: String,
    inLibrary: Boolean,
    rankNumber: Int?,
    session: FnSession?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette

    Column(
        modifier = modifier.width(184.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TvFocusCard(
            onClick = onClick,
            shape = RoundedCornerShape(TvMetrics.RadiusMd),
            focusedScale = 1.06f,
            modifier = Modifier
                .width(184.dp)
                .height(272.dp),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                TvPosterImage(
                    repository = container.mediaRepository,
                    session = session,
                    path = imageUrl,
                    width = 440,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(64.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.80f),
                            ),
                        ),
                )
                if (rankNumber != null) {
                    Text(
                        text = "$rankNumber",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (rankNumber <= 3) palette.accent else Color(0x8C5D6574))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                } else if (inLibrary) {
                    InLibBadge(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp),
                    )
                }
                if (score > 0.0) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0x8C5D6574))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TvAnimatedIcon(Icons.Rounded.Star, null, tint = palette.gold, modifier = Modifier.size(14.dp))
                        Text(
                            text = String.format(Locale.US, "%.1f", score),
                            color = palette.gold,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                if (subLabel.isNotBlank()) {
                    Text(
                        text = subLabel,
                        color = Color.White.copy(alpha = 0.90f),
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun InLibBadge(modifier: Modifier = Modifier) {
    val palette = TvThemeTokens.palette
    Text(
        text = "已在库",
        color = Color.White,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(palette.success.copy(alpha = 0.90f))
            .padding(horizontal = 9.dp, vertical = 4.dp),
    )
}
