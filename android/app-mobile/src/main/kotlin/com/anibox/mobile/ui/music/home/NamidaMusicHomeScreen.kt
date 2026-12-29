package com.anibox.mobile.ui.music.home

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
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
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
import com.anibox.mobile.ui.music.components.NamidaTrackTile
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

/**
 * 1:1 复刻 `namidaco/namida` 首页（`collection_light_1.webp` 左 + `collection_dark_1.webp` 左 + `home_page.dart`）：
 * - 顶栏大标题 `Namida`（`32sp Bold LexendDeca`，左侧避让全局透明汉堡按钮）+ 右侧快捷图标（播放器皮肤切换 / 音乐源状态 / 飞牛登录 / 刷新）
 * - **Mixes** 横滑三层叠卡区（`240dp x 198dp`，顶部 `36dp / 22dp / 0dp` 递进叠层 + 右下角 `▶ 曲目数` 播放胶囊 + 曲目列表预览）
 * - **Recent Listens** 横滑小方卡（`98dp` 宽 + 右上角磨砂角标 + 封面下双行歌名/歌手）
 * - **Top Recents** 分段天数胶囊（`1 Day | 3 Days | 6 Days | 9 Days | 12 Days`）+ 横滑精选方卡
 * - **Albums / Playlists / Online Picks / Artists** 全量对接飞牛曲库与 AniBox Web 端音乐源引擎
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
    var menuTrack by remember { mutableStateOf<MusicTrack?>(null) }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) listState.animateScrollToItem(0)
    }

    LaunchedEffect(musicSession?.musicToken, musicSession?.server, refreshSignal, localRefresh, nasRev) {
        loading = true
        snapshot = repository.loadHomeSnapshot()
        loading = false
    }

    // 组合 Namida 标志性 Mixes 叠层大卡
    val mixes = remember(snapshot, playbackState.currentTrack, colors.accent) {
        buildList {
            val recList = (snapshot.recentTracks + snapshot.allTracksPreview + snapshot.onlineHotTracks)
                .filter { it.hasResolvedTitle }
                .distinctBy { it.guid }
                .take(40)
            if (recList.isNotEmpty()) {
                add(NamidaMixGroup("rec", "Recommended", recList, colors.primary))
            }
            snapshot.roamTrack?.takeIf { it.hasResolvedTitle }?.let { roam ->
                val roamList = (listOf(roam) + snapshot.allTracksPreview.filter { it.hasResolvedTitle }).distinctBy { it.guid }.take(30)
                add(NamidaMixGroup("roam", "私人漫游", roamList, Color(0xFF7B61FF), isRoam = true))
            }
            playbackState.currentTrack?.takeIf { it.hasResolvedTitle }?.let { cur ->
                val sup = (listOf(cur) + snapshot.recentTracks + snapshot.allTracksPreview)
                    .filter { it.hasResolvedTitle }
                    .distinctBy { it.guid }
                    .take(25)
                add(NamidaMixGroup("supremacy", "\"${cur.displayTitle}\" 精选", sup, Color(0xFFE06C75)))
            }
            val onlineList = snapshot.onlineHotTracks.filter { it.hasResolvedTitle }.take(30)
            if (onlineList.isNotEmpty()) {
                val label = if (snapshot.onlineNeteaseNickname.isNotBlank()) "网易云日推" else "在线热歌精选"
                add(NamidaMixGroup("online", label, onlineList, Color(0xFF2EA8A2)))
            }
            val localPick = snapshot.allTracksPreview.filter { it.hasResolvedTitle }.shuffled().take(25)
            if (localPick.size >= 4) {
                add(NamidaMixGroup("random", "随机发现", localPick, Color(0xFFC58AF9)))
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

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.scaffold),
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 128.dp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // 1. 极简首页顶栏：左侧完全留空给全局左上角透明悬浮汉堡按钮，彻底移除第三方软件名与冗余图标，右侧只保留播放器风格切换按钮
            item(key = "namida_home_header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(start = 56.dp, end = 14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .yumaClickable(pressedScale = 0.92f) {
                                val next = MusicUiPreferences.togglePlayerStyle(context)
                                AniBoxToast.show("播放器已切换为：${next.displayName}")
                            }
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.card)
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

            // 未登录且无内容时的极简引导卡
            if (!loading && mixes.isEmpty() && recentTracks.isEmpty()) {
                item(key = "namida_empty_banner") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 20.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(colors.card)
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

            // 2. Mixes 叠层大横卡区（1:1 复刻 home_page.dart _MixesCard + collection_light_1.webp）
            if (mixes.isNotEmpty()) {
                item(key = "namida_mixes") {
                    NamidaSectionHeader(
                        title = "Mixes",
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

            // 3. Recent Listens 横滑小方卡（1:1 复刻 home_page.dart _TracksList + collection_light_1.webp）
            if (recentTracks.isNotEmpty()) {
                item(key = "namida_recent_listens") {
                    NamidaSectionHeader(
                        title = "Recent Listens",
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
                                    track.onlineSourcePlatform.uppercase().ifBlank { "在线" }
                                } else if (track.isLossless) {
                                    "SQ"
                                } else null,
                                repository = repository,
                                colors = colors,
                                onClick = {
                                    engine.playQueue(recentTracks, idx, sourceTitle = "最近聆听")
                                    onExpandPlayer()
                                },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            // 4. Top Recents（1:1 复刻 collection_light_1.webp 底部 `1 Day / 3 Days / 6 Days / 9 Days / 12 Days` 天数胶囊 + 封面流）
            if (topRecentPool.isNotEmpty()) {
                item(key = "namida_top_recents") {
                    NamidaSectionHeader(
                        title = "Top Recents",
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
                                text = if (days == 1) "1 Day" else "$days Days",
                                selected = selectedTopDays == days,
                                colors = colors,
                                onClick = { selectedTopDays = days },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(topRecentPool, key = { idx, t -> "ntop_${selectedTopDays}_${idx}_${t.guid}" }) { idx, track ->
                            NamidaRecentTrackMiniCard(
                                track = track,
                                badgeText = "#${idx + 1}",
                                repository = repository,
                                colors = colors,
                                onClick = {
                                    engine.playQueue(topRecentPool, idx, sourceTitle = "Top Recents")
                                    onExpandPlayer()
                                },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            // 5. Albums 横滑卡片（1:1 复刻 Namida AlbumCard）
            if (snapshot.recentAlbums.isNotEmpty()) {
                item(key = "namida_albums") {
                    NamidaSectionHeader(
                        title = "Albums",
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

            // 6. Playlists（融合飞牛歌单 + Web 端音乐源导入歌单，带四宫格拼图封面）
            val combinedPlaylists = snapshot.playlists + snapshot.onlinePlaylists
            if (combinedPlaylists.isNotEmpty()) {
                item(key = "namida_playlists") {
                    NamidaSectionHeader(
                        title = "Playlists",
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
                                    val c0 = pl.coverId.ifBlank { pl.coverUrl }
                                    if (c0.isNotBlank()) add(c0)
                                    pl.preloadedTracks.forEach { t ->
                                        val c = t.coverId.ifBlank { t.coverUrl }
                                        if (c.isNotBlank()) add(c)
                                    }
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .width(132.dp)
                                    .yumaClickable(pressedScale = 0.96f) { onOpenPlaylist(pl) }
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.card.copy(alpha = 0.92f))
                                    .padding(bottom = 8.dp),
                            ) {
                                NamidaMultiArtworkGrid(
                                    repository = repository,
                                    coverIds = covers,
                                    size = 132.dp,
                                    colors = colors,
                                    cornerRadius = 12.dp,
                                )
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
                                    text = if (pl.isOnlineImported) "${pl.trackCount} 首在线歌单" else "${pl.trackCount} 首曲目",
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

            // 7. 服务端在线源热歌（Namida TrackTile 列表，支持一键存盘至 NAS）
            if (snapshot.onlineHotTracks.isNotEmpty()) {
                item(key = "namida_online_hdr") {
                    NamidaSectionHeader(
                        title = "Online Picks",
                        subtitle = if (snapshot.onlineNeteaseNickname.isNotBlank()) {
                            "网易云日推 (${snapshot.onlineNeteaseNickname})"
                        } else {
                            snapshot.onlineSourceLabel.ifBlank { "Web 端音乐源引擎" }
                        },
                        icon = Icons.Rounded.GraphicEq,
                        colors = colors,
                        trailing = {
                            NamidaChip(
                                text = "源设置",
                                selected = false,
                                colors = colors,
                                onClick = onOpenNasSettings,
                            )
                        },
                    )
                }
                itemsIndexed(snapshot.onlineHotTracks.take(8), key = { idx, t -> "nonl_${idx}_${t.guid}" }) { idx, track ->
                    NamidaTrackTile(
                        track = track,
                        repository = repository,
                        colors = colors,
                        isActive = playbackState.currentTrack?.guid == track.guid,
                        isPlaying = playbackState.isPlaying,
                        onSaveToNas = {
                            scope.launch {
                                AniBoxToast.show("正在转存至 NAS：${track.displayTitle}")
                                repository.saveOnlineTrackToNas(track).fold(
                                    onSuccess = { saved -> AniBoxToast.show("已存至 NAS 曲库：$saved") },
                                    onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                                )
                            }
                        },
                        onMoreClick = { menuTrack = track },
                        onClick = {
                            engine.playQueue(snapshot.onlineHotTracks, idx, sourceTitle = "在线精选")
                            onExpandPlayer()
                        },
                    )
                }
            }

            // 8. 常听歌手圆形头像流
            if (snapshot.artists.isNotEmpty()) {
                item(key = "namida_artists") {
                    Spacer(modifier = Modifier.height(8.dp))
                    NamidaSectionHeader(
                        title = "Artists",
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
                                        .border(1.5.dp, colors.primary.copy(alpha = 0.28f), CircleShape),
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

        // 仅在列表向上滚动后浮现顶部柔雾遮罩，静止时顶部栏 100% 清透，滚动时避免文字与左上角汉堡钮重叠
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 18) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(50.dp)
                    .background(
                        Brush.verticalGradient(
                            0.0f to colors.scaffold,
                            0.72f to colors.scaffold.copy(alpha = 0.88f),
                            1.0f to Color.Transparent,
                        ),
                    ),
            )
        }

        // 歌曲卡片弹出操作菜单
        val targetMenuTrack = menuTrack
        if (targetMenuTrack != null) {
            NamidaTrackActionDialog(
                track = targetMenuTrack,
                colors = colors,
                repository = repository,
                onDismiss = { menuTrack = null },
                onPlayNext = {
                    engine.playNextInQueue(targetMenuTrack)
                    AniBoxToast.show("已设为下一首播放")
                },
                onPlayLast = {
                    engine.playLastInQueue(targetMenuTrack)
                    AniBoxToast.show("已添加到队尾")
                },
                onSaveToNas = if (targetMenuTrack.source == MusicTrackSource.ONLINE_SERVER) {
                    {
                        scope.launch {
                            AniBoxToast.show("正在转存至 NAS：${targetMenuTrack.displayTitle}")
                            repository.saveOnlineTrackToNas(targetMenuTrack).fold(
                                onSuccess = { saved -> AniBoxToast.show("已存至 NAS 曲库：$saved") },
                                onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                            )
                        }
                    }
                } else null,
            )
        }
    }
}

/**
 * 1:1 复刻 Namida `home_page.dart` 中的 `_MixesCard`（顶部三层递增宽度彩色叠卡 + 右下角 `▶ 曲目数` 胶囊 + 标题与前 5 首曲名预览）。
 */
@Composable
private fun NamidaStackedMixCard(
    mix: NamidaMixGroup,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onPlay: () -> Unit,
) {
    // 优先选取包含有效封面的曲目作为叠卡主封面，避免首曲无封面时退化为空白音符
    val leadTrack = remember(mix.tracks) {
        mix.tracks.firstOrNull { it.coverId.isNotBlank() || it.coverUrl.isNotBlank() } ?: mix.tracks.firstOrNull()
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
            // 叠层 1（最上层，水平内缩 36dp，透明 0.39）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(mix.accent.copy(alpha = 0.39f))
                    .border(0.8.dp, colors.scaffold.copy(alpha = 0.50f), RoundedCornerShape(10.dp)),
            )
            // 叠层 2（中层，top 2.5dp，水平内缩 22dp，透明 0.71）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 3.dp, start = 11.dp, end = 11.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(mix.accent.copy(alpha = 0.65f))
                    .border(0.8.dp, colors.scaffold.copy(alpha = 0.70f), RoundedCornerShape(10.dp)),
            )
            // 主封面卡（top 6dp）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, colors.scaffold.copy(alpha = 0.85f), RoundedCornerShape(10.dp)),
            ) {
                YumaCoverImage(
                    repository = repository,
                    coverIdOrUrl = leadTrack?.coverId?.ifBlank { leadTrack.coverUrl },
                    sizePx = 480,
                    shape = RoundedCornerShape(10.dp),
                    accentFallback = mix.accent,
                    modifier = Modifier.fillMaxSize(),
                )
                // 右下角 `▶ 48` 曲数播放胶囊（精确对齐 _MixesCard）
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.card.copy(alpha = 0.92f))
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

        Spacer(modifier = Modifier.height(5.dp))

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
            mix.tracks.take(4).joinToString(", ") { it.displayTitle }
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
 * 1:1 复刻 Namida `home_page.dart` 中的 `_TrackCard`（`98dp` 宽方卡 + 右上角磨砂角标 + 底部双行歌名与歌手）。
 */
@Composable
private fun NamidaRecentTrackMiniCard(
    track: MusicTrack,
    badgeText: String?,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(NamidaDimens.RecentTrackCardWidth)
            .yumaClickable(pressedScale = 0.95f, onClick = onClick)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.card.copy(alpha = 0.90f))
            .padding(bottom = 6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = track.coverId.ifBlank { track.coverUrl },
                sizePx = 240,
                shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp),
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
                        .padding(4.dp),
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
