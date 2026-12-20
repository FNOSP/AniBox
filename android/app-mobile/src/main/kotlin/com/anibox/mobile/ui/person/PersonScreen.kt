package com.anibox.mobile.ui.person

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.model.TmdbPersonDetail
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.TmdbLogoClient
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.skeletonShimmer
import com.anibox.mobile.ui.library.DiscoverMatcher
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

private const val PAGE_STEP = 24

/**
 * 手机端/平板端演职人员详情页（沿用 DetailScreen 氛围背景与卡片语言，对齐桌面端 PersonPage 信息架构）。
 */
@Composable
fun PersonScreen(
    personId: Int,
    personName: String,
    initialProfileUrl: String? = null,
    session: FnSession,
    repository: FnMediaRepository,
    onBack: () -> Unit,
    onOpenLibraryItem: (String) -> Unit,
    onOpenDiscoverItem: (FnMediaItem) -> Unit,
) {
    BackHandler(onBack = onBack)

    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val horizontalPad = if (layout.isTablet) 28.dp else AniBoxSpace.lg
    val columns = if (layout.isTablet) 5 else 3
    val cardBg = if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.58f)
    val tmdbClient = remember { TmdbLogoClient(BuildConfig.FNTV_TMDB_SECRET) }

    var retryTick by remember(personId, personName) { mutableIntStateOf(0) }
    var loading by remember(personId, personName) { mutableStateOf(true) }
    var errorMsg by remember(personId, personName) { mutableStateOf<String?>(null) }
    var info by remember(personId, personName) { mutableStateOf<TmdbPersonDetail?>(null) }

    var stockLoading by remember(personId, personName) { mutableStateOf(false) }
    var stockReady by remember(personId, personName) { mutableStateOf(false) }
    var stockFailed by remember(personId, personName) { mutableStateOf(false) }
    var libIndex by remember(personId, personName) { mutableStateOf<Map<String, FnMediaItem>>(emptyMap()) }

    var bioExpanded by remember(personId, personName) { mutableStateOf(false) }
    var moreFilter by remember(personId, personName) { mutableStateOf(PersonWorkFilter.ALL) }
    var moreLimit by remember(personId, personName) { mutableIntStateOf(PAGE_STEP) }

    LaunchedEffect(personId, personName, retryTick) {
        loading = true
        errorMsg = null
        val res = tmdbClient.fetchPersonDetail(id = personId, name = personName)
        res.onSuccess { detail ->
            info = detail
        }.onFailure { err ->
            errorMsg = err.message ?: "加载演职人员详情失败"
        }
        loading = false
    }

    LaunchedEffect(info, session.server, session.token) {
        val current = info ?: return@LaunchedEffect
        if (current.works.isEmpty()) {
            stockReady = true
            stockLoading = false
            return@LaunchedEffect
        }
        stockLoading = true
        stockFailed = false
        runCatching {
            val allItems = repository.fetchAllLibraryItems(session)
            DiscoverMatcher.buildIndex(allItems)
        }.onSuccess { idx ->
            libIndex = idx
            stockReady = true
        }.onFailure {
            stockFailed = true
            stockReady = false
        }
        stockLoading = false
    }

    val displayName = info?.name?.takeIf { it.isNotBlank() } ?: personName
    val avatarUrl = info?.profileUrl?.takeIf { it.isNotBlank() } ?: initialProfileUrl
    val heroBackdrop = remember(info, avatarUrl) {
        PersonFormat.pickHeroBackdrop(info, avatarUrl)
    }

    val (inLibraryWorks, moreWorks) = remember(info?.works, libIndex) {
        PersonFormat.partitionWorks(info?.works.orEmpty(), libIndex)
    }

    val moreCounts = remember(moreWorks) {
        var series = 0
        var movie = 0
        for (entry in moreWorks) {
            when (PersonFormat.filterBucketOf(entry.work)) {
                PersonWorkFilter.SERIES -> series++
                PersonWorkFilter.MOVIE -> movie++
                PersonWorkFilter.ALL -> Unit
            }
        }
        series to movie
    }
    val showFilterTabs = moreCounts.first > 0 && moreCounts.second > 0
    val activeFilter = if (showFilterTabs) moreFilter else PersonWorkFilter.ALL
    val filteredMore = remember(moreWorks, activeFilter) {
        if (activeFilter == PersonWorkFilter.ALL) {
            moreWorks
        } else {
            moreWorks.filter { PersonFormat.filterBucketOf(it.work) == activeFilter }
        }
    }
    val visibleMore = filteredMore.take(moreLimit)
    val remainingMore = (filteredMore.size - visibleMore.size).coerceAtLeast(0)
    val inLibraryRows = remember(inLibraryWorks, columns) { inLibraryWorks.chunked(columns) }
    val moreRows = remember(visibleMore, columns) { visibleMore.chunked(columns) }

    val openEntry: (PersonWorkEntry) -> Unit = { entry ->
        val lib = entry.libraryItem
        if (lib != null) {
            onOpenLibraryItem(lib.guid)
        } else {
            onOpenDiscoverItem(PersonFormat.toSeedMediaItem(entry.work))
        }
    }

    val listState = rememberLazyListState()
    val scrolledPastHero by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 220
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (palette.isDark) Color(0xFF141C2B) else Color(0xFFE7EFFC)),
    ) {
        // 与 DetailScreen 同款低开销氛围背景（CPU 一次模糊缓存，零每帧 GPU blur）
        if (!avatarUrl.isNullOrBlank()) {
            FnPosterImage(
                repository = repository,
                session = session,
                path = avatarUrl,
                width = 96,
                blurRadiusPx = 10,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (palette.isDark) 0.56f else 0.44f),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (palette.isDark) {
                        Brush.verticalGradient(
                            0f to Color(0x66162033),
                            0.5f to Color(0x9A131B2B),
                            1f to Color(0xC40F1624),
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to Color(0x6AEBF2FC),
                            0.5f to Color(0x9EEEF3FA),
                            1f to Color(0xC2E8EEF9),
                        )
                    },
                ),
        )

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "hero") {
                PersonHeroHeader(
                    displayName = displayName,
                    avatarUrl = avatarUrl,
                    backdrop = heroBackdrop,
                    info = info,
                    inLibraryCount = inLibraryWorks.size,
                    moreWorksCount = moreWorks.size,
                    totalWorksCount = info?.works?.size ?: 0,
                    stockReady = stockReady,
                    repository = repository,
                    session = session,
                )
            }

            if (loading && info == null) {
                item(key = "skeleton_bio") {
                    val base = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.07f)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalPad),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        repeat(3) { idx ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(if (idx == 2) 0.65f else 1f)
                                    .height(13.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(base)
                                    .skeletonShimmer(isDark = palette.isDark),
                            )
                        }
                    }
                }
                item(key = "skeleton_grid") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        PersonWorksSkeletonRow(columns = columns, horizontalPad = horizontalPad)
                        PersonWorksSkeletonRow(columns = columns, horizontalPad = horizontalPad)
                    }
                }
            } else if (errorMsg != null && info == null) {
                item(key = "error") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalPad)
                            .clip(RoundedCornerShape(AniBoxRadius.md))
                            .background(cardBg)
                            .padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = errorMsg.orEmpty(),
                            fontSize = 13.sp,
                            color = palette.text1,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(AniBoxRadius.pill))
                                .background(palette.primary)
                                .clickable { retryTick++ }
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "重试",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.primaryOn,
                            )
                        }
                    }
                }
            } else if (info != null) {
                val bio = info?.biography?.trim().orEmpty()
                if (bio.isNotBlank()) {
                    item(key = "bio") {
                        Text(
                            text = bio,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = palette.text1,
                            maxLines = if (bioExpanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = horizontalPad)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { bioExpanded = !bioExpanded },
                        )
                    }
                }

                if (info?.works.isNullOrEmpty()) {
                    item(key = "empty_works") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = horizontalPad)
                                .clip(RoundedCornerShape(AniBoxRadius.md))
                                .background(cardBg)
                                .padding(14.dp),
                        ) {
                            Text(
                                text = "TMDB 暂无收录参演作品",
                                fontSize = 12.sp,
                                color = palette.text2,
                            )
                        }
                    }
                } else {
                    // 分区一：参演作品（库内已有）
                    item(key = "lib_header") {
                        val badge = when {
                            stockLoading -> "检索媒体库…"
                            stockReady -> "库内已有 ${inLibraryWorks.size} 部"
                            stockFailed -> "媒体库未连接"
                            else -> "媒体库"
                        }
                        PersonSectionHeader(
                            title = "参演作品",
                            badge = badge,
                            horizontalPad = horizontalPad,
                            badgeAccent = stockReady && inLibraryWorks.isNotEmpty(),
                        )
                    }

                    if (stockLoading) {
                        item(key = "lib_skeleton") {
                            PersonWorksSkeletonRow(columns = columns, horizontalPad = horizontalPad)
                        }
                    } else if (inLibraryRows.isNotEmpty()) {
                        itemsIndexed(
                            items = inLibraryRows,
                            key = { idx, _ -> "lib_row_$idx" },
                        ) { _, row ->
                            PersonWorkGridRow(
                                row = row,
                                columns = columns,
                                horizontalPad = horizontalPad,
                                repository = repository,
                                session = session,
                                onOpen = openEntry,
                            )
                        }
                    } else {
                        item(key = "lib_empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = horizontalPad)
                                    .clip(RoundedCornerShape(AniBoxRadius.md))
                                    .background(cardBg)
                                    .padding(14.dp),
                            ) {
                                Text(
                                    text = if (stockFailed) "媒体库未连接，暂无法匹配库内作品" else "当前媒体库暂无收录作品",
                                    fontSize = 12.sp,
                                    color = palette.text2,
                                )
                            }
                        }
                    }

                    // 分区二：更多参演作品（库内无）
                    if (moreWorks.isNotEmpty()) {
                        item(key = "more_header") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                PersonSectionHeader(
                                    title = "更多参演作品",
                                    badge = if (stockReady) "库内未收录 ${moreWorks.size} 部" else "${moreWorks.size} 部",
                                    horizontalPad = horizontalPad,
                                )
                                if (showFilterTabs) {
                                    PersonFilterChips(
                                        active = activeFilter,
                                        totalCount = moreWorks.size,
                                        seriesCount = moreCounts.first,
                                        movieCount = moreCounts.second,
                                        horizontalPad = horizontalPad,
                                        cardBg = cardBg,
                                        onSelect = { selected ->
                                            moreFilter = selected
                                            moreLimit = PAGE_STEP
                                        },
                                    )
                                }
                            }
                        }

                        itemsIndexed(
                            items = moreRows,
                            key = { idx, _ -> "more_row_${activeFilter.name}_$idx" },
                        ) { _, row ->
                            PersonWorkGridRow(
                                row = row,
                                columns = columns,
                                horizontalPad = horizontalPad,
                                repository = repository,
                                session = session,
                                onOpen = openEntry,
                            )
                        }

                        if (remainingMore > 0) {
                            item(key = "more_btn") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = horizontalPad),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(AniBoxRadius.pill))
                                            .background(cardBg)
                                            .clickable { moreLimit += PAGE_STEP }
                                            .padding(horizontal = 22.dp, vertical = 10.dp),
                                    ) {
                                        Text(
                                            text = "展开更多（剩余 $remainingMore 部）",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.text0,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 左上角返回箭头：在 Hero 顶部保持无底色白色极简；滑出 Hero 后切为柔和胶囊保证可读性
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(start = 10.dp, top = 6.dp)
                .size(38.dp)
                .then(
                    if (scrolledPastHero) {
                        Modifier
                            .clip(CircleShape)
                            .background(
                                if (palette.isDark) Color(0x99181B22) else Color(0xCCEBF1F9),
                            )
                    } else {
                        Modifier
                    },
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onBack,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = if (scrolledPastHero) palette.text0 else Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun PersonWorkGridRow(
    row: List<PersonWorkEntry>,
    columns: Int,
    horizontalPad: androidx.compose.ui.unit.Dp,
    repository: FnMediaRepository,
    session: FnSession,
    onOpen: (PersonWorkEntry) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        row.forEach { entry ->
            PersonWorkCard(
                entry = entry,
                repository = repository,
                session = session,
                onClick = { onOpen(entry) },
                modifier = Modifier.weight(1f),
            )
        }
        repeat((columns - row.size).coerceAtLeast(0)) {
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}
