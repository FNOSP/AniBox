package com.anibox.mobile.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import com.anibox.mobile.ui.theme.GlasmioMotion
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.AtmosphereBackground
import com.anibox.mobile.ui.components.MediaActionSheetMode
import com.anibox.mobile.ui.components.MediaActionTarget
import com.anibox.mobile.ui.components.MediaCardActionHost
import com.anibox.mobile.ui.components.MediaItemCard
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace
import kotlinx.coroutines.launch

private data class LibraryLevelState(
    val id: Int,
    val folder: FnMediaItem?,
    val items: List<FnMediaItem> = emptyList(),
    val total: Int = 0,
    val currentPage: Int = 0,
    val hasMore: Boolean = true,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
)

/**
 * 完整媒体库浏览页（从首页进入某个具体媒体库或直接钻入个人视频文件夹）：
 * - 3 列卡片 + 自动触底加载分页（支持影视、个人视频文件夹逐层钻取、电视直播频道）
 * - 顶部直接搜索按钮（点击展开当前层实时搜索，支持片名/年份/拼音首字母缩写）
 * - 右侧悬浮 A-Z/# 字母快速索引条（点击或滑动按字母开头筛选，并自动补齐未加载分页）
 */
@Composable
fun LibraryDetailScreen(
    libraryGuid: String,
    libraryName: String,
    session: FnSession,
    repository: FnMediaRepository,
    initialFolder: FnMediaItem? = null,
    isActive: Boolean = true,
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenPlayer: (String) -> Unit = onOpenDetail,
) {
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val searchFocusRequester = remember { FocusRequester() }
    val rootKey = "${libraryGuid}:${initialFolder?.guid.orEmpty()}"

    var nextLevelId by remember(rootKey) { mutableIntStateOf(1) }
    var levels by remember(rootKey) {
        mutableStateOf(listOf(LibraryLevelState(id = 0, folder = initialFolder)))
    }
    var loadingLevelId by remember(rootKey) { mutableStateOf<Int?>(null) }
    var loadingAllLevelId by remember(rootKey) { mutableStateOf<Int?>(null) }
    var errorMsg by remember(rootKey) { mutableStateOf<String?>(null) }

    // 搜索与字母快速筛选状态
    var searchOpen by remember(rootKey) { mutableStateOf(false) }
    var searchQuery by remember(rootKey) { mutableStateOf("") }
    var selectedLetter by remember(rootKey) { mutableStateOf<String?>(null) }
    var draggingLetter by remember(rootKey) { mutableStateOf<String?>(null) }

    val currentLevel = levels.last()
    val items = currentLevel.items
    val total = currentLevel.total
    val hasMore = currentLevel.hasMore
    val isLoading = loadingLevelId == currentLevel.id
    val isLoadingAll = loadingAllLevelId == currentLevel.id
    val activeTitle = currentLevel.folder?.title?.takeIf { it.isNotBlank() } ?: libraryName
    val isFolderOrLiveView = remember(items, currentLevel.folder) {
        currentLevel.folder != null || items.any { it.type in setOf("Directory", "Folder", "Video", "LiveChannel") }
    }
    val unitLabel = if (isFolderOrLiveView) "项" else "部"

    fun popOrBack() {
        when {
            searchOpen -> {
                searchOpen = false
                searchQuery = ""
            }
            selectedLetter != null -> selectedLetter = null
            levels.size > 1 -> {
                val popped = levels.dropLast(1)
                val targetLevel = popped.last()
                levels = popped
                errorMsg = null
                scope.launch {
                    runCatching {
                        gridState.scrollToItem(targetLevel.scrollIndex, targetLevel.scrollOffset)
                    }
                }
            }
            else -> onBack()
        }
    }

    BackHandler(enabled = isActive) { popOrBack() }

    fun loadNextPage(targetLevelId: Int = currentLevel.id) {
        val lv = levels.firstOrNull { it.id == targetLevelId } ?: return
        if (loadingLevelId == targetLevelId || !lv.hasMore) return
        loadingLevelId = targetLevelId
        errorMsg = null
        val nextPage = lv.currentPage + 1
        val parentGuid = lv.folder?.guid
        scope.launch {
            runCatching {
                repository.fetchLibraryPage(
                    session = session,
                    ancestorGuid = libraryGuid,
                    page = nextPage,
                    pageSize = 48,
                    parentGuid = parentGuid,
                )
            }.onSuccess { res ->
                levels = levels.map { existing ->
                    if (existing.id != targetLevelId) {
                        existing
                    } else {
                        val merged = (existing.items + res.items).distinctBy { it.guid }
                        existing.copy(
                            items = merged,
                            total = res.total,
                            currentPage = res.page,
                            hasMore = res.hasMore && res.items.isNotEmpty(),
                        )
                    }
                }
                if (loadingLevelId == targetLevelId) loadingLevelId = null
            }.onFailure { err ->
                if (levels.lastOrNull()?.id == targetLevelId) {
                    errorMsg = err.message ?: "加载失败"
                }
                if (loadingLevelId == targetLevelId) loadingLevelId = null
            }
        }
    }

    // 搜索或按字母筛选时，自动后台补齐当前层剩余分页，确保全层 100% 可检索
    fun ensureAllLoaded() {
        val targetLevel = levels.lastOrNull() ?: return
        val targetLevelId = targetLevel.id
        if (loadingAllLevelId == targetLevelId || !targetLevel.hasMore) return
        loadingAllLevelId = targetLevelId
        val parentGuid = targetLevel.folder?.guid
        scope.launch {
            var nextPage = targetLevel.currentPage + 1
            var more = targetLevel.hasMore
            var acc = targetLevel.items
            while (more && nextPage <= 40) {
                if (levels.none { it.id == targetLevelId }) break
                val res = runCatching {
                    repository.fetchLibraryPage(
                        session = session,
                        ancestorGuid = libraryGuid,
                        page = nextPage,
                        pageSize = 60,
                        parentGuid = parentGuid,
                    )
                }.getOrNull() ?: break
                acc = (acc + res.items).distinctBy { it.guid }
                more = res.hasMore && res.items.isNotEmpty()
                levels = levels.map { existing ->
                    if (existing.id != targetLevelId) {
                        existing
                    } else {
                        existing.copy(
                            items = acc,
                            total = res.total,
                            currentPage = res.page,
                            hasMore = more,
                        )
                    }
                }
                nextPage++
            }
            if (loadingAllLevelId == targetLevelId) loadingAllLevelId = null
        }
    }

    fun openFolder(folder: FnMediaItem) {
        val newId = nextLevelId++
        val savedIndex = gridState.firstVisibleItemIndex
        val savedOffset = gridState.firstVisibleItemScrollOffset
        searchOpen = false
        searchQuery = ""
        selectedLetter = null
        errorMsg = null
        val updatedStack = levels.dropLast(1) + levels.last().copy(
            scrollIndex = savedIndex,
            scrollOffset = savedOffset,
        )
        levels = updatedStack + LibraryLevelState(id = newId, folder = folder)
        scope.launch {
            runCatching { gridState.scrollToItem(0) }
        }
    }

    var actionTarget by remember(rootKey) { mutableStateOf<MediaActionTarget?>(null) }

    LaunchedEffect(rootKey, currentLevel.id) {
        if (currentLevel.currentPage == 0) {
            loadNextPage(currentLevel.id)
        }
    }

    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            ensureAllLoaded()
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(selectedLetter) {
        if (selectedLetter != null) {
            ensureAllLoaded()
            gridState.scrollToItem(0)
        }
    }

    val availableLetters = remember(items) {
        items.mapTo(mutableSetOf()) { LibraryAlphaIndexer.initialOf(it.title) }
    }

    val displayedItems = remember(items, searchQuery, selectedLetter) {
        val q = searchQuery.trim().lowercase()
        items.filter { item ->
            val passLetter = selectedLetter == null || LibraryAlphaIndexer.initialOf(item.title) == selectedLetter
            if (!passLetter) return@filter false
            if (q.isEmpty()) return@filter true
            item.title.lowercase().contains(q) ||
                item.releaseYear.contains(q) ||
                LibraryAlphaIndexer.acronymOf(item.title).contains(q)
        }
    }

    AtmosphereBackground {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 顶部栏：返回 + 标题/展开式搜索框 + 搜索按钮
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = AniBoxSpace.lg, vertical = AniBoxSpace.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AniBoxSpace.md),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clickable { popOrBack() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = palette.text0,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    if (searchOpen) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                                .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark, strong = true)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = palette.text2,
                                modifier = Modifier.size(16.dp),
                            )
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "搜索「$activeTitle」",
                                        fontSize = 13.sp,
                                        color = palette.text3,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        fontSize = 13.5.sp,
                                        color = palette.text0,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    cursorBrush = SolidColor(palette.primary),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(searchFocusRequester),
                                )
                            }
                            if (searchQuery.isNotEmpty()) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清空",
                                    tint = palette.text2,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable { searchQuery = "" },
                                )
                            }
                        }
                    } else {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeTitle,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.text0,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val countText = when {
                                selectedLetter != null -> "字母 $selectedLetter  ${displayedItems.size} $unitLabel"
                                total > 0 -> "共 $total $unitLabel"
                                else -> ""
                            }
                            if (countText.isNotBlank()) {
                                Text(
                                    text = countText,
                                    fontSize = 12.sp,
                                    color = palette.text2,
                                )
                            }
                        }

                        // 直接搜索按钮
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(if (palette.isDark) Color.White.copy(0.12f) else Color.White.copy(0.76f))
                                .border(0.8.dp, palette.border, CircleShape)
                                .clickable { searchOpen = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = "搜索媒体库",
                                tint = palette.text0,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                if (selectedLetter != null && isLoadingAll) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = AniBoxSpace.lg, end = 44.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = palette.text1,
                            strokeWidth = 1.8.dp,
                        )
                        Text(
                            text = "正在补齐索引...",
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                    }
                }

                AnimatedContent(
                    targetState = currentLevel.id,
                    transitionSpec = { GlasmioMotion.levelTransition(forward = targetState > initialState) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    label = "folderLevelTransition",
                ) { _ ->
                if (items.isEmpty() && isLoading) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = palette.primary, strokeWidth = 2.5.dp)
                    }
                } else if (items.isEmpty() && errorMsg != null) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(text = errorMsg.orEmpty(), fontSize = 14.sp, color = palette.text1)
                    }
                } else if (displayedItems.isEmpty() && !isLoadingAll) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = when {
                                searchQuery.isNotBlank() -> "未找到匹配「$searchQuery」的内容"
                                selectedLetter != null -> "暂无以「$selectedLetter」开头的内容"
                                currentLevel.folder != null -> "该文件夹为空"
                                else -> "该媒体库暂无内容"
                            },
                            fontSize = 13.5.sp,
                            color = palette.text2,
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
                            end = 36.dp, // 为右侧无边框悬浮字母索引条留出舒适间距
                            top = AniBoxSpace.xs,
                            bottom = AniBoxSpace.xl,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(if (layout.isTablet) 16.dp else 10.dp),
                        verticalArrangement = Arrangement.spacedBy(if (layout.isTablet) 18.dp else 14.dp),
                    ) {
                        itemsIndexed(displayedItems, key = { _, item -> "${currentLevel.id}:${item.guid}" }) { idx, item ->
                            if (selectedLetter == null && searchQuery.isBlank() && idx >= items.lastIndex - 5 && hasMore && !isLoading) {
                                LaunchedEffect(currentLevel.id, idx) { loadNextPage(currentLevel.id) }
                            }
                            MediaItemCard(
                                title = item.title,
                                type = item.type,
                                imagePath = item.posterPath ?: item.backdropPath,
                                repository = repository,
                                session = session,
                                imageWidth = 460,
                                onClick = {
                                    when (item.type) {
                                        "Directory", "Folder" -> openFolder(item)
                                        "LiveChannel" -> onOpenPlayer(item.guid)
                                        else -> onOpenDetail(item.guid)
                                    }
                                },
                                onMoreClick = {
                                    actionTarget = MediaActionTarget(
                                        guid = item.guid,
                                        title = item.title,
                                        subtitle = item.badgeLabel,
                                        type = item.type,
                                        isFavorite = item.isFavorite,
                                        watched = item.watched,
                                        mode = MediaActionSheetMode.LIBRARY_CARD,
                                    )
                                },
                            )
                        }

                        item(span = { GridItemSpan(3) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = AniBoxSpace.lg),
                                contentAlignment = Alignment.Center,
                            ) {
                                when {
                                    isLoading || isLoadingAll -> CircularProgressIndicator(
                                        modifier = Modifier.size(22.dp),
                                        color = palette.primary,
                                        strokeWidth = 2.dp,
                                    )
                                    !hasMore && displayedItems.isNotEmpty() -> Text(
                                        text = if (selectedLetter != null || searchQuery.isNotBlank()) {
                                            "共找到 ${displayedItems.size} $unitLabel"
                                        } else {
                                            "已加载全部 ${items.size} $unitLabel"
                                        },
                                        fontSize = 12.sp,
                                        color = palette.text2,
                                    )
                                    else -> Spacer(modifier = Modifier.height(4.dp))
                                }
                            }
                        }
                    }
                }
                }
            }

            // 右侧无边框悬浮 A-Z/# 字母快速索引条（内建跟手波浪动画与左侧跟随气泡）
            if (items.isNotEmpty()) {
                LibraryAlphaRail(
                    selectedLetter = selectedLetter,
                    availableLetters = availableLetters,
                    onSelectLetter = { selectedLetter = it },
                    onDraggingLetterChange = { draggingLetter = it },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 2.dp, top = 46.dp, bottom = 12.dp),
                )
            }

            MediaCardActionHost(
                target = actionTarget,
                session = session,
                repository = repository,
                onDismiss = { actionTarget = null },
                onPlayContinue = { guid -> onOpenPlayer(guid) },
                onRestartPlay = { guid -> onOpenPlayer(guid) },
                onMutated = {
                    val cur = currentLevel
                    levels = levels.map {
                        if (it.id == cur.id) it.copy(items = emptyList(), currentPage = 0, hasMore = true) else it
                    }
                    scope.launch { loadNextPage(cur.id) }
                },
            )
        }
    }
}
