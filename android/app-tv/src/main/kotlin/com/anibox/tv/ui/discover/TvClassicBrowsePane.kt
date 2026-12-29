package com.anibox.tv.ui.discover

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * 高级分类检索大屏视图（剧集/电影 × 当季热播/高分经典/即将上映 × 排序，支持无限分页加载）。
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun TvClassicBrowsePane(
    session: FnSession?,
    matchInLibrary: (DiscoverMediaItem) -> FnMediaItem?,
    onClickTmdb: (DiscoverMediaItem) -> Unit,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    var mediaType by remember { mutableStateOf("tv") }
    var subTab by remember { mutableStateOf("season") }
    var sortByRating by remember { mutableStateOf(false) }

    var items by remember { mutableStateOf<List<DiscoverMediaItem>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var loading by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }

    LaunchedEffect(mediaType, subTab, sortByRating) {
        items = emptyList()
        page = 1
        hasMore = true
        loading = true
        val first = container.discoverClient.fetchClassicDiscover(mediaType, subTab, sortByRating, page = 1)
        items = first
        hasMore = first.size >= 15
        loading = false
    }

    LaunchedEffect(page) {
        if (page <= 1 || loading || !hasMore) return@LaunchedEffect
        loading = true
        val more = container.discoverClient.fetchClassicDiscover(mediaType, subTab, sortByRating, page = page)
        val seen = items.mapTo(HashSet()) { it.tmdbId }
        val filtered = more.filter { seen.add(it.tmdbId) }
        items = items + filtered
        hasMore = filtered.isNotEmpty()
        loading = false
    }

    Column(modifier = Modifier.fillMaxSize()) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 10.dp)
                .focusRestorer()
                .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TvActionPill(onClick = { mediaType = "tv" }, selected = mediaType == "tv", horizontalPadding = 18.dp, verticalPadding = 10.dp) { _, fg ->
                Text("剧集", color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            TvActionPill(onClick = { mediaType = "movie" }, selected = mediaType == "movie", horizontalPadding = 18.dp, verticalPadding = 10.dp) { _, fg ->
                Text("电影", color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }

            TvActionPill(onClick = { subTab = "season" }, selected = subTab == "season", horizontalPadding = 18.dp, verticalPadding = 10.dp) { _, fg ->
                Text("当季热播", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
            TvActionPill(onClick = { subTab = "popular" }, selected = subTab == "popular", horizontalPadding = 18.dp, verticalPadding = 10.dp) { _, fg ->
                Text("经典热门", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
            TvActionPill(onClick = { subTab = "upcoming" }, selected = subTab == "upcoming", horizontalPadding = 18.dp, verticalPadding = 10.dp) { _, fg ->
                Text("即将上映", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }

            TvActionPill(onClick = { sortByRating = !sortByRating }, selected = sortByRating, horizontalPadding = 18.dp, verticalPadding = 10.dp) { _, fg ->
                Text(if (sortByRating) "按评分排序" else "按热度排序", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }

        if (loading && items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
            }
        } else if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无匹配筛选条件的作品", color = palette.textSecondary, fontSize = 18.sp)
            }
        } else {
            val gridState = rememberLazyGridState()
            var focusedGridIndex by remember(mediaType, subTab, sortByRating) { mutableIntStateOf(-1) }
            val gridBringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 48.dp, bottomMargin = 96.dp)
            CompositionLocalProvider(LocalBringIntoViewSpec provides gridBringSpec) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(minSize = 188.dp),
                    contentPadding = PaddingValues(
                        start = TvMetrics.OverscanHorizontal,
                        end = TvMetrics.OverscanHorizontal,
                        top = 18.dp,
                        bottom = 88.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .tvDpadEdgeScroll(
                            gridState = gridState,
                            focusedItemIndexProvider = { focusedGridIndex },
                        )
                        .tvVerticalFadingEdge(
                            gridState = gridState,
                            topFadeHeight = 24.dp,
                            bottomFadeHeight = 44.dp,
                        ),
                ) {
                    itemsIndexed(items, key = { _, it -> "br_${mediaType}_${subTab}_${it.tmdbId}" }) { idx, item ->
                        if (idx >= items.size - 8 && hasMore && !loading) {
                            LaunchedEffect(items.size) { page++ }
                        }
                        TvDiscoverPosterCard(
                            title = item.title,
                            imageUrl = item.posterUrl ?: item.backdropUrl,
                            score = item.voteAverage,
                            subLabel = item.year,
                            inLibrary = matchInLibrary(item) != null,
                            rankNumber = null,
                            session = session,
                            onClick = { onClickTmdb(item) },
                            modifier = Modifier.onFocusChanged { if (it.hasFocus) focusedGridIndex = idx },
                        )
                    }
                }
            }
        }
    }
}
