package com.anibox.mobile.ui.music.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicHomeSnapshot
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.music.theme.MusicOnlineFeedSource
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable

enum class MusicOnlineFeedTab(val label: String, val queryKeyword: String?) {
    DAILY("每日推荐", null),
    MANDOPOP("华语热歌", "华语流行热歌"),
    TRENDING("飙升热榜", "抖音热歌流行"),
    ANIME("动漫原声", "动漫主题曲"),
    WESTERN("欧美精选", "欧美流行热歌"),
}

fun musicPlatformZhLabel(raw: String): String = when (raw.trim().lowercase()) {
    "netease", "wy" -> "网易云"
    "tencent", "qq", "tx" -> "QQ音乐"
    "kugou", "kg" -> "酷狗"
    "kuwo", "kw" -> "酷我"
    "migu", "mg" -> "咪咕"
    else -> "在线"
}

fun resolveTrackCoverForUi(track: MusicTrack?): String? {
    if (track == null) return null
    return if (track.source == MusicTrackSource.ONLINE_SERVER) {
        track.coverUrl.ifBlank { track.coverId }.ifBlank { null }
    } else {
        track.coverId.ifBlank { track.coverUrl }.ifBlank { null }
    }
}

/**
 * 媒体库（曲库）内的「在线音乐源」状态操作条：
 * 承载「在线音乐源 + 账号/来源副标题 + 播放全部 + 源设置」，从音乐首页独立迁入曲库统一管理。
 */
@Composable
fun NamidaOnlineSourceBanner(
    snapshot: MusicHomeSnapshot,
    colors: NamidaColorScheme,
    onPlayAll: () -> Unit,
    onOpenSourceSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
        modifier = modifier,
        trailing = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (snapshot.onlineHotTracks.isNotEmpty()) {
                    NamidaChip(
                        text = "播放全部",
                        selected = true,
                        leadingIcon = Icons.Rounded.PlayArrow,
                        colors = colors,
                        onClick = onPlayAll,
                    )
                }
                NamidaChip(
                    text = "源设置",
                    selected = false,
                    colors = colors,
                    onClick = onOpenSourceSettings,
                )
            }
        },
    )
}

/**
 * 音乐首页保留的「每日推荐 / 多榜单」横滑大封面推荐区：
 * - 顶部保留「每日推荐 / 华语热歌 / 飙升热榜 / 动漫原声 / 欧美精选」胶囊；
 * - 左侧固定提供音乐软件源切换胶囊（网易云 / QQ音乐 / 酷狗 / 酷我 / 咪咕 / 全平台），点按展开流畅切换并持久化记忆；
 * - 每个「软件源 × 榜单」组合独立缓存，切源切榜均走 L1-L4 封面补全管线并带平滑动画过渡。
 */
@Composable
fun NamidaOnlineFeedSection(
    snapshot: MusicHomeSnapshot,
    activeTrackGuid: String?,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onPlayQueue: (tracks: List<MusicTrack>, startIndex: Int, sourceTitle: String) -> Unit,
    onSaveToNas: (MusicTrack) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val uiSettings by MusicUiPreferences.settings.collectAsState()
    val selectedSource = uiSettings.onlineFeedSource

    var selectedOnlineTab by remember { mutableStateOf(MusicOnlineFeedTab.DAILY) }
    var sourcePickerExpanded by remember { mutableStateOf(false) }
    var onlineChannelLoading by remember { mutableStateOf(false) }
    val feedCache = remember { mutableStateMapOf<Pair<MusicOnlineFeedSource, MusicOnlineFeedTab>, List<MusicTrack>>() }

    val cacheKey = selectedSource to selectedOnlineTab

    // 网易云默认日推直接复用首页快照结果，零额外等待
    LaunchedEffect(snapshot.onlineHotTracks) {
        if (snapshot.onlineHotTracks.isNotEmpty()) {
            feedCache[MusicOnlineFeedSource.NETEASE to MusicOnlineFeedTab.DAILY] = snapshot.onlineHotTracks
        } else {
            feedCache.remove(MusicOnlineFeedSource.NETEASE to MusicOnlineFeedTab.DAILY)
        }
    }

    // 切换软件源或榜单时按需拉取并缓存（单平台自动纯净过滤 + 高清封面补全）
    LaunchedEffect(selectedSource, selectedOnlineTab, snapshot.onlineSourceReady) {
        if (!snapshot.onlineSourceReady) return@LaunchedEffect
        val key = selectedSource to selectedOnlineTab
        if (feedCache[key]?.isNotEmpty() == true) return@LaunchedEffect
        onlineChannelLoading = true
        val fetched = if (selectedOnlineTab == MusicOnlineFeedTab.DAILY) {
            repository.loadOnlineDailyBySource(source = selectedSource.id, count = 16).getOrDefault(emptyList())
        } else {
            val kw = selectedOnlineTab.queryKeyword ?: "华语流行热歌"
            repository.loadOnlineChannel(keyword = kw, source = selectedSource.id, count = 16).getOrDefault(emptyList())
        }
        if (fetched.isNotEmpty()) {
            feedCache[key] = fetched
        }
        onlineChannelLoading = false
    }

    val activeOnlineTracks = remember(selectedSource, selectedOnlineTab, snapshot.onlineHotTracks, feedCache.size) {
        feedCache[cacheKey]
            ?: if (selectedSource == MusicOnlineFeedSource.NETEASE && selectedOnlineTab == MusicOnlineFeedTab.DAILY) {
                snapshot.onlineHotTracks
            } else {
                emptyList()
            }
    }

    val arrowRotation by animateFloatAsState(
        targetValue = if (sourcePickerExpanded) 180f else 0f,
        animationSpec = tween(200),
        label = "sourcePickerArrow",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        // 榜单胶囊行：首位为软件源切换胶囊，右侧原封不动保留「每日推荐 / 华语热歌 / 飙升热榜 / 动漫原声 / 欧美精选」
        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item(key = "source_switcher_pill") {
                val pillShape = RoundedCornerShape(10.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .yumaClickable(pressedScale = 0.94f) {
                            sourcePickerExpanded = !sourcePickerExpanded
                        }
                        .clip(pillShape)
                        .background(
                            if (sourcePickerExpanded) colors.primary.copy(alpha = 0.16f) else colors.cardElevated,
                        )
                        .border(
                            width = if (sourcePickerExpanded) 1.dp else 0.8.dp,
                            color = if (sourcePickerExpanded) colors.primary.copy(alpha = 0.65f) else colors.glassBorder,
                            shape = pillShape,
                        )
                        .padding(horizontal = 11.dp, vertical = 7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = "切换软件源",
                        tint = colors.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = selectedSource.label,
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.5.sp,
                        color = colors.primary,
                        maxLines = 1,
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier
                            .size(15.dp)
                            .rotate(arrowRotation),
                    )
                }
            }

            items(MusicOnlineFeedTab.entries) { tab ->
                NamidaChip(
                    text = tab.label,
                    selected = selectedOnlineTab == tab,
                    colors = colors,
                    onClick = { selectedOnlineTab = tab },
                )
            }
        }

        // 平滑展开的音乐软件源选择条（网易云 / QQ音乐 / 酷狗 / 酷我 / 咪咕 / 全平台）
        AnimatedVisibility(
            visible = sourcePickerExpanded,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
        ) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(MusicOnlineFeedSource.entries) { src ->
                    val chosen = src == selectedSource
                    NamidaChip(
                        text = src.label,
                        selected = chosen,
                        leadingIcon = if (chosen) Icons.Rounded.Check else null,
                        colors = colors,
                        onClick = {
                            MusicUiPreferences.setOnlineFeedSource(context, src)
                            sourcePickerExpanded = false
                        },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        AnimatedContent(
            targetState = Triple(cacheKey, onlineChannelLoading, activeOnlineTracks),
            transitionSpec = {
                (fadeIn(tween(220)) + slideInHorizontally(tween(240)) { it / 10 }) togetherWith
                    (fadeOut(tween(170)) + slideOutHorizontally(tween(180)) { -it / 10 })
            },
            label = "onlineFeedSwitch",
        ) { (keyPair, isChanLoading, list) ->
            val (srcObj, tab) = keyPair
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
                        itemsIndexed(
                            list.take(16),
                            key = { idx, t -> "onl_${srcObj.id}_${tab.name}_${idx}_${t.guid}" },
                        ) { idx, track ->
                            NamidaOnlineShowcaseCard(
                                track = track,
                                isActive = activeTrackGuid == track.guid,
                                repository = repository,
                                colors = colors,
                                onPlay = { onPlayQueue(list, idx, "${srcObj.label} ${tab.label}") },
                                onSaveToNas = { onSaveToNas(track) },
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
                            text = "暂无「${srcObj.label}」${tab.label}推荐，请切换其他软件源或榜单",
                            fontFamily = NamidaLexendFont,
                            fontSize = 12.5.sp,
                            color = colors.textSmall,
                        )
                    }
                }
            }
        }
    }
}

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
