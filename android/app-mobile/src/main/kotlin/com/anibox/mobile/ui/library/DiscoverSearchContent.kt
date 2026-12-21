package com.anibox.mobile.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.glasmioPressScale

private val KIND_OPTIONS = listOf("tv" to "剧集", "movie" to "电影")
private val SUB_OPTIONS = listOf("season" to "当季", "popular" to "热门", "upcoming" to "即将播出")
private val SORT_OPTIONS = listOf(false to "按热度", true to "按评分")

/**
 * 手机端「高级检索与搜索」页（对齐桌面端 SourcePane：飞牛库内检索 + TMDB 筛选/搜索）。
 */
@Composable
fun DiscoverSearchContent(
    session: FnSession?,
    repository: FnMediaRepository?,
    query: String,
    mediaType: String,
    subTab: String,
    sortByRating: Boolean,
    searching: Boolean,
    localMatches: List<FnMediaItem>,
    tmdbResults: List<DiscoverMediaItem>,
    libIndex: Map<String, FnMediaItem>,
    onQueryChange: (String) -> Unit,
    onTriggerSearch: () -> Unit,
    onClearSearch: () -> Unit,
    onSelectMediaType: (String) -> Unit,
    onSelectSubTab: (String) -> Unit,
    onSelectSortByRating: (Boolean) -> Unit,
    onOpenLocalItem: (FnMediaItem) -> Unit,
    onClickTmdb: (DiscoverMediaItem) -> Unit,
    headerTopInset: Dp = 0.dp,
    expandedHeaderInset: Dp = 0.dp,
    collapsed: Boolean = false,
    scrollToTopSignal: Int = 0,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val hasActiveQuery = query.trim().isNotEmpty()
    val gridState = rememberLazyGridState()
    val gridTopPadding = expandedHeaderInset + if (hasActiveQuery) 58.dp else 98.dp
    // 往下滑浏览海报时平滑收起搜索框与筛选标签，往上拉时再展开（已输入关键词时保持可见方便修改）
    val controlsVisible = !collapsed || hasActiveQuery

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) {
            gridState.animateScrollToItem(0)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 1. 底层全屏结果网格（滚动时海报直接穿过顶部透明搜索栏、筛选 Tab 栏与主顶栏背后）
        if (searching && tmdbResults.isEmpty() && localMatches.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = gridTopPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    color = palette.primary,
                )
            }
        } else {
            val layout = LocalAniBoxLayout.current
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(layout.posterGridColumns),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = layout.horizontalPadding,
                    end = layout.horizontalPadding,
                    top = gridTopPadding,
                    bottom = if (layout.useNavigationRail) 40.dp else 112.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(if (layout.isTablet) 16.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (layout.isTablet) 18.dp else 14.dp),
            ) {
                if (hasActiveQuery && localMatches.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            text = "飞牛媒体库命中 (${localMatches.size})",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.success,
                        )
                    }
                    items(localMatches, key = { "local_${it.guid}" }) { local ->
                        Column(
                            modifier = Modifier.clickable { onOpenLocalItem(local) },
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp)),
                            ) {
                                FnPosterImage(
                                    repository = repository,
                                    session = session,
                                    path = local.posterPath ?: local.backdropPath,
                                    width = 360,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(156.dp),
                                )
                            }
                            Text(
                                text = local.title,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text0,
                                maxLines = 1,
                            )
                            if (local.releaseYear.isNotBlank()) {
                                Text(
                                    text = local.releaseYear,
                                    fontSize = 11.sp,
                                    color = palette.text2,
                                )
                            }
                        }
                    }
                }

                if (hasActiveQuery && tmdbResults.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            text = "TMDB 全库匹配 (${tmdbResults.size})",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                            modifier = Modifier.padding(top = if (localMatches.isNotEmpty()) 6.dp else 0.dp),
                        )
                    }
                }

                items(tmdbResults, key = { "tmdb_${it.mediaType}_${it.tmdbId}" }) { item ->
                    DiscoverPosterTile(
                        session = session,
                        repository = repository,
                        title = item.title,
                        subtitle = item.year.ifBlank { if (item.mediaType == "movie") "电影" else "剧集" },
                        posterUrl = item.posterUrl,
                        score = item.voteAverage,
                        rankNumber = null,
                        inLibrary = DiscoverMatcher.findInLib(libIndex, item) != null,
                        onClick = { onClickTmdb(item) },
                    )
                }

                if (!searching && localMatches.isEmpty() && tmdbResults.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 64.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (hasActiveQuery) "未找到相关影视作品" else "暂无数据",
                                fontSize = 13.sp,
                                color = palette.text2,
                            )
                        }
                    }
                }
            }
        }

        // 2. 顶层悬浮透明搜索框 + 筛选 Tab 栏（纯透明底无缝衔接主顶栏；下滑平滑收起、上拉再展开）
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(animationSpec = tween(220)) + expandVertically(
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 380f),
                expandFrom = Alignment.Top,
            ),
            exit = fadeOut(animationSpec = tween(180)) + shrinkVertically(
                animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f),
                shrinkTowards = Alignment.Top,
            ),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .zIndex(5f)
                .padding(top = headerTopInset),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .liquidGlassSurface(cornerRadius = 14.dp, isDark = palette.isDark, strong = true)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = palette.text2,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = "搜索飞牛媒体库或 TMDB 作品...",
                                fontSize = 13.sp,
                                color = palette.text3,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = onQueryChange,
                            singleLine = true,
                            textStyle = TextStyle(color = palette.text0, fontSize = 13.sp),
                            cursorBrush = SolidColor(palette.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { onTriggerSearch() }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "清空",
                            tint = palette.text2,
                            modifier = Modifier
                                .size(18.dp)
                                .clickable(onClick = onClearSearch),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.primary)
                        .clickable(onClick = onTriggerSearch)
                        .padding(horizontal = 15.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "搜索",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryOn,
                    )
                }
            }

            if (!hasActiveQuery) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(KIND_OPTIONS, key = { "k_${it.first}" }) { (k, label) ->
                        FilterChipItem(
                            label = label,
                            selected = mediaType == k,
                            onClick = { onSelectMediaType(k) },
                        )
                    }
                    items(SUB_OPTIONS, key = { "s_${it.first}" }) { (s, label) ->
                        FilterChipItem(
                            label = label,
                            selected = subTab == s,
                            onClick = { onSelectSubTab(s) },
                        )
                    }
                    items(SORT_OPTIONS, key = { "sort_${it.first}" }) { (byRating, label) ->
                        FilterChipItem(
                            label = label,
                            selected = sortByRating == byRating,
                            onClick = { onSelectSortByRating(byRating) },
                        )
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun FilterChipItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .glasmioPressScale(0.95f)
            .clip(RoundedCornerShape(999.dp))
            .then(
                if (selected) {
                    Modifier.background(palette.primary)
                } else {
                    Modifier.liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                }
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 13.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) palette.primaryOn else palette.text1,
        )
    }
}
