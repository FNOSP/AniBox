package com.anibox.mobile.ui.novel

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.launch

/**
 * 1:1 复刻 Wenku8_Flutter `ShelfPage`（对应 AniBox 小说模式第 2 个 Tab 书架页）：
 * - 零假数据：未收藏且未导入本地书时直接展示纯净空态
 * - 顶栏：导入本地 TXT/EPUB + 书源管理 + 搜索书架
 * - 有书时展示 3D 立体波浪书架 + 图书列表/宫格双区
 */
@Composable
fun NovelShelfScreen(
    onOpenDiscover: () -> Unit,
    onOpenBook: (ArchiveNovel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val colors = rememberArchiveColors()
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        NovelLibraryStore.ensureLoaded(context)
        NovelSourceEngine.ensureLoaded(context)
    }
    val archiveState by NovelLibraryStore.state.collectAsState()

    var showSearch by remember { mutableStateOf(false) }
    var searchBarCollapsed by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val searchNestedScroll = rememberNovelSearchNestedScroll(
        collapsed = searchBarCollapsed,
        onCollapsedChange = { collapsed ->
            if (showSearch) {
                searchBarCollapsed = collapsed
            }
        },
    )
    var showSortDialog by remember { mutableStateOf(false) }
    var showFilterDialog by remember { mutableStateOf(false) }
    var showViewDialog by remember { mutableStateOf(false) }
    var showSourceDialog by remember { mutableStateOf(false) }
    var noticeText by remember { mutableStateOf<String?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                LocalNovelImporter.importDocument(context, uri)
                    .onSuccess { book ->
                        AniBoxHaptics.trigger(context, HapticEvent.TOGGLE, view)
                        noticeText = "已导入本地书：${book.title}（${book.chapterCount} 章）"
                    }
                    .onFailure { err ->
                        noticeText = err.message ?: "导入失败"
                    }
            }
        }
    }

    val allSavedBooks = archiveState.savedBooks
    val filteredBooks = remember(allSavedBooks, archiveState.shelfSort, archiveState.shelfFilter, searchQuery) {
        val term = searchQuery.trim().lowercase()
        val matched = allSavedBooks.filter { book ->
            val matchQuery = term.isEmpty() ||
                "${book.id} ${book.title} ${book.author}".lowercase().contains(term)
            val matchFilter = when (archiveState.shelfFilter) {
                ShelfReadingFilter.ALL -> true
                ShelfReadingFilter.UNREAD -> book.progressFraction <= 0f
                ShelfReadingFilter.READING -> book.progressFraction > 0f && book.progressFraction < 1f
                ShelfReadingFilter.FINISHED -> book.progressFraction >= 1f
            }
            matchQuery && matchFilter
        }
        when (archiveState.shelfSort) {
            ShelfSort.RECENT_READ -> matched.sortedByDescending { it.lastReadAt }
            ShelfSort.RECENT_ADDED -> matched.sortedByDescending { it.addedAt }
            ShelfSort.TITLE -> matched.sortedBy { it.title }
        }
    }

    val viewMode = archiveState.shelfViewMode
    val activeFilterCount = if (archiveState.shelfFilter == ShelfReadingFilter.ALL) 0 else 1
    val searchBarVisible = showSearch && !searchBarCollapsed
    val listTopPadding by animateDpAsState(
        targetValue = if (searchBarVisible) 114.dp else 62.dp,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 380f),
        label = "novel_shelf_top_pad",
    )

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
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = listTopPadding, bottom = 124.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (allSavedBooks.isEmpty()) {
                // 书架无书时严格展示纯净空态（无任何假数据）
                item(key = "shelf_empty_clean") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 96.dp, bottom = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoStories,
                            contentDescription = null,
                            tint = colors.muted,
                            modifier = Modifier.size(38.dp),
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        Text(
                            text = "书架还空着",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.ink,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "在发现页收藏喜欢的书，或导入本地 TXT / EPUB",
                            fontSize = 12.5.sp,
                            color = colors.muted,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(22.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(colors.accent)
                                    .clickable {
                                        AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                        onOpenDiscover()
                                    }
                                    .padding(horizontal = 18.dp, vertical = 10.dp),
                            ) {
                                Text("去发现页", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(colors.glassBg)
                                    .border(0.8.dp, colors.outline, RoundedCornerShape(999.dp))
                                    .clickable {
                                        AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                        importLauncher.launch(arrayOf("text/plain", "application/epub+zip", "*/*"))
                                    }
                                    .padding(horizontal = 18.dp, vertical = 10.dp),
                            ) {
                                Text("导入本地书", fontSize = 13.sp, color = colors.ink)
                            }
                        }
                    }
                }
            } else {
                // 上区：立体书架
                if (viewMode.hasShelf && filteredBooks.isNotEmpty()) {
                    item(key = "shelf_upper_toolbar") {
                        ArchiveRegionToolbar(
                            title = "立体书架",
                            category = archiveState.shelfSort.label,
                            count = filteredBooks.size,
                            activeFilters = activeFilterCount,
                            onCategory = { showSortDialog = true },
                            onFilter = { showFilterDialog = true },
                            onView = { showViewDialog = true },
                        )
                    }
                    item(key = "shelf_wave_carousel") {
                        ArchiveWaveShelf(
                            books = filteredBooks,
                            repeatFill = filteredBooks.size >= 3,
                            onOpenBook = onOpenBook,
                        )
                    }
                }

                // 下区：图书列表 / 图书宫格
                item(key = "shelf_lower_toolbar") {
                    ArchiveRegionToolbar(
                        title = if (viewMode.isGrid) "图书宫格" else "图书列表",
                        category = archiveState.shelfSort.label,
                        count = filteredBooks.size,
                        activeFilters = activeFilterCount,
                        onCategory = { showSortDialog = true },
                        onFilter = { showFilterDialog = true },
                        onView = { showViewDialog = true },
                    )
                }

                if (filteredBooks.isEmpty()) {
                    item(key = "shelf_filter_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("没有符合条件的书", fontSize = 13.sp, color = colors.muted)
                        }
                    }
                } else if (viewMode.isGrid) {
                    val rows = filteredBooks.chunked(3)
                    items(rows, key = { row -> row.joinToString("-") { it.id.toString() } }) { rowBooks ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            rowBooks.forEach { book ->
                                val progText = when {
                                    book.progressFraction >= 1f -> "已读完"
                                    book.progressFraction > 0f -> "已读 ${(book.progressFraction * 100).toInt()}%"
                                    else -> null
                                }
                                ArchiveBookGridTile(
                                    book = book,
                                    progressText = progText,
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
                } else {
                    items(filteredBooks, key = { it.id }) { book ->
                        val progText = book.currentChapterTitle.takeIf { it.isNotBlank() }
                        ArchiveNovelRow(
                            book = book,
                            saved = true,
                            showBookmarkAction = false,
                            progressText = progText,
                            onClick = {
                                AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                onOpenBook(book)
                            },
                        )
                    }
                }
            }

            if (!noticeText.isNullOrBlank()) {
                item(key = "shelf_notice") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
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

        // 极简悬浮渐隐顶栏 + 滚动自动收缩液态玻璃搜索框（与书城页光学对齐）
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
                    text = "书架",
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
                        contentDescription = "书源管理",
                        tint = colors.ink,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .glasmioPressScale(0.92f)
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = colors.isDark, strong = true)
                        .clickable {
                            AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                            importLauncher.launch(arrayOf("text/plain", "application/epub+zip", "*/*"))
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "导入本地 TXT / EPUB",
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
                        contentDescription = "搜索书架",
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
                placeholder = "在书架中查找书名、作者或 ID",
                onQueryChange = { searchQuery = it },
                onTriggerSearch = {},
                onClearSearch = { searchQuery = "" },
                showSubmitButton = false,
            )
        }
    }

    if (showSortDialog) {
        ArchiveOptionDialog(
            title = "书架排序",
            code = "SHELF / SORT",
            options = ShelfSort.entries.map { it to it.label },
            selected = archiveState.shelfSort,
            onSelect = { sort ->
                NovelLibraryStore.update(context) { it.copy(shelfSort = sort) }
                AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
            },
            onDismiss = { showSortDialog = false },
        )
    }

    if (showFilterDialog) {
        ArchiveOptionDialog(
            title = "阅读进度筛选",
            code = "SHELF / FILTER",
            options = ShelfReadingFilter.entries.map { it to it.label },
            selected = archiveState.shelfFilter,
            onSelect = { filter ->
                NovelLibraryStore.update(context) { it.copy(shelfFilter = filter) }
                AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
            },
            onDismiss = { showFilterDialog = false },
        )
    }

    if (showViewDialog) {
        ArchiveOptionDialog(
            title = "书架视图",
            code = "SHELF / VIEW",
            options = BookCollectionViewMode.entries.map { it to it.label },
            selected = archiveState.shelfViewMode,
            onSelect = { mode ->
                NovelLibraryStore.update(context) { it.copy(shelfViewMode = mode) }
                AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
            },
            onDismiss = { showViewDialog = false },
        )
    }

    if (showSourceDialog) {
        NovelSourceManagerDialog(
            onSourceChanged = {},
            onDismiss = { showSourceDialog = false },
        )
    }
}
