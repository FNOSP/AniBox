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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvIptvChannel
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvToastBus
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
    onPlayFnLive: (FnMediaItem) -> Unit,
    onOpenDiscoverTmdb: (DiscoverMediaItem) -> Unit,
    onOpenLivePlayer: (channels: List<TvIptvChannel>, index: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val focusManager = LocalFocusManager.current
    val filterPillFocus = remember { FocusRequester() }
    val iptvState by container.iptvRepository.state.collectAsState()
    val nasPrefs by container.prefStore.nasIptvPrefs.collectAsState()
    val hasLiveSource = (nasPrefs.nasBaseUrl.isNotBlank() && nasPrefs.nasAuthCode.isNotBlank()) ||
        nasPrefs.customM3uUrl.isNotBlank()

    var query by remember { mutableStateOf("") }
    // 默认仅筛选本地媒体库已有资源；关闭后同步检索全部资源（本地媒体库 + TMDB 全球片库）
    var onlyLibraryResources by remember { mutableStateOf(true) }
    // 默认不搜索直播电视源；开启后按需同步 IPTV 频道表并纳入搜索结果
    var includeLiveChannels by remember { mutableStateOf(false) }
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

    // 仅当用户主动开启「搜索直播电视源」且尚未拉取过频道时，按需触发一次直播源同步
    LaunchedEffect(includeLiveChannels, nasPrefs.nasBaseUrl, nasPrefs.nasAuthCode, nasPrefs.customM3uUrl) {
        if (includeLiveChannels && hasLiveSource && iptvState.channels.isEmpty()) {
            container.iptvRepository.sync(nasPrefs, force = false)
        }
    }

    LaunchedEffect(query, onlyLibraryResources) {
        if (onlyLibraryResources) {
            tmdbHits = emptyList()
            searching = false
            return@LaunchedEffect
        }
        val kw = query.trim()
        if (!TvSearchMatcher.shouldQueryTmdb(kw)) {
            tmdbHits = emptyList()
            searching = false
            return@LaunchedEffect
        }
        delay(320L)
        searching = true
        val rawHits = runCatching { container.discoverClient.searchTmdb(kw) }.getOrDefault(emptyList())
        val hasCjk = kw.any { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF }
        tmdbHits = if (hasCjk) {
            rawHits.sortedByDescending { item ->
                TvSearchMatcher.scoreItem(kw, item.title, item.originalTitle, item.year)
            }
        } else {
            // 纯字母/数字输入时对 TMDB 返回结果做严格相关性过滤，彻底踢掉强行模糊凑数的乱匹配
            rawHits.mapNotNull { item ->
                val score = TvSearchMatcher.scoreItem(kw, item.title, item.originalTitle, item.year)
                if (score > 0) item to score else null
            }.sortedWith(
                compareByDescending<Pair<DiscoverMediaItem, Int>> { it.second }
                    .thenByDescending { it.first.voteAverage },
            ).map { it.first }
        }
        searching = false
    }

    // 严格分离飞牛媒体库中的影视资源与飞牛自带直播电视源（LiveChannel / IPTV），
    // 确保「搜索直播电视源」默认关闭时，不会把几百个无封面的飞牛 LiveChannel 混进影视搜索结果。
    val vodLibItems = remember(allLibItems) {
        allLibItems.filterNot { TvSearchMatcher.isFnLiveChannelType(it.type) }
    }
    val fnLiveLibItems = remember(allLibItems) {
        allLibItems.filter { TvSearchMatcher.isFnLiveChannelType(it.type) }
    }

    val indexedLibItems = remember(vodLibItems) {
        vodLibItems.map { item -> item to TvSearchMatcher.indexOf(item.title) }
    }

    val localHits = remember(query, indexedLibItems) {
        val kw = query.trim()
        if (kw.isEmpty()) {
            emptyList()
        } else {
            indexedLibItems.mapNotNull { (item, idx) ->
                val score = TvSearchMatcher.scoreTitle(kw, idx, item.releaseYear)
                if (score > 0) item to score else null
            }.sortedWith(
                compareByDescending<Pair<FnMediaItem, Int>> { it.second }
                    .thenBy { it.first.title.length },
            ).take(36).map { it.first }
        }
    }

    val libIndex = remember(vodLibItems) {
        buildMap<String, FnMediaItem> {
            vodLibItems.forEach {
                if (it.tmdbId > 0) put("tmdb:${it.tmdbId}", it)
                val n = normalizeTitleKey(it.title)
                if (n.isNotEmpty() && !containsKey("t:$n")) put("t:$n", it)
            }
        }
    }

    // 过滤掉已在本地命中列表展示过的 TMDB 条目，避免同一部片出现重复卡片；开启仅筛选已有资源时直接置空
    val filteredTmdbHits = remember(onlyLibraryResources, tmdbHits, localHits, libIndex) {
        if (onlyLibraryResources) return@remember emptyList()
        val localGuids = localHits.mapTo(HashSet(localHits.size)) { it.guid }
        val localTitleKeys = localHits.mapNotNullTo(HashSet(localHits.size)) {
            normalizeTitleKey(it.title).takeIf { k -> k.isNotEmpty() }
        }
        tmdbHits.filter { item ->
            val mapped = libIndex["tmdb:${item.tmdbId}"]
                ?: libIndex["t:${normalizeTitleKey(item.title)}"]
            if (mapped != null && mapped.guid in localGuids) return@filter false
            val normKey = normalizeTitleKey(item.title)
            if (normKey.isNotEmpty() && normKey in localTitleKeys) return@filter false
            true
        }
    }

    val indexedIptvChannels = remember(includeLiveChannels, iptvState.channels) {
        if (!includeLiveChannels) {
            emptyList()
        } else {
            iptvState.channels.map { ch ->
                Triple(
                    ch,
                    TvSearchMatcher.indexOf(ch.name),
                    ch.group.takeIf { it.isNotBlank() }?.let { TvSearchMatcher.indexOf(it) },
                )
            }
        }
    }

    val indexedFnLiveItems = remember(includeLiveChannels, fnLiveLibItems) {
        if (!includeLiveChannels) {
            emptyList()
        } else {
            fnLiveLibItems.map { item -> item to TvSearchMatcher.indexOf(item.title) }
        }
    }

    // 开启「搜索直播电视源」后融合 IPTV 订阅源与飞牛媒体库 LiveChannel（按频道名去重，优先保留功能更完整的 IPTV 源）
    val liveHits = remember(
        query,
        includeLiveChannels,
        indexedIptvChannels,
        indexedFnLiveItems,
        iptvState.favoriteIds,
    ) {
        val kw = query.trim()
        if (!includeLiveChannels || kw.isEmpty()) {
            emptyList()
        } else {
            val scoredIptv = indexedIptvChannels.mapNotNull { (ch, nameIdx, groupIdx) ->
                val score = TvSearchMatcher.scoreLiveChannelIndexed(kw, nameIdx, groupIdx)
                if (score > 0) {
                    TvSearchLiveHit.Iptv(
                        channel = ch,
                        isFavorite = ch.id in iptvState.favoriteIds,
                    ) to score
                } else {
                    null
                }
            }.sortedWith(
                compareByDescending<Pair<TvSearchLiveHit.Iptv, Int>> { it.second }
                    .thenByDescending { it.first.isFavorite }
                    .thenBy { it.first.name.length },
            )

            val seenNames = HashSet<String>(scoredIptv.size)
            val seenIds = HashSet<String>(scoredIptv.size)
            val merged = ArrayList<Pair<TvSearchLiveHit, Int>>(32)

            for ((hit, score) in scoredIptv) {
                val norm = normalizeTitleKey(hit.name).ifBlank { hit.name.trim().lowercase() }
                if (seenIds.add(hit.channel.id) && seenNames.add(norm)) {
                    merged.add(hit to score)
                }
            }

            // 补入仅存在于飞牛电视直播媒体库中的 LiveChannel（未与 IPTV 同名重复）
            val scoredFnLive = indexedFnLiveItems.mapNotNull { (item, nameIdx) ->
                val score = TvSearchMatcher.scoreTitle(kw, nameIdx)
                if (score > 0) TvSearchLiveHit.FnLive(item) to score else null
            }.sortedWith(
                compareByDescending<Pair<TvSearchLiveHit.FnLive, Int>> { it.second }
                    .thenBy { it.first.name.length },
            )

            for ((hit, score) in scoredFnLive) {
                val norm = normalizeTitleKey(hit.name).ifBlank { hit.name.trim().lowercase() }
                if (seenNames.add(norm)) {
                    merged.add(hit to (score - 5).coerceAtLeast(1))
                }
            }

            merged.sortedWith(
                compareByDescending<Pair<TvSearchLiveHit, Int>> { it.second }
                    .thenByDescending { it.first.isFavorite }
                    .thenBy { it.first.name.length },
            ).take(30).map { it.first }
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (ev.key) {
                                        Key.DirectionRight -> {
                                            runCatching { filterPillFocus.requestFocus() }
                                            true
                                        }
                                        Key.DirectionDown -> {
                                            focusManager.moveFocus(FocusDirection.Down)
                                            true
                                        }
                                        Key.DirectionUp -> {
                                            focusManager.moveFocus(FocusDirection.Up)
                                            true
                                        }
                                        else -> false
                                    }
                                },
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvActionPill(
                        onClick = {
                            if (query.isNotEmpty() && !query.endsWith(' ')) {
                                query += " "
                            }
                        },
                        horizontalPadding = 12.dp,
                        verticalPadding = if (compact) 8.dp else 10.dp,
                        modifier = Modifier.weight(1f),
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.SpaceBar, "空格", tint = fg, modifier = Modifier.size(18.dp))
                        Text("空格", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    }
                    TvActionPill(
                        onClick = { if (query.isNotEmpty()) query = query.dropLast(1) },
                        horizontalPadding = 12.dp,
                        verticalPadding = if (compact) 8.dp else 10.dp,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(contentFocusRequester),
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.AutoMirrored.Rounded.Backspace, "退格", tint = fg, modifier = Modifier.size(18.dp))
                        Text("退格", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    }
                    TvActionPill(
                        onClick = { query = "" },
                        horizontalPadding = 12.dp,
                        verticalPadding = if (compact) 8.dp else 10.dp,
                        modifier = Modifier
                            .weight(1f)
                            .focusProperties { right = filterPillFocus },
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Clear, "清空", tint = fg, modifier = Modifier.size(18.dp))
                        Text("清空", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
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

            // 右侧：顶部筛选控制栏（仅筛选已有资源 + 搜索直播电视源）+ 搜索结果网格
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(top = TvMetrics.TopBarClearance + 4.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
            ) {
                val mediaHitCount = localHits.size + filteredTmdbHits.size
                val totalHits = liveHits.size + mediaHitCount
                val isLoadingAny = searching || (includeLiveChannels && iptvState.loading && iptvState.channels.isEmpty())

                TvSearchFilterBar(
                    onlyLibraryResources = onlyLibraryResources,
                    includeLiveChannels = includeLiveChannels,
                    compact = compact,
                    totalHits = totalHits,
                    showTotalHits = query.isNotBlank() && !isLoadingAny,
                    firstFilterFocus = filterPillFocus,
                    onToggleOnlyLibrary = {
                        onlyLibraryResources = !onlyLibraryResources
                        TvToastBus.show(
                            if (onlyLibraryResources) "已开启仅筛选已有资源" else "已切换为搜索全部资源",
                        )
                    },
                    onToggleIncludeLive = {
                        includeLiveChannels = !includeLiveChannels
                        TvToastBus.show(
                            when {
                                !includeLiveChannels -> "已关闭搜索直播电视源"
                                !hasLiveSource && fnLiveLibItems.isEmpty() -> "已开启搜索直播电视源（暂未配置直播源）"
                                else -> "已开启搜索直播电视源"
                            },
                        )
                    },
                )

                if (query.isBlank()) {
                    val idleHint = when {
                        onlyLibraryResources && includeLiveChannels -> "输入关键词筛选已有资源与直播频道"
                        onlyLibraryResources -> "输入拼音首字母或英文片名筛选已有资源"
                        includeLiveChannels -> "输入关键词搜索全部影视与直播频道"
                        else -> "输入拼音首字母或英文片名搜索全部资源"
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = idleHint,
                            color = palette.textSecondary,
                            fontSize = 19.sp,
                        )
                    }
                } else if (isLoadingAny && totalHits == 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                    }
                } else if (totalHits == 0) {
                    val emptyHint = when {
                        onlyLibraryResources && includeLiveChannels -> "已有资源与直播频道中未找到 \"$query\""
                        onlyLibraryResources -> "已有资源中未找到 \"$query\""
                        includeLiveChannels -> "未找到与 \"$query\" 相关的影片或直播频道"
                        else -> "未找到与 \"$query\" 相关的影片"
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = emptyHint,
                            color = palette.textSecondary,
                            fontSize = 19.sp,
                        )
                    }
                } else {
                    val resultGridState = rememberLazyGridState()
                    // 每次切换筛选开关或变更关键词时立即回顶，确保顶部「直播电视」等最新分区第一时间可见
                    LaunchedEffect(query, onlyLibraryResources, includeLiveChannels) {
                        resultGridState.scrollToItem(0)
                    }
                    val resultBringSpec = rememberTvVerticalBringIntoViewSpec(
                        topMargin = 36.dp,
                        bottomMargin = 96.dp,
                    )
                    CompositionLocalProvider(LocalBringIntoViewSpec provides resultBringSpec) {
                        LazyVerticalGrid(
                            state = resultGridState,
                            columns = GridCells.Adaptive(minSize = 188.dp),
                            contentPadding = PaddingValues(
                                top = 8.dp,
                                bottom = 88.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .tvDpadEdgeScroll(resultGridState)
                                .tvVerticalFadingEdge(
                                    gridState = resultGridState,
                                    topFadeHeight = 26.dp,
                                    bottomFadeHeight = 52.dp,
                                ),
                        ) {
                            if (liveHits.isNotEmpty()) {
                                item(
                                    key = "search_header_live",
                                    span = { GridItemSpan(maxLineSpan) },
                                ) {
                                    Text(
                                        text = "直播电视（${liveHits.size}）",
                                        color = palette.textSecondary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                // 直播频道横卡按双列宽排（每张宽约 345dp），完整展示台名、分组与线路数不截断
                                val liveRows = liveHits.chunked(2)
                                itemsIndexed(
                                    items = liveRows,
                                    key = { rowIdx, row -> "live_row_${rowIdx}_${row.first().stableId}" },
                                    span = { _, _ -> GridItemSpan(maxLineSpan) },
                                ) { _, rowHits ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                                    ) {
                                        rowHits.forEach { hit ->
                                            TvSearchLiveChannelTile(
                                                hit = hit,
                                                repository = container.mediaRepository,
                                                session = session,
                                                onClick = {
                                                    when (hit) {
                                                        is TvSearchLiveHit.Iptv -> {
                                                            val fullPool = iptvState.channels.ifEmpty { listOf(hit.channel) }
                                                            val targetIdx = fullPool.indexOfFirst { it.id == hit.channel.id }
                                                                .coerceAtLeast(0)
                                                            onOpenLivePlayer(fullPool, targetIdx)
                                                        }
                                                        is TvSearchLiveHit.FnLive -> onPlayFnLive(hit.item)
                                                    }
                                                },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                        if (rowHits.size == 1) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }

                            if (mediaHitCount > 0 && liveHits.isNotEmpty()) {
                                item(
                                    key = "search_header_media",
                                    span = { GridItemSpan(maxLineSpan) },
                                ) {
                                    Text(
                                        text = "影视资源（$mediaHitCount）",
                                        color = palette.textSecondary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(top = 8.dp),
                                    )
                                }
                            }

                            items(localHits, key = { "loc_${it.guid}" }) { item ->
                                TvMediaPosterTile(
                                    item = item,
                                    repository = container.mediaRepository,
                                    session = session,
                                    onClick = { onOpenFnItem(item) },
                                )
                            }
                            items(filteredTmdbHits, key = { "tmdb_${it.mediaType}_${it.tmdbId}" }) { item ->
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
