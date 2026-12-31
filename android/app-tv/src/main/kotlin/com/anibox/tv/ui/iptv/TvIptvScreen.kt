package com.anibox.tv.ui.iptv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.network.TvPairPurpose
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvIptvChannel
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.components.TvQrCodeImage
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.launch

/**
 * TV 端 IPTV 电视直播大厅：
 * - 支持 AniBox NAS 增强服务自动同步或自定义 M3U 直播订阅；
 * - 顶部分组过滤（全部 / 收藏 / 最近 / 各自定义频道组），下方大屏台标卡片墙；
 * - 未配置源时提供扫码推送二维码与跳转设置入口。
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun TvIptvScreen(
    contentFocusRequester: FocusRequester,
    onOpenLivePlayer: (channels: List<TvIptvChannel>, index: Int) -> Unit,
    onJumpSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val iptvState by container.iptvRepository.state.collectAsState()
    val nasPrefs by container.prefStore.nasIptvPrefs.collectAsState()
    var selectedGroup by remember { mutableStateOf("全部") }

    val hasSource = (nasPrefs.nasBaseUrl.isNotBlank() && nasPrefs.nasAuthCode.isNotBlank()) ||
        nasPrefs.customM3uUrl.isNotBlank()

    LaunchedEffect(nasPrefs.nasBaseUrl, nasPrefs.nasAuthCode, nasPrefs.customM3uUrl) {
        if (hasSource) {
            container.iptvRepository.sync(nasPrefs, force = false)
        }
    }

    if (!hasSource) {
        val pairState by container.lanPushServer.sessionState.collectAsState()
        DisposableEffect(Unit) {
            container.lanPushServer.createSession(TvPairPurpose.CONFIG)
            onDispose {
                container.lanPushServer.clearSession()
            }
        }
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(top = TvMetrics.TopBarClearance, start = TvMetrics.OverscanHorizontal, end = TvMetrics.OverscanHorizontal),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .tvFrostedGlass(shape = RoundedCornerShape(TvMetrics.RadiusXl), level = TvGlassLevel.PANEL)
                    .padding(32.dp),
                horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvQrCodeImage(
                    content = pairState?.qrContent.orEmpty(),
                    modifier = Modifier.size(204.dp),
                    padding = 10.dp,
                )
                Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.width(440.dp)) {
                    Text("配置电视直播源", color = palette.textPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = "请打开 AniBox 手机端「我的」扫一扫，一键同步 M3U 订阅链接或 AniBox NAS 直播源",
                        color = palette.textSecondary,
                        fontSize = 17.sp,
                        lineHeight = 25.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        TvActionPill(
                            onClick = onJumpSettings,
                            primary = true,
                            modifier = Modifier.focusRequester(contentFocusRequester),
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.Settings, null, tint = fg, modifier = Modifier.size(21.dp))
                            Text("前往设置配置", color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        }
                        TvActionPill(
                            onClick = { container.lanPushServer.createSession(TvPairPurpose.CONFIG, manual = true) },
                            horizontalPadding = 20.dp,
                            verticalPadding = 12.dp,
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(19.dp))
                            Text("刷新二维码", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
        return
    }

    val allGroups = remember(iptvState.groups) {
        listOf("全部", "收藏", "最近") + iptvState.groups
    }
    val filteredChannels = remember(iptvState, selectedGroup) {
        when (selectedGroup) {
            "全部" -> iptvState.channels
            "收藏" -> iptvState.channels.filter { it.id in iptvState.favoriteIds }
            "最近" -> {
                val map = iptvState.channels.associateBy { it.id }
                iptvState.recentIds.mapNotNull { map[it] }
            }
            else -> iptvState.channels.filter { it.group == selectedGroup }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(top = TvMetrics.TopBarClearance),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(contentFocusRequester)
                    .focusRestorer()
                    .focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(allGroups, key = { "iptv_grp_$it" }) { grp ->
                    TvActionPill(
                        onClick = { selectedGroup = grp },
                        selected = selectedGroup == grp,
                        horizontalPadding = 20.dp,
                        verticalPadding = 10.dp,
                    ) { _, fg ->
                        Text(grp, color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            TvActionPill(
                onClick = { scope.launch { container.iptvRepository.sync(nasPrefs, force = true) } },
                horizontalPadding = 18.dp,
                verticalPadding = 10.dp,
            ) { _, fg ->
                TvAnimatedIcon(Icons.Rounded.Refresh, "刷新", tint = fg, modifier = Modifier.size(19.dp))
                Text("同步", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }

        if (iptvState.loading && iptvState.channels.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
            }
        } else if (iptvState.error != null && iptvState.channels.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(iptvState.error.orEmpty(), color = palette.danger, fontSize = 18.sp)
            }
        } else if (filteredChannels.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (selectedGroup == "收藏") "暂无收藏频道，在任意频道卡片上长按确认键即可收藏" else "当前分组暂无频道",
                    color = palette.textSecondary,
                    fontSize = 18.sp,
                )
            }
        } else {
            val gridState = rememberLazyGridState()
            var focusedGridIdx by remember(selectedGroup) { mutableIntStateOf(-1) }
            val gridBringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 48.dp, bottomMargin = 88.dp)
            CompositionLocalProvider(LocalBringIntoViewSpec provides gridBringSpec) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(minSize = 256.dp),
                    contentPadding = PaddingValues(
                        start = TvMetrics.OverscanHorizontal,
                        end = TvMetrics.OverscanHorizontal,
                        top = 16.dp,
                        bottom = 84.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .tvDpadEdgeScroll(
                            gridState = gridState,
                            focusedItemIndexProvider = { focusedGridIdx },
                        )
                        .tvVerticalFadingEdge(
                            gridState = gridState,
                            topFadeHeight = 24.dp,
                            bottomFadeHeight = 44.dp,
                        ),
                ) {
                itemsIndexed(filteredChannels, key = { _, ch -> "ch_${ch.id}" }) { idx, ch ->
                    val isFav = ch.id in iptvState.favoriteIds
                    val toggleFavorite = {
                        val added = container.iptvRepository.toggleFavorite(ch.id)
                        TvToastBus.show(if (added) "已收藏 ${ch.name}" else "已取消收藏 ${ch.name}")
                    }
                    TvFocusCard(
                        onClick = { onOpenLivePlayer(filteredChannels, idx) },
                        onLongClick = toggleFavorite,
                        shape = RoundedCornerShape(TvMetrics.RadiusMd),
                        focusedScale = 1.045f,
                        onFocusChange = { focused -> if (focused) focusedGridIdx = idx },
                        modifier = Modifier
                            .height(108.dp)
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown && (ev.key == Key.Menu || ev.key == Key.Bookmark)) {
                                    toggleFavorite()
                                    true
                                } else {
                                    false
                                }
                            },
                    ) { focused ->
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(58.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.08f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (ch.logoUrl.isNotBlank()) {
                                    TvPosterImage(
                                        repository = container.mediaRepository,
                                        session = null,
                                        path = ch.logoUrl,
                                        width = 180,
                                        contentScale = ContentScale.Fit,
                                        transparentFallback = true,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(7.dp),
                                    )
                                } else {
                                    TvAnimatedIcon(
                                        Icons.Rounded.LiveTv,
                                        null,
                                        tint = palette.accent,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = ch.name,
                                    color = palette.textPrimary,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (focused) {
                                        if (isFav) "长按取消收藏" else "长按收藏频道"
                                    } else {
                                        "${ch.group}  ${ch.sources.size} 条线路"
                                    },
                                    color = palette.textSecondary,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                )
                            }
                            if (isFav || focused) {
                                TvAnimatedIcon(
                                    imageVector = if (isFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = if (isFav) "已收藏" else "长按收藏",
                                    tint = if (isFav) palette.danger else palette.textMuted,
                                    triggerKey = isFav,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
            }
        }
    }
}
