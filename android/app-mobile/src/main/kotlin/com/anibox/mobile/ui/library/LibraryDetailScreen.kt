package com.anibox.mobile.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace
import kotlinx.coroutines.launch

/**
 * 完整媒体库浏览页（从首页进入某个具体媒体库）：
 * - 3 列高清海报 + 自动触底加载分页
 * - 顶部直接搜索按钮（点击展开库内实时搜索，支持片名/年份/拼音首字母缩写）
 * - 右侧悬浮 A-Z/# 字母快速索引条（点击或滑动按字母开头筛选，并自动补齐未加载分页）
 */
@Composable
fun LibraryDetailScreen(
    libraryGuid: String,
    libraryName: String,
    session: FnSession,
    repository: FnMediaRepository,
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val searchFocusRequester = remember { FocusRequester() }

    var items by remember(libraryGuid) { mutableStateOf<List<FnMediaItem>>(emptyList()) }
    var total by remember(libraryGuid) { mutableIntStateOf(0) }
    var currentPage by remember(libraryGuid) { mutableIntStateOf(0) }
    var hasMore by remember(libraryGuid) { mutableStateOf(true) }
    var isLoading by remember(libraryGuid) { mutableStateOf(false) }
    var isLoadingAll by remember(libraryGuid) { mutableStateOf(false) }
    var errorMsg by remember(libraryGuid) { mutableStateOf<String?>(null) }

    // 搜索与字母快速筛选状态
    var searchOpen by remember(libraryGuid) { mutableStateOf(false) }
    var searchQuery by remember(libraryGuid) { mutableStateOf("") }
    var selectedLetter by remember(libraryGuid) { mutableStateOf<String?>(null) }
    var draggingLetter by remember(libraryGuid) { mutableStateOf<String?>(null) }

    BackHandler {
        when {
            searchOpen -> {
                searchOpen = false
                searchQuery = ""
            }
            selectedLetter != null -> selectedLetter = null
            else -> onBack()
        }
    }

    fun loadNextPage() {
        if (isLoading || !hasMore) return
        isLoading = true
        errorMsg = null
        val nextPage = currentPage + 1
        scope.launch {
            runCatching {
                repository.fetchLibraryPage(session, libraryGuid, page = nextPage, pageSize = 48)
            }.onSuccess { res ->
                items = (items + res.items).distinctBy { it.guid }
                total = res.total
                currentPage = res.page
                hasMore = res.hasMore
                isLoading = false
            }.onFailure { err ->
                errorMsg = err.message ?: "加载失败"
                isLoading = false
            }
        }
    }

    // 搜索或按字母筛选时，自动后台补齐整个媒体库剩余分页，确保全库 100% 可检索
    fun ensureAllLoaded() {
        if (isLoadingAll || !hasMore) return
        isLoadingAll = true
        scope.launch {
            var nextPage = currentPage + 1
            var more = hasMore
            var acc = items
            while (more && nextPage <= 40) {
                val res = runCatching {
                    repository.fetchLibraryPage(session, libraryGuid, page = nextPage, pageSize = 60)
                }.getOrNull() ?: break
                acc = (acc + res.items).distinctBy { it.guid }
                items = acc
                total = res.total
                currentPage = res.page
                more = res.hasMore
                hasMore = more
                nextPage++
            }
            isLoadingAll = false
        }
    }

    LaunchedEffect(libraryGuid) {
        loadNextPage()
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
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (palette.isDark) Color.White.copy(0.12f) else Color.White.copy(0.76f))
                            .border(0.8.dp, palette.border, CircleShape)
                            .clickable {
                                if (searchOpen) {
                                    searchOpen = false
                                    searchQuery = ""
                                } else {
                                    onBack()
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = palette.text0,
                            modifier = Modifier.size(19.dp),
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
                                        text = "搜索「$libraryName」片名或拼音首字母",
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
                                text = libraryName,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.text0,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val countText = when {
                                selectedLetter != null -> "字母 $selectedLetter  ${displayedItems.size} 部"
                                total > 0 -> "共 $total 部"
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

                // 当前字母筛选提示条（点击一键清除）
                if (selectedLetter != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = AniBoxSpace.lg, end = 44.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.primary)
                                .clickable { selectedLetter = null }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = "首字母 $selectedLetter  ${displayedItems.size} 部",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.primaryOn,
                            )
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清除字母筛选",
                                tint = palette.primaryOn,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        if (isLoadingAll) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                color = palette.primary,
                                strokeWidth = 1.8.dp,
                            )
                        }
                    }
                }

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
                            text = if (searchQuery.isNotBlank()) {
                                "未找到匹配「$searchQuery」的作品"
                            } else {
                                "暂无以「$selectedLetter」开头的作品"
                            },
                            fontSize = 13.5.sp,
                            color = palette.text2,
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = AniBoxSpace.lg,
                            end = 36.dp, // 为右侧悬浮字母索引条留出舒适间距
                            top = AniBoxSpace.xs,
                            bottom = AniBoxSpace.xl,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        itemsIndexed(displayedItems, key = { _, item -> item.guid }) { idx, item ->
                            if (selectedLetter == null && searchQuery.isBlank() && idx >= items.lastIndex - 5 && hasMore && !isLoading) {
                                LaunchedEffect(idx) { loadNextPage() }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenDetail(item.guid) },
                                verticalArrangement = Arrangement.spacedBy(AniBoxSpace.xs),
                            ) {
                                FnPosterImage(
                                    repository = repository,
                                    session = session,
                                    path = item.posterPath ?: item.backdropPath,
                                    width = 460,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(2f / 3f)
                                        .clip(RoundedCornerShape(AniBoxRadius.md))
                                        .border(0.6.dp, palette.border, RoundedCornerShape(AniBoxRadius.md)),
                                )
                                Text(
                                    text = item.title,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.text0,
                                    maxLines = 2,
                                    lineHeight = 16.sp,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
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
                                            "共找到 ${displayedItems.size} 部"
                                        } else {
                                            "已加载全部 ${items.size} 部"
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

            // 右侧悬浮 A-Z/# 字母快速索引条
            if (items.isNotEmpty()) {
                LibraryAlphaRail(
                    selectedLetter = selectedLetter,
                    availableLetters = availableLetters,
                    onSelectLetter = { selectedLetter = it },
                    onDraggingLetterChange = { draggingLetter = it },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 6.dp, top = 46.dp, bottom = 12.dp),
                )
            }

            // 拖动字母索引条时的中央放大字母提示气泡
            AnimatedVisibility(
                visible = draggingLetter != null,
                enter = fadeIn() + scaleIn(initialScale = 0.85f),
                exit = fadeOut() + scaleOut(targetScale = 0.85f),
                modifier = Modifier.align(Alignment.Center),
            ) {
                draggingLetter?.let { LibraryAlphaBubble(letter = it) }
            }
        }
    }
}
