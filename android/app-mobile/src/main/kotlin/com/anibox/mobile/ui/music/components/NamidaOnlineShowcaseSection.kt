package com.anibox.mobile.ui.music.components

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicHomeSnapshot
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicRepository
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
 * 音乐媒体库（曲库）内的「在线音乐源」聚合推荐区块：
 * - 分区头含在线来源副标题、「播放全部」与「源设置」快捷胶囊；
 * - 支持多榜单胶囊平滑动画切换（每日推荐 / 华语热歌 / 飙升热榜 / 动漫原声 / 欧美精选）；
 * - 横滑高清封面玻璃方卡，附中文平台角标、悬浮一键播放与一键转存至 NAS 曲库。
 */
@Composable
fun NamidaOnlineShowcaseSection(
    snapshot: MusicHomeSnapshot,
    activeTrackGuid: String?,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onPlayQueue: (tracks: List<MusicTrack>, startIndex: Int, sourceTitle: String) -> Unit,
    onSaveToNas: (MusicTrack) -> Unit,
    onOpenSourceSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedOnlineTab by remember { mutableStateOf(MusicOnlineFeedTab.DAILY) }
    var onlineChannelLoading by remember { mutableStateOf(false) }
    val onlineChannelCache = remember { mutableStateMapOf<MusicOnlineFeedTab, List<MusicTrack>>() }

    LaunchedEffect(snapshot.onlineHotTracks) {
        if (snapshot.onlineHotTracks.isNotEmpty()) {
            onlineChannelCache[MusicOnlineFeedTab.DAILY] = snapshot.onlineHotTracks
        } else {
            onlineChannelCache.remove(MusicOnlineFeedTab.DAILY)
        }
    }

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
            ?: if (selectedOnlineTab == MusicOnlineFeedTab.DAILY) snapshot.onlineHotTracks else emptyList()
    }

    val onlineSub = when {
        snapshot.onlineNeteaseNickname.isNotBlank() -> "网易云 ${snapshot.onlineNeteaseNickname}"
        snapshot.onlineSourceLabel.isNotBlank() -> snapshot.onlineSourceLabel
        else -> "服务端多平台聚合音源"
    }

    Column(modifier = modifier.fillMaxWidth()) {
        NamidaSectionHeader(
            title = "在线音乐源",
            subtitle = onlineSub,
            icon = Icons.Rounded.GraphicEq,
            colors = colors,
            trailing = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (activeOnlineTracks.isNotEmpty()) {
                        NamidaChip(
                            text = "播放全部",
                            selected = true,
                            leadingIcon = Icons.Rounded.PlayArrow,
                            colors = colors,
                            onClick = {
                                onPlayQueue(
                                    activeOnlineTracks,
                                    0,
                                    "在线源 ${selectedOnlineTab.label}",
                                )
                            },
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

        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(MusicOnlineFeedTab.entries) { tab ->
                NamidaChip(
                    text = tab.label,
                    selected = selectedOnlineTab == tab,
                    colors = colors,
                    onClick = { selectedOnlineTab = tab },
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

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
                                isActive = activeTrackGuid == track.guid,
                                repository = repository,
                                colors = colors,
                                onPlay = { onPlayQueue(list, idx, "在线源 ${tab.label}") },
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
                            text = "暂无「${tab.label}」在线推荐，请稍后重试或切换其他榜单",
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
