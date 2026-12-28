package com.anibox.tv.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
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
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * TV 端首页（结构对齐桌面端：全宽沉浸电影 Hero + 继续观看 + 媒体库快捷入口 + 各库海报墙）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvHomeScreen(
    session: FnSession?,
    refreshSignal: Int,
    contentFocusRequester: FocusRequester,
    onOpenLogin: () -> Unit,
    onJumpDiscover: () -> Unit,
    onJumpIptv: () -> Unit,
    onPlayMedia: (FnMediaItem) -> Unit,
    onOpenDetail: (FnMediaItem) -> Unit,
    onOpenLibrary: (FnLibrary, FnMediaItem?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val nasIptvPrefs by container.prefStore.nasIptvPrefs.collectAsState()
    var snapshot by remember(session?.accountCacheKey) { mutableStateOf(container.homeRepository.peek(session)) }
    var loading by remember(session?.accountCacheKey) { mutableStateOf(session != null && snapshot == null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(session?.server, session?.token, refreshSignal, retryTick) {
        if (session == null) {
            container.homeRepository.clear()
            snapshot = null
            loading = false
            errorMsg = null
            return@LaunchedEffect
        }
        loading = snapshot == null
        errorMsg = null
        container.homeRepository.loadBase(session)
            .onFailure { err ->
                loading = false
                errorMsg = err.message.orEmpty().ifBlank { "无法连接飞牛服务器" }
            }
            .onSuccess { base ->
                snapshot = base
                loading = false
                val enriched = container.homeRepository.enrichHeroes(base)
                if (enriched != null) {
                    snapshot = enriched
                }
            }
    }

    if (session == null) {
        TvHomeGuestStage(
            primaryFocusRequester = contentFocusRequester,
            onOpenLogin = onOpenLogin,
            onJumpDiscover = onJumpDiscover,
            onJumpIptv = onJumpIptv,
            modifier = modifier,
        )
        return
    }

    if (loading && snapshot == null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
        }
        return
    }

    if (snapshot == null && errorMsg != null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = errorMsg.orEmpty(),
                    color = palette.textSecondary,
                    fontSize = 16.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvActionPill(
                        onClick = { retryTick++ },
                        primary = true,
                        modifier = Modifier.focusRequester(contentFocusRequester),
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(18.dp))
                        Text("重新连接", color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    TvActionPill(onClick = onOpenLogin) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Login, null, tint = fg, modifier = Modifier.size(18.dp))
                        Text("切换服务器", color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        return
    }

    val currentSnap = snapshot ?: return
    val data = currentSnap.data
    val visibleLibs = remember(data.libraries, nasIptvPrefs.hiddenLibraryGuids) {
        data.libraries.filterNot { it.guid in nasIptvPrefs.hiddenLibraryGuids }
    }
    val validContinue = remember(data.continueWatching) {
        data.continueWatching.filterNot { it.type == "LiveChannel" }
    }
    val canDock = data.heroItems.isNotEmpty() && validContinue.isNotEmpty()
    val listState = rememberLazyListState()
    val heroVisible by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex == 0 } }
    // 桌面端同款默认全屏沉浸（isDocked = false），按下键/滚轮缩右上小图展继续观看；滚入下方片库保持停泊态
    var heroDocked by remember(session.accountCacheKey) { mutableStateOf(false) }
    var continueRowFocused by remember(session.accountCacheKey) { mutableStateOf(false) }
    var dockAnimGuard by remember(session.accountCacheKey) { mutableStateOf(false) }
    var wasBelowTop by remember(session.accountCacheKey) { mutableStateOf(false) }

    val scrollController = rememberTvHomeImmersiveScrollController(
        listState = listState,
        canDock = canDock,
        isDocked = heroDocked,
        onDockedChange = { target -> heroDocked = target },
    )

    val setHeroDocked: (Boolean) -> Unit = { target ->
        scrollController.syncDockedState(target)
        heroDocked = target
    }

    LaunchedEffect(heroDocked) {
        if (heroDocked) {
            scrollController.syncDockedState(true)
            dockAnimGuard = true
            if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset > 0) {
                listState.animateScrollToItem(0, 0)
            }
            kotlinx.coroutines.delay(520L)
            dockAnimGuard = false
        } else {
            scrollController.syncDockedState(false)
            dockAnimGuard = false
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                listState.animateScrollToItem(0, 0)
            }
        }
    }

    LaunchedEffect(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) {
        val belowTop = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 4
        if (wasBelowTop && !belowTop) {
            scrollController.markReachedTopNow()
        }
        wasBelowTop = belowTop
        if (belowTop && !heroDocked && !scrollController.isInCollapseGuard()) {
            heroDocked = true
        }
    }

    // 首屏防乱推 BringIntoView 规范：
    // 1) 在首屏展开弹簧动画期（dockAnimGuard）或焦点停留在首屏底部「继续观看」行时，返回 0 阻止 LazyColumn
    //    因卡片尚在 translationY 滑入途中而错误把首屏往上顶撞顶栏；
    // 2) 聚焦下方「媒体库 / 海报墙」时正常平滑滚入视口。
    val homeVerticalBringSpec = remember {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float,
            ): Float {
                if (dockAnimGuard || continueRowFocused) return 0f
                val trailingEdge = offset + size
                return when {
                    offset >= -2f && trailingEdge <= containerSize + 2f -> 0f
                    offset < 0f -> offset
                    else -> trailingEdge - containerSize
                }
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .tvHomeImmersiveScroll(scrollController),
    ) {
        val viewportHeight = maxHeight
        CompositionLocalProvider(LocalBringIntoViewSpec provides homeVerticalBringSpec) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 56.dp),
                verticalArrangement = Arrangement.spacedBy(26.dp),
            ) {
                if (data.heroItems.isNotEmpty()) {
                    item(key = "home_hero_stage") {
                        TvHomeHeroStage(
                            items = data.heroItems,
                            continueWatching = validContinue,
                            heroRatings = currentSnap.heroRatings,
                            heroEnrich = currentSnap.heroEnrich,
                            repository = container.mediaRepository,
                            session = session,
                            viewportHeight = viewportHeight,
                            autoPlayActive = heroVisible,
                            isDocked = heroDocked,
                            onDockedChange = setHeroDocked,
                            onContinueFocusChanged = { continueRowFocused = it },
                            playButtonFocusRequester = contentFocusRequester,
                            onPlay = onPlayMedia,
                            onOpenDetail = onOpenDetail,
                        )
                    }
                } else {
                    item(key = "home_top_spacer") {
                        Spacer(modifier = Modifier.height(TvMetrics.TopBarClearance))
                    }
                    if (validContinue.isNotEmpty()) {
                        item(key = "home_continue_row") {
                            TvContinueRow(
                                items = validContinue,
                                repository = container.mediaRepository,
                                session = session,
                                onResume = onPlayMedia,
                            )
                        }
                    }
                }

                if (visibleLibs.isNotEmpty()) {
                    item(key = "home_lib_shortcuts") {
                        TvLibraryShortcutsRow(
                            libraries = visibleLibs,
                            itemsByLibrary = data.itemsByLibrary,
                            repository = container.mediaRepository,
                            session = session,
                            onOpenLibrary = { lib -> onOpenLibrary(lib, null) },
                        )
                    }
                }

                items(visibleLibs, key = { "shelf_${it.guid}" }) { lib ->
                    val shelfItems = data.itemsByLibrary[lib.guid].orEmpty()
                    TvMediaShelfRow(
                        library = lib,
                        items = shelfItems,
                        repository = container.mediaRepository,
                        session = session,
                        onOpenItem = { item ->
                            if (item.type == "Directory" || item.type == "Folder") {
                                onOpenLibrary(lib, item)
                            } else if (item.type == "LiveChannel") {
                                onPlayMedia(item)
                            } else {
                                onOpenDetail(item)
                            }
                        },
                        onOpenLibrary = { target -> onOpenLibrary(target, null) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TvHomeGuestStage(
    primaryFocusRequester: FocusRequester,
    onOpenLogin: () -> Unit,
    onJumpDiscover: () -> Unit,
    onJumpIptv: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF1A2542), palette.canvas),
                    radius = 1200f,
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 64.dp)
                .clip(RoundedCornerShape(TvMetrics.RadiusXl))
                .background(palette.glassBg)
                .padding(horizontal = 56.dp, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(
                text = "AniBox 客厅影院",
                color = palette.textPrimary,
                fontSize = 32.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "连接飞牛影视同步海报墙与续播进度，或直接探索发现页与电视直播",
                color = palette.textSecondary,
                fontSize = 15.sp,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvActionPill(
                    onClick = onOpenLogin,
                    primary = true,
                    horizontalPadding = 26.dp,
                    verticalPadding = 13.dp,
                    modifier = Modifier.focusRequester(primaryFocusRequester),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Login, null, tint = fg, modifier = Modifier.size(19.dp))
                    Text("连接飞牛影视", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                TvActionPill(
                    onClick = onJumpDiscover,
                    horizontalPadding = 22.dp,
                    verticalPadding = 13.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Explore, null, tint = fg, modifier = Modifier.size(19.dp))
                    Text("浏览发现页", color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                TvActionPill(
                    onClick = onJumpIptv,
                    horizontalPadding = 22.dp,
                    verticalPadding = 13.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.LiveTv, null, tint = fg, modifier = Modifier.size(19.dp))
                    Text("观看电视直播", color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
