package com.anibox.tv.ui.search

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backspace
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.discover.TvDiscoverPosterCard
import com.anibox.tv.ui.discover.normalizeTitleKey
import com.anibox.tv.ui.home.TvMediaPosterTile
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay

/**
 * Apple TV 风格双栏全局搜索页：
 * - 左栏：紧凑搜索输入框 + 退格/清空 + A-Z 与 0-9 共 36 键一屏全显固定网格（无滚动、无扫码遮挡）；
 * - 右栏：飞牛本地媒体库实时过滤 + TMDB 全球片库检索结果。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvSearchScreen(
    session: FnSession?,
    contentFocusRequester: FocusRequester,
    onOpenFnItem: (FnMediaItem) -> Unit,
    onOpenDiscoverTmdb: (DiscoverMediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette

    var query by remember { mutableStateOf("") }
    var allLibItems by remember(session?.accountCacheKey) { mutableStateOf<List<FnMediaItem>>(emptyList()) }
    var tmdbHits by remember { mutableStateOf<List<DiscoverMediaItem>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }

    LaunchedEffect(session?.accountCacheKey) {
        if (session != null) {
            allLibItems = runCatching {
                container.mediaRepository.fetchAllLibraryItems(session)
            }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(query) {
        val kw = query.trim()
        if (kw.isEmpty()) {
            tmdbHits = emptyList()
            searching = false
            return@LaunchedEffect
        }
        delay(320L)
        searching = true
        tmdbHits = runCatching { container.discoverClient.searchTmdb(kw) }.getOrDefault(emptyList())
        searching = false
    }

    val localHits = remember(query, allLibItems) {
        val kw = query.trim().lowercase()
        if (kw.isEmpty()) {
            emptyList()
        } else {
            allLibItems.filter { item ->
                item.title.lowercase().contains(kw) ||
                    item.overview.lowercase().contains(kw) ||
                    item.genres.any { it.lowercase().contains(kw) }
            }.take(24)
        }
    }

    val libIndex = remember(allLibItems) {
        buildMap<String, FnMediaItem> {
            allLibItems.forEach {
                if (it.tmdbId > 0) put("tmdb:${it.tmdbId}", it)
                val n = normalizeTitleKey(it.title)
                if (n.isNotEmpty()) putIfAbsent("t:$n", it)
            }
        }
    }

    val keyRows = remember {
        ("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789").map { it.toString() }.chunked(6)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = TvMetrics.OverscanHorizontal),
    ) {
        val compact = maxHeight <= 496.dp

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            // 左侧：搜索输入 + 退格/清空 + 完整 6×6 字母数字键盘（A-Z + 0-9 一屏全显）
            Column(
                modifier = Modifier
                    .width(372.dp)
                    .fillMaxHeight()
                    .padding(top = TvMetrics.TopBarClearance + 4.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
            ) {
                val inputInteraction = remember { MutableInteractionSource() }
                val inputFocused by inputInteraction.collectIsFocusedAsState()
                val inputShape = RoundedCornerShape(TvMetrics.RadiusMd)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (compact) 46.dp else 52.dp)
                        .clip(inputShape)
                        .background(if (inputFocused) palette.surface2 else palette.surface1)
                        .border(
                            width = if (inputFocused) 1.5.dp else 1.dp,
                            color = if (inputFocused) palette.focusRing else palette.glassBorder,
                            shape = inputShape,
                        )
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TvAnimatedIcon(Icons.Rounded.Search, null, tint = palette.accent, modifier = Modifier.size(22.dp))
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = "输入片名或关键词",
                                color = palette.textMuted,
                                fontSize = 18.sp,
                                maxLines = 1,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            interactionSource = inputInteraction,
                            textStyle = TextStyle(
                                color = palette.textPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            cursorBrush = SolidColor(palette.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionPill(
                        onClick = { if (query.isNotEmpty()) query = query.dropLast(1) },
                        horizontalPadding = 16.dp,
                        verticalPadding = if (compact) 8.dp else 10.dp,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(contentFocusRequester),
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Backspace, "退格", tint = fg, modifier = Modifier.size(19.dp))
                        Text("退格", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                    TvActionPill(
                        onClick = { query = "" },
                        horizontalPadding = 16.dp,
                        verticalPadding = if (compact) 8.dp else 10.dp,
                        modifier = Modifier.weight(1f),
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Clear, "清空", tint = fg, modifier = Modifier.size(19.dp))
                        Text("清空", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                }

                // 固定 6 行 × 6 列（A-Z + 0-9），按可用高度均匀自适应，一屏完整展示无任何裁切
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
                ) {
                    keyRows.forEach { rowKeys ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
                        ) {
                            rowKeys.forEach { ch ->
                                TvFocusCard(
                                    onClick = { query += ch },
                                    shape = RoundedCornerShape(10.dp),
                                    focusedScale = 1.07f,
                                    unfocusedBg = palette.surface1,
                                    focusedBg = palette.primaryActionBg,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                ) { focused ->
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = ch,
                                            color = if (focused) palette.primaryActionOn else palette.textPrimary,
                                            fontSize = if (compact) 16.sp else 18.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 右侧：搜索结果海报网格
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (query.isBlank()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "输入片名、番剧名或首字母开始搜索",
                            color = palette.textSecondary,
                            fontSize = 19.sp,
                        )
                    }
                } else if (searching && localHits.isEmpty() && tmdbHits.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                    }
                } else if (localHits.isEmpty() && tmdbHits.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("未找到与 \"$query\" 相关的影片", color = palette.textSecondary, fontSize = 19.sp)
                    }
                } else {
                    val resultGridState = rememberLazyGridState()
                    val resultBringSpec = rememberTvVerticalBringIntoViewSpec(
                        topMargin = TvMetrics.TopBarClearance + 28.dp,
                        bottomMargin = 96.dp,
                    )
                    CompositionLocalProvider(LocalBringIntoViewSpec provides resultBringSpec) {
                        LazyVerticalGrid(
                            state = resultGridState,
                            columns = GridCells.Adaptive(minSize = 188.dp),
                            contentPadding = PaddingValues(
                                top = TvMetrics.TopBarClearance + 8.dp,
                                bottom = 88.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .tvDpadEdgeScroll(resultGridState)
                                .tvVerticalFadingEdge(
                                    gridState = resultGridState,
                                    topFadeHeight = 40.dp,
                                    bottomFadeHeight = 52.dp,
                                    topClearance = TvMetrics.TopBarClearance - 14.dp,
                                ),
                        ) {
                        items(localHits, key = { "loc_${it.guid}" }) { item ->
                            TvMediaPosterTile(
                                item = item,
                                repository = container.mediaRepository,
                                session = session,
                                onClick = { onOpenFnItem(item) },
                            )
                        }
                        items(tmdbHits, key = { "tmdb_${it.mediaType}_${it.tmdbId}" }) { item ->
                            val localHit = libIndex["tmdb:${item.tmdbId}"]
                                ?: libIndex["t:${normalizeTitleKey(item.title)}"]
                            TvDiscoverPosterCard(
                                title = item.title,
                                imageUrl = item.posterUrl ?: item.backdropUrl,
                                score = item.voteAverage,
                                subLabel = item.year.ifBlank { if (item.mediaType == "movie") "电影" else "剧集" },
                                inLibrary = localHit != null,
                                rankNumber = null,
                                session = session,
                                onClick = {
                                    if (localHit != null) onOpenFnItem(localHit) else onOpenDiscoverTmdb(item)
                                },
                            )
                        }
                    }
                    }
                }
            }
        }
    }
}
