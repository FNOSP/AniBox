package com.anibox.tv.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnLibrary
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.home.TvMediaPosterTile
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * 单个媒体库完整大屏海报墙网格页（支持文件夹多级钻取与无线滚动分页）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvLibraryScreen(
    library: FnLibrary,
    initialFolder: FnMediaItem?,
    session: FnSession,
    onBack: () -> Unit,
    onOpenDetail: (FnMediaItem) -> Unit,
    onPlayMedia: (FnMediaItem) -> Unit,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val folderStack = remember(library.guid, initialFolder?.guid) {
        mutableStateListOf<FnMediaItem>().apply {
            if (initialFolder != null) add(initialFolder)
        }
    }
    val currentFolder = folderStack.lastOrNull()

    var items by remember { mutableStateOf<List<FnMediaItem>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var total by remember { mutableIntStateOf(0) }
    var hasMore by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(false) }
    var reloadTick by remember { mutableIntStateOf(0) }

    BackHandler {
        if (folderStack.isNotEmpty()) {
            folderStack.removeAt(folderStack.lastIndex)
        } else {
            onBack()
        }
    }

    LaunchedEffect(library.guid, currentFolder?.guid, reloadTick) {
        items = emptyList()
        page = 1
        hasMore = true
        loading = true
        runCatching {
            container.mediaRepository.fetchLibraryPage(
                session = session,
                ancestorGuid = library.guid,
                page = 1,
                pageSize = 36,
                parentGuid = currentFolder?.guid,
            )
        }.onSuccess { res ->
            items = res.items
            total = res.total
            hasMore = res.hasMore
        }
        loading = false
    }

    LaunchedEffect(page) {
        if (page <= 1 || !hasMore || loading) return@LaunchedEffect
        loading = true
        runCatching {
            container.mediaRepository.fetchLibraryPage(
                session = session,
                ancestorGuid = library.guid,
                page = page,
                pageSize = 36,
                parentGuid = currentFolder?.guid,
            )
        }.onSuccess { res ->
            val existing = items.mapTo(HashSet()) { it.guid }
            items = items + res.items.filter { existing.add(it.guid) }
            total = res.total
            hasMore = res.hasMore
        }
        loading = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 28.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                TvActionPill(
                    onClick = {
                        if (folderStack.isNotEmpty()) {
                            folderStack.removeAt(folderStack.lastIndex)
                        } else {
                            onBack()
                        }
                    },
                    horizontalPadding = 18.dp,
                    verticalPadding = 11.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.ArrowBack, "返回", tint = fg, modifier = Modifier.size(21.dp))
                    Text("返回", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                }

                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val heading = if (currentFolder != null) {
                        "${library.name} / ${currentFolder.title}"
                    } else {
                        library.name
                    }
                    Text(
                        text = heading,
                        color = palette.textPrimary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (total > 0) {
                        Text(
                            text = "共 $total 项",
                            color = palette.textSecondary,
                            fontSize = 16.sp,
                        )
                    }
                }
            }

            TvActionPill(
                onClick = { reloadTick++ },
                horizontalPadding = 20.dp,
                verticalPadding = 11.dp,
            ) { _, fg ->
                TvAnimatedIcon(Icons.Rounded.Refresh, "刷新", tint = fg, modifier = Modifier.size(21.dp))
                Text("刷新", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            }
        }

        if (loading && items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
            }
        } else if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("当前媒体库暂无可展示内容", color = palette.textSecondary, fontSize = 19.sp)
            }
        } else {
            val gridState = rememberLazyGridState()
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
                        .tvDpadEdgeScroll(gridState)
                        .tvVerticalFadingEdge(
                            gridState = gridState,
                            topFadeHeight = 26.dp,
                            bottomFadeHeight = 46.dp,
                        ),
                ) {
                    itemsIndexed(items, key = { _, it -> "grid_${it.guid}" }) { index, item ->
                        if (index >= items.size - 8 && hasMore && !loading) {
                            LaunchedEffect(items.size) { page++ }
                        }
                        TvMediaPosterTile(
                            item = item,
                            repository = container.mediaRepository,
                            session = session,
                            onClick = {
                                when (item.type) {
                                    "Directory", "Folder" -> folderStack.add(item)
                                    "LiveChannel" -> onPlayMedia(item)
                                    else -> onOpenDetail(item)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
