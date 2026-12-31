package com.anibox.tv.ui.discover

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.BgmCalendarDay
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvMotion
import com.anibox.tv.ui.theme.rememberReducedMotion

enum class TvDiscoverSubTab(val label: String) {
    FLOW("精选流"),
    CALENDAR("每日新番"),
    BROWSE("分类检索"),
}

/**
 * TV 端发现页（对齐桌面端发现中心：精选流 / Bangumi 每日新番表 / 高级分类检索），
 * 自动匹配飞牛本地全库实现「已在库」角标与一键入库播放。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvDiscoverScreen(
    session: FnSession?,
    contentFocusRequester: FocusRequester,
    onOpenFnItem: (FnMediaItem) -> Unit,
    onOpenDiscoverTmdb: (DiscoverMediaItem) -> Unit,
    onOpenDiscoverBgm: (BgmCalendarItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = LocalTvContainer.current
    val reduced = rememberReducedMotion()

    var subTab by remember { mutableStateOf(TvDiscoverSubTab.FLOW) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var libItems by remember(session?.accountCacheKey) { mutableStateOf<List<FnMediaItem>>(emptyList()) }
    var bgmDays by remember { mutableStateOf<List<BgmCalendarDay>>(emptyList()) }
    var bgmLoading by remember { mutableStateOf(false) }

    LaunchedEffect(session?.accountCacheKey, refreshTick) {
        if (session != null) {
            libItems = runCatching {
                container.mediaRepository.fetchAllLibraryItems(session, force = refreshTick > 0)
            }.getOrDefault(emptyList())
        } else {
            libItems = emptyList()
        }
    }

    LaunchedEffect(refreshTick) {
        bgmLoading = true
        val raw = runCatching { container.discoverClient.fetchBgmCalendar(force = refreshTick > 0) }
            .getOrDefault(emptyList())
        bgmDays = raw
        bgmLoading = false
        if (raw.isNotEmpty()) {
            val enriched = runCatching {
                container.discoverClient.enrichBgmAiringTimes(raw, force = refreshTick > 0)
            }.getOrNull()
            if (!enriched.isNullOrEmpty()) bgmDays = enriched
        }
    }

    val libIndex = remember(libItems) {
        buildMap<String, FnMediaItem> {
            libItems.forEach { item ->
                if (item.tmdbId > 0) put("tmdb:${item.tmdbId}", item)
                val norm = normalizeTitleKey(item.title)
                if (norm.isNotEmpty() && !containsKey("title:$norm")) put("title:$norm", item)
            }
        }
    }

    fun matchInLibrary(tmdbId: Int = 0, title: String, originalTitle: String = ""): FnMediaItem? {
        if (tmdbId > 0) libIndex["tmdb:$tmdbId"]?.let { return it }
        val k1 = normalizeTitleKey(title)
        if (k1.isNotEmpty()) libIndex["title:$k1"]?.let { return it }
        val k2 = normalizeTitleKey(originalTitle)
        if (k2.isNotEmpty()) libIndex["title:$k2"]?.let { return it }
        return null
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(top = TvMetrics.TopBarClearance),
    ) {
        // 子页签栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .focusRequester(contentFocusRequester)
                    .focusRestorer()
                    .focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvDiscoverSubTab.entries.forEach { tab ->
                    val icon = when (tab) {
                        TvDiscoverSubTab.FLOW -> Icons.Rounded.AutoAwesome
                        TvDiscoverSubTab.CALENDAR -> Icons.Rounded.CalendarMonth
                        TvDiscoverSubTab.BROWSE -> Icons.Rounded.GridView
                    }
                    TvActionPill(
                        onClick = { subTab = tab },
                        selected = subTab == tab,
                        horizontalPadding = 22.dp,
                        verticalPadding = 11.dp,
                    ) { _, fg ->
                        TvAnimatedIcon(icon, null, tint = fg, modifier = Modifier.size(20.dp))
                        Text(tab.label, color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            TvActionPill(
                onClick = { refreshTick++ },
                horizontalPadding = 18.dp,
                verticalPadding = 11.dp,
            ) { _, fg ->
                TvAnimatedIcon(Icons.Rounded.Refresh, "刷新", tint = fg, modifier = Modifier.size(19.dp))
                Text("刷新", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AnimatedContent(
                targetState = subTab,
                transitionSpec = { TvMotion.pageTransition(reduced) },
                label = "tv_discover_subtab",
            ) { current ->
                when (current) {
                    TvDiscoverSubTab.FLOW -> TvDiscoverFlowPane(
                        session = session,
                        bgmDays = bgmDays,
                        refreshTick = refreshTick,
                        matchInLibrary = { item -> matchInLibrary(item.tmdbId, item.title, item.originalTitle) },
                        matchBgmInLibrary = { bgm -> matchInLibrary(0, bgm.displayTitle, bgm.name) },
                        onClickTmdb = { item ->
                            val hit = matchInLibrary(item.tmdbId, item.title, item.originalTitle)
                            if (hit != null) onOpenFnItem(hit) else onOpenDiscoverTmdb(item)
                        },
                        onClickBgm = { bgm ->
                            val hit = matchInLibrary(0, bgm.displayTitle, bgm.name)
                            if (hit != null) onOpenFnItem(hit) else onOpenDiscoverBgm(bgm)
                        },
                        onJumpCalendar = { subTab = TvDiscoverSubTab.CALENDAR },
                    )

                    TvDiscoverSubTab.CALENDAR -> TvBgmCalendarPane(
                        session = session,
                        days = bgmDays,
                        loading = bgmLoading,
                        matchBgmInLibrary = { bgm -> matchInLibrary(0, bgm.displayTitle, bgm.name) },
                        onClickBgm = { bgm ->
                            val hit = matchInLibrary(0, bgm.displayTitle, bgm.name)
                            if (hit != null) onOpenFnItem(hit) else onOpenDiscoverBgm(bgm)
                        },
                    )

                    TvDiscoverSubTab.BROWSE -> TvClassicBrowsePane(
                        session = session,
                        matchInLibrary = { item -> matchInLibrary(item.tmdbId, item.title, item.originalTitle) },
                        onClickTmdb = { item ->
                            val hit = matchInLibrary(item.tmdbId, item.title, item.originalTitle)
                            if (hit != null) onOpenFnItem(hit) else onOpenDiscoverTmdb(item)
                        },
                    )
                }
            }
        }
    }
}

internal fun normalizeTitleKey(raw: String): String =
    raw.trim().lowercase().replace(Regex("""[\s\-_:：·•.,，。!！?？'"“”‘’()（）\[\]【】]"""), "")
