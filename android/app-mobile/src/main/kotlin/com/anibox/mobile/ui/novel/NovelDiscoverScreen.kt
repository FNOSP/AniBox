package com.anibox.mobile.ui.novel

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.delay

/**
 * 全品类小说书城首页（发现页，小说模式第 1 个 Tab）：
 * - 支持全网多书源快速切换（速读谷 / 得奇小说网 / 酷我小说 / 轻小说文库 / 导入的 Legado 书源）
 * - 支持频道分类胶囊切换（总排行榜 / 最近更新 / 完本排行 / 玄幻 / 仙侠 / 都市 / 科幻 / 言情 / 轻小说等）
 * - 多分区书城结构：3D 实体波浪书架 + 热门排行榜横滑卡 + 精选推荐宫格 + 全部好书列表 + 全网搜书
 */
@Composable
fun NovelDiscoverScreen(
    onOpenBook: (ArchiveNovel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val colors = rememberArchiveColors()

    LaunchedEffect(Unit) {
        NovelLibraryStore.ensureLoaded(context)
        NovelSourceEngine.ensureLoaded(context)
    }

    val archiveState by NovelLibraryStore.state.collectAsState()
    val sourceState by NovelSourceEngine.state.collectAsState()
    val activeSource = sourceState.activeSource

    val categories = remember(activeSource.id, activeSource.rawRuleJson) {
        NovelSourceEngine.exploreCategoriesFor(activeSource)
    }
    var selectedCategoryIdx by remember(activeSource.id) { mutableIntStateOf(0) }
    val activeCategory = categories.getOrNull(selectedCategoryIdx) ?: categories.firstOrNull()

    var remoteBooks by remember { mutableStateOf<List<ArchiveNovel>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    var showSearch by remember { mutableStateOf(false) }
    var searchBarCollapsed by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchSubmitNonce by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<ArchiveNovel>>(emptyList()) }

    val searchNestedScroll = rememberNovelSearchNestedScroll(
        collapsed = searchBarCollapsed,
        onCollapsedChange = { collapsed ->
            if (showSearch) {
                searchBarCollapsed = collapsed
            }
        },
    )

    var showViewDialog by remember { mutableStateOf(false) }
    var showSourceDialog by remember { mutableStateOf(false) }
    var noticeText by remember { mutableStateOf<String?>(null) }

    // 实时拉取当前书源 + 当前频道真实书目
    LaunchedEffect(activeSource.id, activeCategory?.url, reloadNonce) {
        loading = true
        errorMsg = null
        NovelSourceEngine.fetchCategoryBooks(
            source = activeSource,
            category = activeCategory,
            page = 1,
            forceRefresh = reloadNonce > 0,
        ).onSuccess { list ->
            remoteBooks = list
        }.onFailure { err ->
            errorMsg = err.message ?: "书目拉取失败，请检查网络或切换书源"
            remoteBooks = emptyList()
        }
        loading = false
    }

    // 防抖全网搜书（支持任意书名/作者/文库 ID；点击搜索按钮或回车立即触发）
    LaunchedEffect(searchQuery, activeSource.id, searchSubmitNonce) {
        val term = searchQuery.trim()
        if (term.isEmpty()) {
            searching = false
            searchResults = emptyList()
            return@LaunchedEffect
        }
        searching = true
        if (searchSubmitNonce == 0) {
            delay(420)
        }
        NovelSourceEngine.searchAll(activeSource, term)
            .onSuccess { searchResults = it }
            .onFailure { searchResults = emptyList() }
        searching = false
    }

    val isSearchingMode = showSearch && searchQuery.trim().isNotEmpty()
    val searchBarVisible = showSearch && !searchBarCollapsed
    val listTopPadding by animateDpAsState(
        targetValue = if (searchBarVisible) 114.dp else 62.dp,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 380f),
        label = "novel_discover_top_pad",
    )
    val viewMode = archiveState.discoveryViewMode

    // 多分区切片：
    // - 3D 立体波浪书架：前 10 本精选
    // - 热门排行榜横滑卡：前 12 本按每 3 本一列排成热榜卡片
    // - 精选推荐宫格：中段 6~9 本高清封面宫格
    // - 全部好书列表：完整书目浏览与一键收藏
    val shelfBooks = remember(remoteBooks) { remoteBooks.take(10) }
    val rankingColumns = remember(remoteBooks) { remoteBooks.take(12).chunked(3) }
    val recommendedBooks = remember(remoteBooks) {
        if (remoteBooks.size > 6) remoteBooks.drop(3).take(9) else remoteBooks
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(searchNestedScroll),
    ) {
        ArchiveBackdrop(modifier = Modifier.align(Alignment.TopCenter))

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(top = listTopPadding, bottom = 124.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 书源切换（Apple 极简纯文字底划线导航）+ 频道轻盈小胶囊
            item(key = "discover_source_and_category") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        items(sourceState.sources.filter { it.enabled }, key = { it.id }) { src ->
                            val selected = src.id == activeSource.id
                            val shortName = remember(src.name) {
                                src.name
                                    .replace(Regex("（[^）]*）"), "")
                                    .replace(Regex("\\([^)]*\\)"), "")
                                    .trim()
                                    .ifEmpty { src.name }
                            }
                            val labelColor by animateColorAsState(
                                targetValue = if (selected) colors.ink else colors.muted.copy(alpha = 0.68f),
                                animationSpec = tween(150),
                                label = "source_tab_color",
                            )
                            val barWidth by animateDpAsState(
                                targetValue = if (selected) 18.dp else 0.dp,
                                animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
                                label = "source_tab_bar",
                            )
                            Column(
                                modifier = Modifier
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) {
                                        AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                        NovelSourceEngine.selectActiveSource(context, src.id)
                                    }
                                    .padding(vertical = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = shortName,
                                    fontSize = 14.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = labelColor,
                                    maxLines = 1,
                                )
                                Spacer(modifier = Modifier.height(5.dp))
                                Box(
                                    modifier = Modifier
                                        .width(barWidth)
                                        .height(2.5.dp)
                                        .clip(CircleShape)
                                        .background(colors.ink),
                                )
                            }
                        }
                    }

                    if (!isSearchingMode && categories.isNotEmpty()) {
                        val activeChipBg = if (colors.isDark) Color(0xFFF2F2F2) else Color(0xFF1C1D1B)
                        val activeChipFg = if (colors.isDark) Color(0xFF141413) else Color.White
                        val idleChipBg = if (colors.isDark) {
                            Color.White.copy(alpha = 0.08f)
                        } else {
                            Color.Black.copy(alpha = 0.05f)
                        }
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(categories, key = { idx, c -> "${activeSource.id}_${idx}_${c.title}" }) { idx, cat ->
                                val selected = idx == selectedCategoryIdx
                                val chipBg by animateColorAsState(
                                    targetValue = if (selected) activeChipBg else idleChipBg,
                                    animationSpec = tween(150),
                                    label = "cat_chip_bg",
                                )
                                val chipFg by animateColorAsState(
                                    targetValue = if (selected) activeChipFg else colors.muted,
                                    animationSpec = tween(150),
                                    label = "cat_chip_fg",
                                )
                                Box(
                                    modifier = Modifier
                                        .glasmioPressScale(0.95f)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(chipBg)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) {
                                            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                            selectedCategoryIdx = idx
                                        }
                                        .padding(horizontal = 13.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = cat.title,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = chipFg,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 搜索结果态
            if (isSearchingMode) {
                if (searching) {
                    item(key = "discover_searching") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 56.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent,
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("正在全网搜索「${searchQuery.trim()}」", fontSize = 13.sp, color = colors.muted)
                        }
                    }
                } else if (searchResults.isEmpty()) {
                    item(key = "discover_search_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 64.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("未找到相关小说，可尝试切换其他书源", fontSize = 13.sp, color = colors.muted)
                        }
                    }
                } else {
                    item(key = "discover_search_header") {
                        Box(modifier = Modifier.padding(horizontal = 24.dp)) {
                            ArchiveSection(
                                title = "搜索结果  ${searchResults.size} 本",
                                code = "SEARCH / GLOBAL",
                            )
                        }
                    }
                    items(searchResults, key = { "sr_${it.sourceId}_${it.id}_${it.bookUrl}" }) { book ->
                        val saved = book.id in archiveState.savedIds
                        Box(modifier = Modifier.padding(horizontal = 24.dp)) {
                            ArchiveNovelRow(
                                book = book,
                                saved = saved,
                                showBookmarkAction = true,
                                onToggleSave = {
                                    AniBoxHaptics.trigger(context, HapticEvent.TOGGLE, view)
                                    val added = NovelLibraryStore.toggleSaved(context, book)
                                    noticeText = if (added) "已加入书架：${book.title}" else "已移出书架：${book.title}"
                                },
                                onClick = {
                                    AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                    onOpenBook(book)
                                },
                            )
                        }
                    }
                }
            } else if (loading) {
                item(key = "discover_loading") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 84.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = colors.accent,
                        )
                        Text(
                            text = "正在加载 ${activeSource.name} ${activeCategory?.title.orEmpty()}",
                            fontSize = 13.sp,
                            color = colors.muted,
                        )
                    }
                }
            } else if (errorMsg != null) {
                item(key = "discover_error") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 68.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(errorMsg.orEmpty(), fontSize = 13.5.sp, color = colors.muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(colors.glassBg)
                                    .border(0.8.dp, colors.outline, RoundedCornerShape(999.dp))
                                    .clickable { reloadNonce++ }
                                    .padding(horizontal = 16.dp, vertical = 9.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = colors.ink, modifier = Modifier.size(15.dp))
                                    Text("重新加载", fontSize = 13.sp, color = colors.ink)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(colors.glassBg)
                                    .border(0.8.dp, colors.outline, RoundedCornerShape(999.dp))
                                    .clickable { showSourceDialog = true }
                                    .padding(horizontal = 16.dp, vertical = 9.dp),
                            ) {
                                Text("书源管理", fontSize = 13.sp, color = colors.accent)
                            }
                        }
                    }
                }
            } else if (remoteBooks.isEmpty()) {
                item(key = "discover_empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 84.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("当前频道暂无书目，可切换其他分类或书源", fontSize = 13.sp, color = colors.muted)
                    }
                }
            } else {
                // ① 顶部 3D 实体立体波浪书架（焦点精选）
                if (viewMode.hasShelf && shelfBooks.isNotEmpty()) {
                    item(key = "discover_wave_shelf") {
                        Box(modifier = Modifier.padding(horizontal = 24.dp)) {
                            ArchiveWaveShelf(
                                books = shelfBooks,
                                repeatFill = shelfBooks.size >= 3,
                                onOpenBook = onOpenBook,
                            )
                        }
                    }
                }

                // ② 热门排行榜横向卡片区（每列 3 本，带醒目排名号 01/02/03）
                if (rankingColumns.isNotEmpty()) {
                    item(key = "discover_ranking_header") {
                        Box(modifier = Modifier.padding(horizontal = 24.dp)) {
                            ArchiveSection(
                                title = "${activeCategory?.title ?: "热门"}榜单",
                                code = "RANKING / TOP ${remoteBooks.size.coerceAtMost(12)}",
                            )
                        }
                    }
                    item(key = "discover_ranking_cards") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            itemsIndexed(rankingColumns, key = { colIdx, _ -> "rank_col_$colIdx" }) { colIdx, colBooks ->
                                Column(
                                    modifier = Modifier
                                        .width(268.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(colors.glassBg)
                                        .border(0.7.dp, colors.outline, RoundedCornerShape(12.dp))
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    colBooks.forEachIndexed { rowIdx, book ->
                                        val rank = colIdx * 3 + rowIdx + 1
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .glasmioPressScale(0.98f)
                                                .clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null,
                                                ) {
                                                    AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                                    onOpenBook(book)
                                                },
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Text(
                                                text = rank.toString().padStart(2, '0'),
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (rank <= 3) colors.accent else colors.muted,
                                                modifier = Modifier.width(24.dp),
                                            )
                                            ArchiveBookCover(
                                                book = book,
                                                modifier = Modifier
                                                    .width(42.dp)
                                                    .height(58.dp),
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = book.title,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.ink,
                                                )
                                                Spacer(modifier = Modifier.height(3.dp))
                                                Text(
                                                    text = listOfNotNull(
                                                        book.author.takeIf { it.isNotBlank() },
                                                        book.genre.takeIf { it.isNotBlank() },
                                                    ).joinToString("  "),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    fontSize = 11.5.sp,
                                                    color = colors.muted,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // ③ 编辑精选推荐宫格（3 列高清封面墙）
                if (recommendedBooks.isNotEmpty()) {
                    item(key = "discover_recommend_header") {
                        Box(modifier = Modifier.padding(horizontal = 24.dp)) {
                            ArchiveSection(
                                title = "精选推荐",
                                code = "ARCHIVE / FEATURED",
                            )
                        }
                    }
                    val recRows = recommendedBooks.chunked(3)
                    itemsIndexed(recRows, key = { idx, _ -> "rec_row_$idx" }) { _, rowBooks ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            rowBooks.forEach { book ->
                                ArchiveBookGridTile(
                                    book = book,
                                    onClick = {
                                        AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                        onOpenBook(book)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat((3 - rowBooks.size).coerceAtLeast(0)) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                // ④ 全部好书列表（支持一键加入书架）
                item(key = "discover_all_header") {
                    Box(modifier = Modifier.padding(horizontal = 24.dp)) {
                        ArchiveSection(
                            title = "全部好书  ${remoteBooks.size} 本",
                            code = "ARCHIVE / INDEX",
                        )
                    }
                }
                items(remoteBooks, key = { "all_${it.sourceId}_${it.id}_${it.bookUrl}" }) { book ->
                    val saved = book.id in archiveState.savedIds
                    Box(modifier = Modifier.padding(horizontal = 24.dp)) {
                        ArchiveNovelRow(
                            book = book,
                            saved = saved,
                            showBookmarkAction = true,
                            onToggleSave = {
                                AniBoxHaptics.trigger(context, HapticEvent.TOGGLE, view)
                                val added = NovelLibraryStore.toggleSaved(context, book)
                                noticeText = if (added) "已加入书架：${book.title}" else "已移出书架：${book.title}"
                            },
                            onClick = {
                                AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                onOpenBook(book)
                            },
                        )
                    }
                }
            }

            if (!noticeText.isNullOrBlank()) {
                item(key = "discover_notice") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                            .clip(RoundedCornerShape(ArchiveDesign.panelRadius))
                            .background(colors.glassBg)
                            .border(0.7.dp, colors.outline, RoundedCornerShape(ArchiveDesign.panelRadius))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = noticeText.orEmpty(),
                            fontSize = 12.sp,
                            color = colors.muted,
                        )
                    }
                }
            }
        }

        // 极简悬浮渐隐顶栏 + 滚动自动收缩液态玻璃搜索框（对齐影视发现页视觉层级）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .zIndex(10f)
                .background(
                    Brush.verticalGradient(
                        0f to colors.pageStart.copy(alpha = 0.94f),
                        0.76f to colors.pageStart.copy(alpha = 0.80f),
                        1f to colors.pageStart.copy(alpha = 0f),
                    ),
                )
                .statusBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "书城",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.ink,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .glasmioPressScale(0.92f)
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = colors.isDark, strong = true)
                        .clickable {
                            AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                            showSourceDialog = true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = "书源管理与导入",
                        tint = colors.ink,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .glasmioPressScale(0.92f)
                        .clip(CircleShape)
                        .then(
                            if (searchBarVisible) {
                                Modifier.background(if (colors.isDark) Color(0xFFF2F2F2) else Color(0xFF1C1D1B))
                            } else {
                                Modifier.liquidGlassSurface(cornerRadius = 999.dp, isDark = colors.isDark, strong = true)
                            },
                        )
                        .clickable {
                            AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                            if (!searchBarVisible) {
                                showSearch = true
                                searchBarCollapsed = false
                            } else {
                                showSearch = false
                                searchBarCollapsed = false
                                searchQuery = ""
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "全网搜书",
                        tint = if (searchBarVisible) {
                            if (colors.isDark) Color(0xFF141413) else Color.White
                        } else {
                            colors.ink
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            NovelCollapsibleSearchBar(
                visible = searchBarVisible,
                query = searchQuery,
                placeholder = "全网搜书：输入书名、作者或文库 ID",
                onQueryChange = { q ->
                    searchSubmitNonce = 0
                    searchQuery = q
                },
                onTriggerSearch = {
                    if (searchQuery.trim().isNotEmpty()) {
                        searchSubmitNonce++
                    }
                },
                onClearSearch = {
                    searchSubmitNonce = 0
                    searchQuery = ""
                },
            )
        }
    }

    if (showViewDialog) {
        ArchiveOptionDialog(
            title = "书城视图",
            code = "DISCOVER / VIEW",
            options = BookCollectionViewMode.entries.map { it to it.label },
            selected = archiveState.discoveryViewMode,
            onSelect = { mode ->
                NovelLibraryStore.update(context) { it.copy(discoveryViewMode = mode) }
                AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
            },
            onDismiss = { showViewDialog = false },
        )
    }

    if (showSourceDialog) {
        NovelSourceManagerDialog(
            onSourceChanged = { reloadNonce++ },
            onDismiss = { showSourceDialog = false },
        )
    }
}
