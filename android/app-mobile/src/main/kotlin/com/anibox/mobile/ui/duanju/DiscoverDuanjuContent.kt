package com.anibox.mobile.ui.duanju

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.profile.NasServiceStore
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

/**
 * 发现页「短剧」主视图（直连 NAS 内置红果短剧引擎，点击剧集复用现有 FullPlayerScreen 全屏播放与自动连播）。
 */
@Composable
fun DiscoverDuanjuContent(
    refreshNonce: Int = 0,
    scrollToTopSignal: Int = 0,
    topContentPadding: Dp = 0.dp,
    onPlaySession: (DuanjuPlaySession) -> Unit,
    onOpenNasSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val repo = remember(context) { DuanjuRepository(context) }
    val nasStore = remember(context) { NasServiceStore(context) }
    val nasRevision by NasServiceStore.configRevision.collectAsState()

    var status by remember { mutableStateOf<DuanjuStatusSnapshot?>(null) }
    var mode by remember { mutableStateOf(DuanjuFeedMode.RECOMMEND) }
    var genre by remember { mutableStateOf(DuanjuGenre.SHORT_PLAY) }
    var filterRows by remember { mutableStateOf<List<DuanjuFilterRow>>(emptyList()) }
    var filters by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var queryInput by remember { mutableStateOf("") }
    var submittedQuery by remember { mutableStateOf("") }
    var shareOpen by remember { mutableStateOf(false) }
    var shareInput by remember { mutableStateOf("") }
    var shareBusy by remember { mutableStateOf(false) }

    var items by remember { mutableStateOf<List<DuanjuDramaItem>>(emptyList()) }
    var hasMore by remember { mutableStateOf(false) }
    var nextOffset by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var favs by remember { mutableStateOf(repo.loadFavorites()) }
    var recents by remember { mutableStateOf(repo.loadRecents()) }
    var activeDrama by remember { mutableStateOf<DuanjuDramaItem?>(null) }
    val gridState = rememberLazyGridState()

    val favSet = remember(favs) { favs.map { it.seriesId }.toSet() }
    val recentMap = remember(recents) { recents.associateBy { it.seriesId } }

    fun loadFeed(append: Boolean) {
        if (mode == DuanjuFeedMode.FAV || mode == DuanjuFeedMode.RECENT) return
        scope.launch {
            if (append) loadingMore = true else {
                loading = true
                errorMsg = null
            }
            val snap = repo.probeStatus()
            status = snap
            if (snap.state != DuanjuAccessState.READY) {
                items = emptyList()
                hasMore = false
                loading = false
                loadingMore = false
                return@launch
            }
            val off = if (append) nextOffset else 0
            repo.fetchFeed(mode, genre, filters, submittedQuery, off).fold(
                onSuccess = { page ->
                    items = if (!append) {
                        page.items
                    } else {
                        val seen = items.map { it.seriesId }.toHashSet()
                        items + page.items.filter { it.seriesId !in seen }
                    }
                    hasMore = page.hasMore
                    nextOffset = page.nextOffset
                },
                onFailure = { e ->
                    if (!append) errorMsg = e.message ?: "加载失败"
                },
            )
            loading = false
            loadingMore = false
        }
    }

    LaunchedEffect(mode, genre, filters, submittedQuery, refreshNonce, nasRevision) {
        if (mode == DuanjuFeedMode.FAV) {
            favs = repo.loadFavorites()
        } else if (mode == DuanjuFeedMode.RECENT) {
            recents = repo.loadRecents()
        } else {
            loadFeed(false)
        }
    }

    LaunchedEffect(mode, genre, status?.state) {
        if (mode == DuanjuFeedMode.BROWSE && status?.state == DuanjuAccessState.READY) {
            filterRows = repo.fetchFilters(genre)
        }
    }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) {
            gridState.animateScrollToItem(0)
        }
    }

    val visibleItems = when (mode) {
        DuanjuFeedMode.FAV -> favs
        DuanjuFeedMode.RECENT -> recents
        else -> items
    }
    val showGuide = status != null &&
        status?.state != DuanjuAccessState.READY &&
        mode != DuanjuFeedMode.FAV &&
        mode != DuanjuFeedMode.RECENT

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 108.dp),
        state = gridState,
        contentPadding = PaddingValues(
            start = 14.dp,
            end = 14.dp,
            top = topContentPadding + 8.dp,
            bottom = 110.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize(),
    ) {
        // 顶部工具条（分类胶囊 + 搜索 + 分享链接）
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(DuanjuFeedMode.entries) { tab ->
                        val selected = submittedQuery.isBlank() && mode == tab
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (selected) palette.primary else palette.bg2)
                                .clickable {
                                    submittedQuery = ""
                                    mode = tab
                                }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = tab.label,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) Color.White else palette.text1,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = queryInput,
                        onValueChange = { queryInput = it },
                        placeholder = { Text("搜索红果短剧", fontSize = 13.sp) },
                        singleLine = true,
                        leadingIcon = {
                            Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        trailingIcon = if (queryInput.isNotEmpty() || submittedQuery.isNotEmpty()) {
                            {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "清空",
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable {
                                            queryInput = ""
                                            submittedQuery = ""
                                        },
                                )
                            }
                        } else null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submittedQuery = queryInput.trim() }),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (shareOpen) palette.primary.copy(alpha = 0.16f) else palette.bg2)
                            .clickable { shareOpen = !shareOpen },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Link,
                            contentDescription = "解析分享链接",
                            tint = if (shareOpen) palette.primary else palette.text0,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                if (shareOpen) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = shareInput,
                            onValueChange = { shareInput = it },
                            placeholder = { Text("粘贴红果短剧分享文案或链接", fontSize = 13.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.primary)
                                .clickable(enabled = !shareBusy) {
                                    val raw = shareInput.trim()
                                    if (raw.isEmpty()) return@clickable
                                    shareBusy = true
                                    scope.launch {
                                        repo.resolveShare(raw).fold(
                                            onSuccess = { found ->
                                                shareOpen = false
                                                shareInput = ""
                                                activeDrama = found
                                            },
                                            onFailure = { e ->
                                                AniBoxToast.show(e.message ?: "解析失败")
                                            },
                                        )
                                        shareBusy = false
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                        ) {
                            Text(
                                text = if (shareBusy) "解析中" else "打开",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                    }
                }

                if (submittedQuery.isBlank() &&
                    (mode == DuanjuFeedMode.LATEST || mode == DuanjuFeedMode.BROWSE) &&
                    status?.state == DuanjuAccessState.READY
                ) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(DuanjuGenre.entries) { g ->
                            val on = genre == g
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (on) palette.primary.copy(alpha = 0.16f) else palette.bg2)
                                    .clickable {
                                        genre = g
                                        filters = emptyMap()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = g.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (on) palette.primary else palette.text1,
                                )
                            }
                        }
                    }

                    if (mode == DuanjuFeedMode.BROWSE) {
                        filterRows.take(3).forEach { row ->
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                item {
                                    Text(
                                        text = row.name,
                                        fontSize = 12.sp,
                                        color = palette.text2,
                                        modifier = Modifier.padding(end = 2.dp),
                                    )
                                }
                                item {
                                    val allOn = filters[row.key].isNullOrEmpty()
                                    FilterPill("全部", allOn) {
                                        filters = filters - row.key
                                    }
                                }
                                items(row.options.take(18)) { opt ->
                                    val on = filters[row.key] == opt.value
                                    FilterPill(opt.label, on) {
                                        filters = filters + (row.key to opt.value)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showGuide) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                val snap = status!!
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp, horizontal = 12.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(palette.bg2)
                        .padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = palette.text1,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = when (snap.state) {
                            DuanjuAccessState.UNPAIRED -> "连接 NAS 自动接入红果短剧"
                            DuanjuAccessState.DISABLED -> "NAS 短剧接入已关闭"
                            DuanjuAccessState.INITIALIZING -> if (snap.updating) "NAS 红果内核更新中" else "NAS 红果引擎启动中"
                            else -> "暂时无法连接 NAS 短剧"
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Text(
                        text = snap.message,
                        fontSize = 13.sp,
                        color = palette.text1,
                        textAlign = TextAlign.Center,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (snap.localFlagDisabled) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.primary)
                                    .clickable {
                                        val cur = nasStore.load()
                                        nasStore.save(cur.copy(useDuanju = true))
                                        loadFeed(false)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 9.dp),
                            ) {
                                Text("一键启用", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.primary)
                                    .clickable(onClick = onOpenNasSettings)
                                    .padding(horizontal = 16.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Icons.Rounded.Settings, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Text("前往 NAS 服务", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.bg1)
                                .clickable { loadFeed(false) }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = palette.text0, modifier = Modifier.size(16.dp))
                            Text("重试", fontSize = 13.sp, color = palette.text0)
                        }
                    }
                }
            }
        } else if (loading && visibleItems.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = palette.primary, strokeWidth = 2.5.dp)
                }
            }
        } else if (errorMsg != null && visibleItems.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(errorMsg.orEmpty(), fontSize = 13.sp, color = Color(0xFFFF453A))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.bg2)
                            .clickable { loadFeed(false) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text("重试", fontSize = 13.sp, color = palette.text0)
                    }
                }
            }
        } else if (visibleItems.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 64.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = when (mode) {
                            DuanjuFeedMode.FAV -> "还没有收藏短剧"
                            DuanjuFeedMode.RECENT -> "暂无观看记录"
                            else -> "暂无匹配内容"
                        },
                        fontSize = 14.sp,
                        color = palette.text2,
                    )
                }
            }
        } else {
            items(visibleItems, key = { it.seriesId }) { drama ->
                val favored = drama.seriesId in favSet
                val rec = recentMap[drama.seriesId]
                DuanjuPosterCard(
                    drama = drama,
                    favored = favored,
                    lastEpIndex = rec?.lastEpIndex ?: drama.lastEpIndex,
                    onClick = { activeDrama = drama },
                    onToggleFav = { favs = repo.toggleFavorite(drama) },
                )
            }

            if (mode != DuanjuFeedMode.FAV && mode != DuanjuFeedMode.RECENT && hasMore) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.bg2)
                                .clickable(enabled = !loadingMore) { loadFeed(true) }
                                .padding(horizontal = 20.dp, vertical = 9.dp),
                        ) {
                            Text(
                                text = if (loadingMore) "加载中…" else "加载更多",
                                fontSize = 13.sp,
                                color = palette.text0,
                            )
                        }
                    }
                }
            }
        }
    }

    activeDrama?.let { drama ->
        DuanjuDetailDialog(
            drama = drama,
            repo = repo,
            favored = drama.seriesId in favSet,
            lastEpIndex = recentMap[drama.seriesId]?.lastEpIndex ?: drama.lastEpIndex,
            onToggleFav = { favs = repo.toggleFavorite(drama) },
            onSwitchDrama = { next -> activeDrama = next },
            onDismiss = { activeDrama = null },
            onPlayEpisode = { fullDrama, eps, idx ->
                recents = repo.recordRecent(fullDrama, idx)
                activeDrama = null
                onPlaySession(
                    DuanjuPlaySession(
                        seriesId = fullDrama.seriesId,
                        seriesTitle = fullDrama.title,
                        episodes = eps,
                        initialIndex = idx,
                    ),
                )
            },
        )
    }
}

@Composable
private fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) palette.primary else palette.bg2)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = if (selected) Color.White else palette.text1,
        )
    }
}

@Composable
private fun DuanjuPosterCard(
    drama: DuanjuDramaItem,
    favored: Boolean,
    lastEpIndex: Int?,
    onClick: () -> Unit,
    onToggleFav: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.bg2),
        ) {
            DuanjuCoverImage(
                url = drama.coverUrl,
                contentDescription = drama.title,
                modifier = Modifier.fillMaxSize(),
            )

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.5f))
                    .clickable(onClick = onToggleFav),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (favored) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = "收藏",
                    tint = if (favored) Color(0xFFFFB800) else Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.size(15.dp),
                )
            }

            if (drama.episodeCount > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("${drama.episodeCount}集", fontSize = 11.sp, color = Color.White)
                }
            }

            if (lastEpIndex != null && lastEpIndex >= 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(palette.primary)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("第${lastEpIndex + 1}集", fontSize = 11.sp, color = Color.White)
                }
            }
        }

        Text(
            text = drama.title.ifBlank { "未命名短剧" },
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text0,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 17.sp,
        )
        if (drama.category.isNotBlank() || drama.score.isNotBlank()) {
            Text(
                text = listOfNotNull(
                    drama.category.takeIf { it.isNotBlank() },
                    drama.score.takeIf { it.isNotBlank() }?.let { "${it}分" },
                ).joinToString(" "),
                fontSize = 11.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DuanjuDetailDialog(
    drama: DuanjuDramaItem,
    repo: DuanjuRepository,
    favored: Boolean,
    lastEpIndex: Int?,
    onToggleFav: () -> Unit,
    onSwitchDrama: (DuanjuDramaItem) -> Unit,
    onDismiss: () -> Unit,
    onPlayEpisode: (DuanjuDramaItem, List<DuanjuEpisodeItem>, Int) -> Unit,
) {
    val palette = AniBoxColors.palette
    var loading by remember(drama.seriesId) { mutableStateOf(true) }
    var err by remember(drama.seriesId) { mutableStateOf<String?>(null) }
    var meta by remember(drama.seriesId) { mutableStateOf(drama) }
    var episodes by remember(drama.seriesId) { mutableStateOf<List<DuanjuEpisodeItem>>(emptyList()) }
    var seasons by remember(drama.seriesId) { mutableStateOf<List<DuanjuSeasonLink>>(emptyList()) }
    var groupIdx by remember(drama.seriesId) { mutableIntStateOf(0) }

    LaunchedEffect(drama.seriesId) {
        loading = true
        err = null
        repo.fetchDetail(drama).fold(
            onSuccess = { detail ->
                meta = detail.drama
                episodes = detail.episodes
                if (lastEpIndex != null && lastEpIndex in detail.episodes.indices) {
                    groupIdx = lastEpIndex / 30
                }
                seasons = repo.fetchSeasons(detail.drama.seriesId, detail.drama.title, detail.drama.copyright)
            },
            onFailure = { e -> err = e.message ?: "加载选集失败" },
        )
        loading = false
    }

    val groups = remember(episodes) {
        episodes.chunked(30).mapIndexed { i, chunk ->
            val start = i * 30
            val firstNo = chunk.firstOrNull()?.index ?: (start + 1)
            val lastNo = chunk.lastOrNull()?.index ?: (start + chunk.size)
            Triple("$firstNo-$lastNo", start, chunk)
        }
    }
    val resumeIdx = if (lastEpIndex != null && lastEpIndex in episodes.indices) lastEpIndex else 0

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 640.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(palette.bg1)
                .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(86.dp)
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.bg2),
                    contentAlignment = Alignment.Center,
                ) {
                    DuanjuCoverImage(
                        url = meta.coverUrl,
                        contentDescription = meta.title,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = meta.title.ifBlank { "未命名短剧" },
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (favored) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            contentDescription = "收藏",
                            tint = if (favored) Color(0xFFFFB800) else palette.text1,
                            modifier = Modifier
                                .size(24.dp)
                                .clickable(onClick = onToggleFav),
                        )
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = palette.text1,
                            modifier = Modifier
                                .size(24.dp)
                                .clickable(onClick = onDismiss),
                        )
                    }

                    Text(
                        text = buildList {
                            if (episodes.isNotEmpty()) add("全 ${episodes.size} 集")
                            if (meta.score.isNotBlank()) add("${meta.score} 分")
                            if (meta.status.isNotBlank()) add(meta.status)
                            addAll(meta.tags.take(3))
                        }.joinToString("  "),
                        fontSize = 12.sp,
                        color = palette.text1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    if (meta.intro.isNotBlank()) {
                        Text(
                            text = meta.intro,
                            fontSize = 12.sp,
                            color = palette.text2,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 17.sp,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (episodes.isNotEmpty()) palette.primary else palette.bg2)
                            .clickable(enabled = !loading && episodes.isNotEmpty()) {
                                onPlayEpisode(meta, episodes, resumeIdx)
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Text(
                            text = if (resumeIdx > 0) "续播第 ${episodes[resumeIdx].index} 集" else "立即播放",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                }
            }

            if (seasons.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(seasons) { s ->
                        FilterPill(s.title, false) {
                            onSwitchDrama(
                                DuanjuDramaItem(
                                    seriesId = s.seriesId,
                                    title = s.title,
                                    coverUrl = s.coverUrl,
                                    episodeCount = s.episodeCount,
                                    copyright = s.copyright,
                                ),
                            )
                        }
                    }
                }
            }

            when {
                loading -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = palette.primary, strokeWidth = 2.dp)
                }
                err != null -> Text(err.orEmpty(), fontSize = 13.sp, color = Color(0xFFFF453A))
                episodes.isEmpty() -> Text("暂无可播放剧集", fontSize = 13.sp, color = palette.text2)
                else -> {
                    if (groups.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(groups.indices.toList()) { i ->
                                FilterPill(groups[i].first, i == groupIdx) { groupIdx = i }
                            }
                        }
                    }
                    val cur = groups.getOrNull(groupIdx) ?: groups.first()
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(5),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                    ) {
                        items(cur.third.indices.toList()) { localIdx ->
                            val ep = cur.third[localIdx]
                            val globalIdx = cur.second + localIdx
                            val selected = globalIdx == lastEpIndex
                            Box(
                                modifier = Modifier
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (selected) palette.primary else palette.bg2)
                                    .clickable { onPlayEpisode(meta, episodes, globalIdx) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = ep.index.toString(),
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) Color.White else palette.text0,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
