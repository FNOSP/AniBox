package com.anibox.mobile.ui.music.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicHomeSnapshot
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.NamidaAlbumCard
import com.anibox.mobile.ui.music.components.NamidaBlurryBadge
import com.anibox.mobile.ui.music.components.NamidaChip
import com.anibox.mobile.ui.music.components.NamidaMultiArtworkGrid
import com.anibox.mobile.ui.music.components.NamidaSectionHeader
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.player.namida.NamidaTrackActionDialog
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaDimens
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.launch

private data class NamidaMixGroup(
    val id: String,
    val title: String,
    val tracks: List<MusicTrack>,
    val accent: Color,
    val isRoam: Boolean = false,
)

private enum class OnlineFeedTab(val label: String, val queryKeyword: String?) {
    DAILY("每日推荐", null),
    MANDOPOP("华语热歌", "华语流行热歌"),
    TRENDING("飙升热榜", "抖音热歌流行"),
    ANIME("动漫原声", "动漫主题曲"),
    WESTERN("欧美精选", "欧美流行热歌"),
}

private fun musicPlatformZhLabel(raw: String): String = when (raw.trim().lowercase()) {
    "netease", "wy" -> "网易云"
    "tencent", "qq", "tx" -> "QQ音乐"
    "kugou", "kg" -> "酷狗"
    "kuwo", "kw" -> "酷我"
    "migu", "mg" -> "咪咕"
    else -> "在线"
}

private fun resolveTrackCoverForUi(track: MusicTrack?): String? {
    if (track == null) return null
    return if (track.source == MusicTrackSource.ONLINE_SERVER) {
        track.coverUrl.ifBlank { track.coverId }.ifBlank { null }
    } else {
        track.coverId.ifBlank { track.coverUrl }.ifBlank { null }
    }
}

/**
 * 浅蓝氛围玻璃版音乐首页（透明底直接透出 `AtmosphereBackground` 浅蓝微光底，全量中文化 + 优化在线音乐源横滑大卡流）：
 * - 极简顶栏：左侧留空给全局透明悬浮汉堡按钮，右侧仅保留播放器风格切换玻璃胶囊
 * - **精选合集**：三层递进玻璃叠卡（为你推荐 / 私人漫游 / 在线精选 / 随机发现）
 * - **在线音乐源**：提前至首页核心区，支持多榜单胶囊切换（每日推荐 / 华语热歌 / 飙升热榜 / 动漫原声 / 欧美精选）+ 高清封面横滑方卡（悬浮一键播放与一键存至 NAS）
 * - **最近常听** & **近期热播**（天数胶囊平滑动画切换）
 * - **精选歌单**（四宫格拼图，聚合飞牛与 Web 导入歌单）、**精选专辑**与**常听歌手**
 */
@Composable
fun NamidaMusicHomeScreen(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: NamidaColorScheme,
    scrollToTopSignal: Int = 0,
    refreshSignal: Int = 0,
    onOpenLogin: () -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onOpenArtist: (MusicArtist) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    onOpenAllTracks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenNasSettings: () -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val musicSession by repository.sessionStore.session.collectAsState()
    val playbackState by engine.state.collectAsState()
    val uiSettings by MusicUiPreferences.settings.collectAsState()
    val nasRev by NasServiceStore.configRevision.collectAsState()

    var snapshot by remember { mutableStateOf(MusicHomeSnapshot()) }
    var loading by remember { mutableStateOf(true) }
    var localRefresh by remember { mutableIntStateOf(0) }
    var selectedTopDays by remember { mutableIntStateOf(3) }
    var selectedOnlineTab by remember { mutableStateOf(OnlineFeedTab.DAILY) }
    var onlineChannelLoading by remember { mutableStateOf(false) }
    val onlineChannelCache = remember { mutableStateMapOf<OnlineFeedTab, List<MusicTrack>>() }
    var menuTrack by remember { mutableStateOf<MusicTrack?>(null) }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) listState.animateScrollToItem(0)
    }

    LaunchedEffect(musicSession?.musicToken, musicSession?.server, refreshSignal, localRefresh, nasRev) {
        loading = true
        val loaded = repository.loadHomeSnapshot()
        snapshot = loaded
        onlineChannelCache.clear()
        if (loaded.onlineHotTracks.isNotEmpty()) {
            onlineChannelCache[OnlineFeedTab.DAILY] = loaded.onlineHotTracks
        }
        loading = false
    }

    // 切换在线音乐源榜单时按需拉取并缓存（带高清封面自动补全）
    LaunchedEffect(selectedOnlineTab, snapshot.onlineSourceReady) {
        if (!snapshot.onlineSourceReady) return@LaunchedEffect
        val kw = selectedOnlineTab.queryKeyword ?: return@LaunchedEffect
        if (onlineChannelCache[selectedOnlineTab]?.isNotEmpty() == true) return@LaunchedEffect
        onlineChannelLoading = true
        val fetched = repository.loadOnlineChannel(kw, count = 16).getOrDefault(emptyList())
        if (fetched.isNotEmpty()) {
            onlineChannelCache[selectedOnlineTab] = fetched
        }
        onlineChannelLoading = false
    }

    val activeOnlineTracks = remember(selectedOnlineTab, snapshot.onlineHotTracks, onlineChannelCache.size) {
        onlineChannelCache[selectedOnlineTab]
            ?: if (selectedOnlineTab == OnlineFeedTab.DAILY) snapshot.onlineHotTracks else emptyList()
    }

    // 组合精选合集三层叠卡（浅蓝系和谐点缀色）
    val mixes = remember(snapshot, playbackState.currentTrack, colors.primary) {
        buildList {
            val recList = (snapshot.recentTracks + snapshot.allTracksPreview + snapshot.onlineHotTracks)
                .filter { it.hasResolvedTitle }
                .distinctBy { it.guid }
                .take(40)
            if (recList.isNotEmpty()) {
                add(NamidaMixGroup("rec", "为你推荐", recList, colors.primary))
            }
            snapshot.roamTrack?.takeIf { it.hasResolvedTitle }?.let { roam ->
                val roamList = (listOf(roam) + snapshot.allTracksPreview.filter { it.hasResolvedTitle }).distinctBy { it.guid }.take(30)
                add(NamidaMixGroup("roam", "私人漫游", roamList, Color(0xFF5C7CFA), isRoam = true))
            }
            val onlineList = snapshot.onlineHotTracks.filter { it.hasResolvedTitle }.take(30)
            if (onlineList.isNotEmpty()) {
                val label = if (snapshot.onlineNeteaseNickname.isNotBlank()) "网易云日推" else "在线热歌精选"
                add(NamidaMixGroup("online", label, onlineList, Color(0xFF38BDF8)))
            }
            playbackState.currentTrack?.takeIf { it.hasResolvedTitle }?.let { cur ->
                val sup = (listOf(cur) + snapshot.recentTracks + snapshot.allTracksPreview)
                    .filter { it.hasResolvedTitle }
                    .distinctBy { it.guid }
                    .take(25)
                add(NamidaMixGroup("supremacy", "「${cur.displayTitle}」灵感", sup, Color(0xFF7B8FE8)))
            }
            val localPick = snapshot.allTracksPreview.filter { it.hasResolvedTitle }.shuffled().take(25)
            if (localPick.size >= 4) {
                add(NamidaMixGroup("random", "随机发现", localPick, Color(0xFF60A5FA)))
            }
        }
    }

    val recentTracks = remember(snapshot) {
        val base = snapshot.recentTracks.filter { it.hasResolvedTitle }
        if (base.isNotEmpty()) base else snapshot.allTracksPreview.filter { it.hasResolvedTitle }
    }

    val topRecentPool = remember(snapshot, selectedTopDays) {
        val all = (snapshot.recentTracks + snapshot.allTracksPreview + snapshot.onlineHotTracks)
            .filter { it.hasResolvedTitle }
            .distinctBy { it.guid }
        if (all.isEmpty()) emptyList()
        else {
            val offset = (selectedTopDays / 3) % all.size.coerceAtLeast(1)
            (all.drop(offset) + all.take(offset)).take(16)
        }
    }

    // 透明底，直接透出 AppShell 下的全站浅蓝色氛围玻璃背景 AtmosphereBackground
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 128.dp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // 1. 极简顶栏：左侧完全留空给全局透明悬浮汉堡按钮，右侧只保留播放器风格切换玻璃胶囊
            item(key = "namida_home_header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(start = 56.dp, end = 14.dp),
                ) {
                    val chipShape = RoundedCornerShape(12.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .yumaClickable(pressedScale = 0.92f) {
                                val next = MusicUiPreferences.togglePlayerStyle(context)
                                AniBoxToast.show("已切换播放器风格：${next.displayName}")
                            }
                            .clip(chipShape)
                            .background(colors.cardElevated)
                            .border(0.8.dp, colors.glassBorder, chipShape)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = "切换播放器",
                            tint = colors.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = uiSettings.playerStyle.displayName,
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.5.sp,
                            color = colors.textLarge,
                        )
                    }
                }
            }

            // 未登录且无内容时的极简玻璃引导卡
            if (!loading && mixes.isEmpty() && recentTracks.isEmpty() && activeOnlineTracks.isEmpty()) {
                item(key = "namida_empty_banner") {
                    val cardShape = RoundedCornerShape(18.dp)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 20.dp)
                            .clip(cardShape)
                            .background(colors.cardElevated)
                            .border(0.8.dp, colors.glassBorder, cardShape)
                            .padding(24.dp),
                    ) {
                        Icon(Icons.Rounded.LibraryMusic, null, tint = colors.primary, modifier = Modifier.size(40.dp))
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = if (musicSession?.isValid == true) "暂无可展示曲目" else "连接飞牛音乐或 Web 端音乐源",
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            color = colors.textLarge,
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            NamidaChip(
                                text = if (musicSession?.isValid == true) "重新加载" else "登录飞牛音乐",
                                selected = true,
                                colors = colors,
                                onClick = {
                                    if (musicSession?.isValid == true) localRefresh++ else onOpenLogin()
                                },
                            )
                            NamidaChip(
                                text = "音乐源引擎",
                                selected = false,
                                colors = colors,
                                onClick = onOpenNasSettings,
                            )
                        }
                    }
                }
            }

            if (loading && mixes.isEmpty()) {
                item(key = "namida_loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = colors.primary, strokeWidth = 2.4.dp, modifier = Modifier.size(28.dp))
                    }
                }
            }

            // 2. 精选合集三层叠卡区
            if (mixes.isNotEmpty()) {
                item(key = "namida_mixes") {
                    NamidaSectionHeader(
                        title = "精选合集",
                        icon = Icons.Rounded.AutoAwesome,
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(mixes, key = { it.id }) { mix ->
                            NamidaStackedMixCard(
                                mix = mix,
                                repository = repository,
                                colors = colors,
                                onPlay = {
                                    if (mix.isRoam) {
                                        engine.startRoam(mix.tracks.firstOrNull())
                                    } else {
                                        engine.playQueue(mix.tracks, 0, sourceTitle = mix.title)
                                    }
                                    onExpandPlayer()
                                },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            // 3. 全新优化「在线音乐源」核心视觉区：多榜单胶囊平滑切换 + 高清大图横滑玻璃方卡（悬浮播放与一键存 NAS）
            if (snapshot.onlineSourceReady || snapshot.onlineHotTracks.isNotEmpty()) {
                item(key = "namida_online_showcase") {
                    val onlineSub = when {
                        snapshot.onlineNeteaseNickname.isNotBlank() -> "网易云 ${snapshot.onlineNeteaseNickname}"
                        snapshot.onlineSourceLabel.isNotBlank() -> snapshot.onlineSourceLabel
                        else -> "服务端多平台聚合音源"
                    }
                    NamidaSectionHeader(
                        title = "在线音乐源",
                        subtitle = onlineSub,
                        icon = Icons.Rounded.GraphicEq,
                        colors = colors,
                        trailing = {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (activeOnlineTracks.isNotEmpty()) {
                                    NamidaChip(
                                        text = "播放全部",
                                        selected = true,
                                        leadingIcon = Icons.Rounded.PlayArrow,
                                        colors = colors,
                                        onClick = {
                                            engine.playQueue(
                                                activeOnlineTracks,
                                                0,
                                                sourceTitle = "在线源 ${selectedOnlineTab.label}",
                                            )
                                            onExpandPlayer()
                                        },
                                    )
                                }
                                NamidaChip(
                                    text = "源设置",
                                    selected = false,
                                    colors = colors,
                                    onClick = onOpenNasSettings,
                                )
                            }
                        },
                    )

                    // 多榜单胶囊切换栏
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(OnlineFeedTab.entries) { tab ->
                            NamidaChip(
                                text = tab.label,
                                selected = selectedOnlineTab == tab,
                                colors = colors,
                                onClick = { selectedOnlineTab = tab },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // 带方向平滑过渡的在线音乐源横滑大封面方卡
                    AnimatedContent(
                        targetState = Triple(selectedOnlineTab, onlineChannelLoading, activeOnlineTracks),
                        transitionSpec = {
                            (fadeIn(tween(220)) + slideInHorizontally(tween(240)) { it / 10 }) togetherWith
                                (fadeOut(tween(170)) + slideOutHorizontally(tween(180)) { -it / 10 })
                        },
                        label = "onlineFeedSwitch",
                    ) { (tab, isChanLoading, list) ->
                        when {
                            isChanLoading && list.isEmpty() -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(194.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        color = colors.primary,
                                        strokeWidth = 2.2.dp,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }
                            list.isNotEmpty() -> {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    itemsIndexed(list.take(16), key = { idx, t -> "onl_${tab.name}_${idx}_${t.guid}" }) { idx, track ->
                                        NamidaOnlineShowcaseCard(
                                            track = track,
                                            isActive = playbackState.currentTrack?.guid == track.guid,
                                            repository = repository,
                                            colors = colors,
                                            onPlay = {
                                                engine.playQueue(list, idx, sourceTitle = "在线源 ${tab.label}")
                                                onExpandPlayer()
                                            },
                                            onSaveToNas = {
                                                scope.launch {
                                                    AniBoxToast.show("正在转存至 NAS：${track.displayTitle}")
                                                    repository.saveOnlineTrackToNas(track).fold(
                                                        onSuccess = { saved -> AniBoxToast.show("已存至 NAS 曲库：$saved") },
                                                        onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                                                    )
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                            else -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp)
                                        .height(86.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(colors.card)
                                        .border(0.8.dp, colors.glassBorder, RoundedCornerShape(14.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "暂无「${tab.label}」在线推荐，请稍后重试或切换其他榜单",
                                        fontFamily = NamidaLexendFont,
                                        fontSize = 12.5.sp,
                                        color = colors.textSmall,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }
            }

            // 4. 最近常听横滑小方卡
            if (recentTracks.isNotEmpty()) {
                item(key = "namida_recent_listens") {
                    NamidaSectionHeader(
                        title = "最近常听",
                        icon = Icons.Rounded.History,
                        colors = colors,
                        onClick = onOpenHistory,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(recentTracks.take(18), key = { idx, t -> "nrec_${idx}_${t.guid}" }) { idx, track ->
                            NamidaRecentTrackMiniCard(
                                track = track,
                                badgeText = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                                    musicPlatformZhLabel(track.onlineSourcePlatform)
                                } else if (track.isLossless) {
                                    "无损"
                                } else null,
                                repository = repository,
                                colors = colors,
                                onClick = {
                                    engine.playQueue(recentTracks, idx, sourceTitle = "最近常听")
                                    onExpandPlayer()
                                },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            // 5. 近期热播（中文天数胶囊 + 平滑动画切换）
            if (topRecentPool.isNotEmpty()) {
                item(key = "namida_top_recents") {
                    NamidaSectionHeader(
                        title = "近期热播",
                        icon = Icons.Rounded.TrendingUp,
                        colors = colors,
                        onClick = onOpenAllTracks,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(listOf(1, 3, 6, 9, 12)) { days ->
                            NamidaChip(
                                text = "${days} 天",
                                selected = selectedTopDays == days,
                                colors = colors,
                                onClick = { selectedTopDays = days },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    AnimatedContent(
                        targetState = selectedTopDays to topRecentPool,
                        transitionSpec = {
                            (fadeIn(tween(220)) + slideInHorizontally(tween(220)) { it / 12 }) togetherWith
                                (fadeOut(tween(160)) + slideOutHorizontally(tween(160)) { -it / 12 })
                        },
                        label = "topRecentsSwitch",
                    ) { (daysKey, pool) ->
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(pool, key = { idx, t -> "ntop_${daysKey}_${idx}_${t.guid}" }) { idx, track ->
                                NamidaRecentTrackMiniCard(
                                    track = track,
                                    badgeText = "#${idx + 1}",
                                    repository = repository,
                                    colors = colors,
                                    onClick = {
                                        engine.playQueue(pool, idx, sourceTitle = "近期热播")
                                        onExpandPlayer()
                                    },
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            // 6. 精选歌单（融合飞牛歌单 + Web 端导入歌单，带四宫格拼图封面）
            val combinedPlaylists = snapshot.onlinePlaylists + snapshot.playlists
            if (combinedPlaylists.isNotEmpty()) {
                item(key = "namida_playlists") {
                    NamidaSectionHeader(
                        title = "精选歌单",
                        icon = Icons.Rounded.QueueMusic,
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(combinedPlaylists, key = { "npl_${it.guid}" }) { pl ->
                            val covers = remember(pl) {
                                buildList {
                                    val c0 = pl.coverUrl.ifBlank { pl.coverId }
                                    if (c0.isNotBlank()) add(c0)
                                    pl.preloadedTracks.forEach { t ->
                                        resolveTrackCoverForUi(t)?.let { add(it) }
                                    }
                                }
                            }
                            val cardShape = RoundedCornerShape(12.dp)
                            Column(
                                modifier = Modifier
                                    .width(132.dp)
                                    .yumaClickable(pressedScale = 0.96f) { onOpenPlaylist(pl) }
                                    .clip(cardShape)
                                    .background(colors.card)
                                    .border(0.8.dp, colors.glassBorder, cardShape)
                                    .padding(bottom = 8.dp),
                            ) {
                                Box {
                                    NamidaMultiArtworkGrid(
                                        repository = repository,
                                        coverIds = covers,
                                        size = 132.dp,
                                        colors = colors,
                                        cornerRadius = 12.dp,
                                    )
                                    if (pl.isOnlineImported) {
                                        NamidaBlurryBadge(
                                            text = "在线歌单",
                                            colors = colors,
                                            cornerRadius = 6.dp,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(6.dp),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(7.dp))
                                Text(
                                    text = pl.name,
                                    fontFamily = NamidaLexendFont,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = colors.textLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                )
                                Text(
                                    text = if (pl.isOnlineImported) "${pl.trackCount} 首在线" else "${pl.trackCount} 首曲目",
                                    fontFamily = NamidaLexendFont,
                                    fontSize = 11.sp,
                                    color = colors.textSmall,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            // 7. 精选专辑横滑卡片
            if (snapshot.recentAlbums.isNotEmpty()) {
                item(key = "namida_albums") {
                    NamidaSectionHeader(
                        title = "精选专辑",
                        icon = Icons.Rounded.Album,
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(snapshot.recentAlbums.take(14), key = { "nalb_${it.guid}" }) { album ->
                            NamidaAlbumCard(
                                album = album,
                                repository = repository,
                                colors = colors,
                                onClick = { onOpenAlbum(album) },
                                modifier = Modifier.width(136.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            // 8. 常听歌手圆形头像流
            if (snapshot.artists.isNotEmpty()) {
                item(key = "namida_artists") {
                    NamidaSectionHeader(
                        title = "常听歌手",
                        icon = Icons.Rounded.Person,
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(snapshot.artists.take(16), key = { "nart_${it.guid}" }) { artist ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(86.dp)
                                    .yumaClickable(pressedScale = 0.94f) { onOpenArtist(artist) },
                            ) {
                                YumaCoverImage(
                                    repository = repository,
                                    coverIdOrUrl = artist.coverId,
                                    sizePx = 220,
                                    shape = CircleShape,
                                    accentFallback = colors.accent.copy(alpha = 0.35f),
                                    modifier = Modifier
                                        .size(78.dp)
                                        .border(1.5.dp, colors.glassBorder, CircleShape),
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = artist.name,
                                    fontFamily = NamidaLexendFont,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 12.sp,
                                    color = colors.textLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 列表向上滚动后浮现浅蓝玻璃雾遮罩，避让左上角汉堡钮
        AnimatedVisibility(
            visible = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 18,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(160)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(50.dp)
                    .background(
                        Brush.verticalGradient(
                            0.0f to colors.scaffold.copy(alpha = 0.92f),
                            0.72f to colors.scaffold.copy(alpha = 0.72f),
                            1.0f to Color.Transparent,
                        ),
                    ),
            )
        }

        // 带弹簧动画的居中歌曲操作卡
        NamidaTrackActionDialog(
            track = menuTrack,
            colors = colors,
            repository = repository,
            onDismiss = { menuTrack = null },
            onPlayNext = {
                menuTrack?.let {
                    engine.playNextInQueue(it)
                    AniBoxToast.show("已设为下一首播放")
                }
            },
            onPlayLast = {
                menuTrack?.let {
                    engine.playLastInQueue(it)
                    AniBoxToast.show("已添加到队尾")
                }
            },
            onSaveToNas = menuTrack?.takeIf { it.source == MusicTrackSource.ONLINE_SERVER }?.let { t ->
                {
                    scope.launch {
                        AniBoxToast.show("正在转存至 NAS：${t.displayTitle}")
                        repository.saveOnlineTrackToNas(t).fold(
                            onSuccess = { saved -> AniBoxToast.show("已存至 NAS 曲库：$saved") },
                            onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                        )
                    }
                }
            },
        )
    }
}

/**
 * 全新设计的首页「在线音乐源」横滑大封面玻璃方卡（高清大图 + 平台角标 + 悬浮播放键 + 一键存至 NAS）。
 */
@Composable
private fun NamidaOnlineShowcaseCard(
    track: MusicTrack,
    isActive: Boolean,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onPlay: () -> Unit,
    onSaveToNas: () -> Unit,
) {
    val cardShape = RoundedCornerShape(14.dp)
    val platformBadge = musicPlatformZhLabel(track.onlineSourcePlatform)
    Column(
        modifier = Modifier
            .width(136.dp)
            .yumaClickable(pressedScale = 0.96f, onClick = onPlay)
            .clip(cardShape)
            .background(if (isActive) colors.primary.copy(alpha = 0.18f) else colors.cardElevated)
            .border(
                width = if (isActive) 1.2.dp else 0.8.dp,
                color = if (isActive) colors.primary.copy(alpha = 0.65f) else colors.glassBorder,
                shape = cardShape,
            )
            .padding(bottom = 9.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = resolveTrackCoverForUi(track),
                sizePx = 360,
                shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
                accentFallback = colors.accent.copy(alpha = 0.35f),
                modifier = Modifier.fillMaxSize(),
            )
            NamidaBlurryBadge(
                text = platformBadge,
                colors = colors,
                cornerRadius = 6.dp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp),
            )
            // 封面右下角悬浮播放圆形玻璃按钮
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(7.dp)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(colors.primary.copy(alpha = 0.92f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "播放",
                    tint = colors.onPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 9.dp, end = 5.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.displayTitle,
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = if (isActive) colors.primary else colors.textLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.displayArtist,
                    fontFamily = NamidaLexendFont,
                    fontSize = 11.sp,
                    color = colors.textSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .yumaClickable(pressedScale = 0.86f, onClick = onSaveToNas)
                    .clip(CircleShape)
                    .background(colors.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = "存至 NAS",
                    tint = colors.primary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

/**
 * 精选合集三层递增宽度彩色叠卡（带右下角曲数胶囊 + 曲目预览）。
 */
@Composable
private fun NamidaStackedMixCard(
    mix: NamidaMixGroup,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onPlay: () -> Unit,
) {
    val leadTrack = remember(mix.tracks) {
        mix.tracks.firstOrNull { !resolveTrackCoverForUi(it).isNullOrBlank() } ?: mix.tracks.firstOrNull()
    }
    val cardW = NamidaDimens.MixCardWidth

    Column(
        modifier = Modifier
            .width(cardW)
            .padding(horizontal = 4.dp)
            .yumaClickable(pressedScale = 0.96f, onClick = onPlay),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(142.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(mix.accent.copy(alpha = 0.34f))
                    .border(0.8.dp, colors.glassBorder, RoundedCornerShape(10.dp)),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 3.dp, start = 11.dp, end = 11.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(mix.accent.copy(alpha = 0.56f))
                    .border(0.8.dp, colors.glassBorder, RoundedCornerShape(10.dp)),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, colors.glassBorder, RoundedCornerShape(10.dp)),
            ) {
                YumaCoverImage(
                    repository = repository,
                    coverIdOrUrl = resolveTrackCoverForUi(leadTrack),
                    sizePx = 480,
                    shape = RoundedCornerShape(10.dp),
                    accentFallback = mix.accent,
                    modifier = Modifier.fillMaxSize(),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.cardElevated.copy(alpha = 0.94f))
                        .border(0.6.dp, colors.glassBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 7.dp, vertical = 3.5.dp),
                ) {
                    Icon(
                        imageVector = if (mix.isRoam) Icons.Rounded.Radio else Icons.Rounded.PlayCircle,
                        contentDescription = "播放",
                        tint = colors.primary,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = mix.tracks.size.toString(),
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.5.sp,
                        color = colors.textLarge,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = mix.title,
            fontFamily = NamidaLexendFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.5.sp,
            color = colors.textLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        val previewNames = remember(mix.tracks) {
            mix.tracks.take(4).joinToString("、") { it.displayTitle }
        }
        Text(
            text = previewNames,
            fontFamily = NamidaLexendFont,
            fontSize = 11.sp,
            color = colors.textSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/**
 * 浅蓝玻璃方卡（104dp 宽 + 顶部角标 + 双行歌名与歌手）。
 */
@Composable
private fun NamidaRecentTrackMiniCard(
    track: MusicTrack,
    badgeText: String?,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
) {
    val cardShape = RoundedCornerShape(11.dp)
    Column(
        modifier = Modifier
            .width(NamidaDimens.RecentTrackCardWidth)
            .yumaClickable(pressedScale = 0.95f, onClick = onClick)
            .clip(cardShape)
            .background(colors.card)
            .border(0.8.dp, colors.glassBorder, cardShape)
            .padding(bottom = 7.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = resolveTrackCoverForUi(track),
                sizePx = 240,
                shape = RoundedCornerShape(topStart = 11.dp, topEnd = 11.dp),
                accentFallback = colors.accent.copy(alpha = 0.35f),
                modifier = Modifier.fillMaxSize(),
            )
            if (!badgeText.isNullOrBlank()) {
                NamidaBlurryBadge(
                    text = badgeText,
                    colors = colors,
                    cornerRadius = 5.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(5.dp))
        Text(
            text = track.displayTitle,
            fontFamily = NamidaLexendFont,
            fontWeight = FontWeight.Medium,
            fontSize = 12.sp,
            color = colors.textLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Text(
            text = track.displayArtist,
            fontFamily = NamidaLexendFont,
            fontSize = 10.5.sp,
            color = colors.textSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
    }
}
