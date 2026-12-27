package com.anibox.tv.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backspace
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.TvPairPurpose
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvLanPushEvent
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvQrCodeImage
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.discover.TvDiscoverPosterCard
import com.anibox.tv.ui.discover.normalizeTitleKey
import com.anibox.tv.ui.home.TvMediaPosterTile
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay

/**
 * Apple TV 风格双栏全局搜索页：
 * - 左栏：遥控器大屏字母/数字键盘 + 手机扫码推中文搜索词二维码（零打字体验）；
 * - 右栏：飞牛本地媒体库实时过滤 + TMDB 全球片库检索结果。
 */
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

    val pairState by container.lanPushServer.sessionState.collectAsState()

    DisposableEffect(Unit) {
        container.lanPushServer.createSession(TvPairPurpose.SEARCH)
        onDispose {
            container.lanPushServer.clearSession()
        }
    }

    LaunchedEffect(session?.accountCacheKey) {
        if (session != null) {
            allLibItems = runCatching {
                container.mediaRepository.fetchAllLibraryItems(session)
            }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(Unit) {
        container.lanPushServer.events.collect { ev ->
            if (ev is TvLanPushEvent.SearchPush) {
                query = ev.keyword
                TvToastBus.show("已收到手机推送搜索词：${ev.keyword}")
            }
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

    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(
                top = TvMetrics.TopBarClearance + 8.dp,
                start = TvMetrics.OverscanHorizontal,
                end = TvMetrics.OverscanHorizontal,
                bottom = 24.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        // 左侧：搜索输入展示 + 遥控键盘 + 扫码推词
        Column(
            modifier = Modifier
                .width(340.dp)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(TvMetrics.RadiusMd))
                    .background(palette.surface1)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(TvMetrics.RadiusMd))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvAnimatedIcon(Icons.Rounded.Search, null, tint = palette.accent, modifier = Modifier.size(20.dp))
                Text(
                    text = query.ifBlank { "遥控按键或手机扫码搜片" },
                    color = if (query.isBlank()) palette.textMuted else palette.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvActionPill(
                    onClick = { if (query.isNotEmpty()) query = query.dropLast(1) },
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    modifier = Modifier.weight(1f).focusRequester(contentFocusRequester),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Backspace, "退格", tint = fg, modifier = Modifier.size(16.dp))
                    Text("退格", color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                TvActionPill(
                    onClick = { query = "" },
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    modifier = Modifier.weight(1f),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Clear, "清空", tint = fg, modifier = Modifier.size(16.dp))
                    Text("清空", color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }

            // 6x6 字母数字输入键盘
            val keys = remember {
                ("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789").map { it.toString() }
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                items(keys, key = { "key_$it" }) { ch ->
                    TvFocusCard(
                        onClick = { query += ch },
                        shape = RoundedCornerShape(10.dp),
                        focusedScale = 1.08f,
                        unfocusedBg = palette.surface1,
                        focusedBg = palette.primaryActionBg,
                        modifier = Modifier.height(36.dp),
                    ) { focused ->
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = ch,
                                color = if (focused) palette.primaryActionOn else palette.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            // AniBox 手机端专属动态扫码推词卡片
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(TvMetrics.RadiusMd))
                    .background(palette.glassBg)
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(TvMetrics.RadiusMd))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvQrCodeImage(
                    content = pairState?.qrContent.orEmpty(),
                    modifier = Modifier.size(84.dp),
                    padding = 5.dp,
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = "AniBox 手机扫码搜片",
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "使用手机端「扫一扫」推送中文片名",
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                    TvActionPill(
                        onClick = {
                            val wait = container.lanPushServer.createSession(TvPairPurpose.SEARCH, manual = true)
                            if (wait > 0) TvToastBus.show("请 $wait 秒后再刷新")
                        },
                        horizontalPadding = 10.dp,
                        verticalPadding = 4.dp,
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(13.dp))
                        Text("刷新码", color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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
                        text = "输入片名、番剧名或手机扫码推送关键词",
                        color = palette.textSecondary,
                        fontSize = 16.sp,
                    )
                }
            } else if (searching && localHits.isEmpty() && tmdbHits.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                }
            } else if (localHits.isEmpty() && tmdbHits.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("未找到与 \"$query\" 相关的影片", color = palette.textSecondary, fontSize = 16.sp)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 158.dp),
                    contentPadding = PaddingValues(bottom = 28.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.fillMaxSize(),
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
