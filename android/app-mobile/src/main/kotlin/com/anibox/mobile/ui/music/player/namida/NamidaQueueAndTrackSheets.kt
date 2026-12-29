package com.anibox.mobile.ui.music.player.namida

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.PlaylistRemove
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.music.playback.MusicPlaybackState
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.components.YumaPlayingWaveIndicator
import com.anibox.mobile.ui.music.components.formatMusicDuration
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaDimens
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable

/**
 * 1:1 复刻 Namida 播放器上滑队列面板（`miniplayer_base.dart` Queue 视图）：
 * - 顶部柔和渐变头（队列数量 + 打乱/清空/收起）
 * - 列表项：已播曲目 `0.45f` 柔和淡化，当前曲目主色高亮卡，支持点击切歌、上下调序、移除
 */
@Composable
fun NamidaPlayerQueueSheet(
    state: MusicPlaybackState,
    colors: NamidaColorScheme,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler { onClose() }

    val listState = rememberLazyListState()
    var reorderIdx by remember { mutableIntStateOf(-1) }

    LaunchedEffect(state.currentIndex) {
        if (state.currentIndex in state.queue.indices) {
            listState.scrollToItem((state.currentIndex - 1).coerceAtLeast(0))
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.scaffold)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 队列顶部操作栏
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(listOf(colors.primary.copy(alpha = 0.14f), Color.Transparent)),
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .yumaClickable(pressedScale = 0.90f, onClick = onClose)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.KeyboardArrowDown, "收起队列", tint = colors.onSurface, modifier = Modifier.size(26.dp))
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                Text(
                    text = state.queueSourceTitle.ifBlank { "当前播放队列" },
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = colors.textLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "第 ${(state.currentIndex + 1).coerceAtLeast(1)} / ${state.queue.size} 首",
                    fontFamily = NamidaLexendFont,
                    fontSize = 12.sp,
                    color = colors.textSmall,
                )
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .yumaClickable {
                        engine.shuffleRemainingQueue()
                        AniBoxToast.show("已打乱后续队列")
                    }
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Shuffle, "随机队列", tint = colors.iconTinted, modifier = Modifier.size(20.dp))
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .yumaClickable {
                        engine.clearUpNext()
                        AniBoxToast.show("已清空后续待播")
                    }
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.DeleteOutline, "清空后续", tint = colors.icon, modifier = Modifier.size(20.dp))
            }
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            itemsIndexed(state.queue, key = { i, t -> "nq_${i}_${t.guid}" }) { idx, item ->
                val isCurrent = idx == state.currentIndex
                val isPlayed = idx < state.currentIndex
                val rowShape = RoundedCornerShape(12.dp)
                val bg = when {
                    isCurrent -> colors.primary.copy(alpha = if (colors.isDark) 0.34f else 0.24f)
                    else -> colors.card.copy(alpha = if (isPlayed) 0.45f else 0.85f)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .yumaClickable(pressedScale = 0.985f) { engine.jumpToQueueIndex(idx) }
                        .clip(rowShape)
                        .background(bg, rowShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        YumaCoverImage(
                            repository = repository,
                            coverIdOrUrl = if (item.source == MusicTrackSource.ONLINE_SERVER) {
                                item.coverUrl.ifBlank { item.coverId }
                            } else {
                                item.coverId.ifBlank { item.coverUrl }
                            },
                            sizePx = 160,
                            shape = RoundedCornerShape(9.dp),
                            accentFallback = colors.accent.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (isCurrent) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(Color.Black.copy(alpha = 0.42f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                YumaPlayingWaveIndicator(isPlaying = state.isPlaying, color = Color.White)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.displayTitle,
                            fontFamily = NamidaLexendFont,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 14.sp,
                            color = colors.textLarge.copy(alpha = if (isPlayed) 0.52f else 1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val meta = buildString {
                            append(item.displayArtist)
                            if (item.durationMs > 0L) {
                                if (isNotEmpty()) append("  ")
                                append(formatMusicDuration(item.durationMs))
                            }
                        }
                        Text(
                            text = meta,
                            fontFamily = NamidaLexendFont,
                            fontSize = 11.5.sp,
                            color = colors.textSmall.copy(alpha = if (isPlayed) 0.48f else 0.90f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (reorderIdx == idx) {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .yumaClickable(enabled = idx > 0) {
                                        engine.moveQueueItem(idx, idx - 1)
                                        reorderIdx = idx - 1
                                    }
                                    .clip(CircleShape)
                                    .background(colors.scaffold),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.ArrowUpward, "上移", tint = colors.iconTinted, modifier = Modifier.size(16.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .yumaClickable(enabled = idx < state.queue.lastIndex) {
                                        engine.moveQueueItem(idx, idx + 1)
                                        reorderIdx = idx + 1
                                    }
                                    .clip(CircleShape)
                                    .background(colors.scaffold),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.ArrowDownward, "下移", tint = colors.iconTinted, modifier = Modifier.size(16.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .yumaClickable { engine.removeQueueItem(idx) }
                                    .clip(CircleShape)
                                    .background(Color(0x28E5484D)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.Close, "移出", tint = Color(0xFFE5484D), modifier = Modifier.size(15.dp))
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .yumaClickable { reorderIdx = idx }
                                .clip(CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.DragHandle, "排序", tint = colors.icon.copy(alpha = 0.60f), modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}

/**
 * 1:1 复刻 Namida `collection_light_3.webp` 右侧居中圆角卡片菜单（`NamidaTrackActionDialog`）：
 * - 顶部圆角封面 + 歌名 / 歌手 / 专辑
 * - 清晰功能列表（切换 YumaPlayer 播放器 / 存至 NAS / 声音与均衡 / 复制信息 / 音轨规格）
 * - 底部快捷图标行与 `下一首播放 | 队尾播放` 标志性双栏分割操作条
 */
@Composable
fun NamidaTrackActionDialog(
    track: MusicTrack?,
    colors: NamidaColorScheme,
    repository: MusicRepository,
    onDismiss: () -> Unit,
    onPlayNext: () -> Unit,
    onPlayLast: () -> Unit,
    visualizerStyleLabel: String? = null,
    onCycleVisualizerStyle: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onOpenSoundControl: (() -> Unit)? = null,
    notificationStyleLabel: String? = null,
    onOpenAudioOutput: (() -> Unit)? = null,
    onSwitchPlayerStyle: (() -> Unit)? = null,
    onSaveToNas: (() -> Unit)? = null,
    onGoToAlbum: (() -> Unit)? = null,
    onGoToArtist: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    val dialogShape = RoundedCornerShape(NamidaDimens.DialogRadius)
    // 缓存最后一次非空曲目，保证退出缩回动画期间内容不瞬间空白闪烁
    var lastTrack by remember { mutableStateOf(track) }
    if (track != null) lastTrack = track
    val visible = track != null
    val shown = lastTrack

    if (visible) {
        BackHandler(onBack = onDismiss)
    }

    AnimatedVisibility(
        visible = visible && shown != null,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(170)),
    ) {
        val activeTrack = shown ?: return@AnimatedVisibility
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.46f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .padding(horizontal = 26.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .animateEnterExit(
                        enter = scaleIn(
                            initialScale = 0.88f,
                            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
                        ) + fadeIn(tween(180)),
                        exit = scaleOut(
                            targetScale = 0.92f,
                            animationSpec = tween(160),
                        ) + fadeOut(tween(150)),
                    )
                    .fillMaxWidth()
                    .clip(dialogShape)
                    .background(colors.dialogBackground, dialogShape)
                    .border(0.9.dp, colors.glassBorder, dialogShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                // 顶部歌曲卡片头
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    YumaCoverImage(
                        repository = repository,
                        coverIdOrUrl = if (activeTrack.source == MusicTrackSource.ONLINE_SERVER) {
                            activeTrack.coverUrl.ifBlank { activeTrack.coverId }
                        } else {
                            activeTrack.coverId.ifBlank { activeTrack.coverUrl }
                        },
                        sizePx = 220,
                        shape = RoundedCornerShape(10.dp),
                        accentFallback = colors.accent.copy(alpha = 0.35f),
                        modifier = Modifier.size(54.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeTrack.displayTitle,
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = colors.textLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (activeTrack.displayArtist.isNotBlank()) {
                            Text(
                                text = activeTrack.displayArtist,
                                fontFamily = NamidaLexendFont,
                                fontSize = 12.5.sp,
                                color = colors.textMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (activeTrack.album.isNotBlank()) {
                            Text(
                                text = activeTrack.album,
                                fontFamily = NamidaLexendFont,
                                fontSize = 11.5.sp,
                                color = colors.textSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                HorizontalDivider(color = colors.divider.copy(alpha = 0.35f), thickness = 0.6.dp)

                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    if (onAddToPlaylist != null) {
                        NamidaDialogActionRow(
                            icon = Icons.Rounded.PlaylistAdd,
                            title = "收藏到歌单",
                            subtitle = "添加到我喜欢的或自建歌单",
                            colors = colors,
                            onClick = { onDismiss(); onAddToPlaylist() },
                        )
                    }
                    if (onRemoveFromPlaylist != null) {
                        NamidaDialogActionRow(
                            icon = Icons.Rounded.PlaylistRemove,
                            title = "从当前歌单移出",
                            subtitle = "仅从本歌单移除，不删除曲库文件",
                            colors = colors,
                            onClick = { onDismiss(); onRemoveFromPlaylist() },
                        )
                    }
                    if (onGoToAlbum != null && activeTrack.album.isNotBlank()) {
                        NamidaDialogActionRow(
                            icon = Icons.Rounded.Album,
                            title = "前往专辑",
                            subtitle = activeTrack.album,
                            colors = colors,
                            onClick = { onDismiss(); onGoToAlbum() },
                        )
                    }
                    if (onGoToArtist != null && activeTrack.displayArtist.isNotBlank()) {
                        NamidaDialogActionRow(
                            icon = Icons.Rounded.Person,
                            title = "前往歌手",
                            subtitle = activeTrack.displayArtist,
                            colors = colors,
                            onClick = { onDismiss(); onGoToArtist() },
                        )
                    }
                    if (onSaveToNas != null && activeTrack.source == MusicTrackSource.ONLINE_SERVER) {
                        NamidaDialogActionRow(
                            icon = Icons.Rounded.Download,
                            title = "转存至 NAS 曲库",
                            subtitle = "下载音频、封面与歌词到本地曲库",
                            colors = colors,
                            onClick = { onDismiss(); onSaveToNas() },
                        )
                    }
                    if (onCycleVisualizerStyle != null && !visualizerStyleLabel.isNullOrBlank()) {
                        NamidaDialogActionRow(
                            icon = Icons.Rounded.AutoAwesome,
                            title = "封面外圈动效",
                            subtitle = "当前：$visualizerStyleLabel（点按切换）",
                            colors = colors,
                            onClick = onCycleVisualizerStyle,
                        )
                    }
                    if (onSwitchPlayerStyle != null) {
                        NamidaDialogActionRow(
                            icon = Icons.Rounded.SwapHoriz,
                            title = "切换为 YumaPlayer 播放器",
                            subtitle = "两套完整播放器随时一键切换",
                            colors = colors,
                            onClick = { onDismiss(); onSwitchPlayerStyle() },
                        )
                    }
                    if (onOpenSoundControl != null) {
                        NamidaDialogActionRow(
                            icon = Icons.Rounded.GraphicEq,
                            title = "声音与均衡器",
                            subtitle = "倍速、音调、10 段均衡与睡眠定时",
                            colors = colors,
                            onClick = { onDismiss(); onOpenSoundControl() },
                        )
                    }
                    if (onOpenAudioOutput != null) {
                        NamidaDialogActionRow(
                            icon = Icons.Rounded.Headphones,
                            title = "播放设备与通知栏样式",
                            subtitle = notificationStyleLabel?.let { "当前通知栏：$it（切换设备与皮肤）" }
                                ?: "切换扬声器、蓝牙耳机与通知栏样式",
                            colors = colors,
                            onClick = { onDismiss(); onOpenAudioOutput() },
                        )
                    }
                    val specInfo = if (activeTrack.source == MusicTrackSource.ONLINE_SERVER) {
                        val plat = when (activeTrack.onlineSourcePlatform.trim().lowercase()) {
                            "netease", "wy" -> "网易云"
                            "tencent", "qq", "tx" -> "QQ音乐"
                            "kugou", "kg" -> "酷狗"
                            "kuwo", "kw" -> "酷我"
                            "migu", "mg" -> "咪咕"
                            else -> "在线"
                        }
                        "在线音乐源（$plat）"
                    } else {
                        activeTrack.audioSpec.qualityBadge().ifBlank { "飞牛本地音频流" }
                    }
                    NamidaDialogActionRow(
                        icon = Icons.Rounded.Info,
                        title = "音轨规格",
                        subtitle = specInfo,
                        colors = colors,
                        onClick = {
                            clipboard.setText(AnnotatedString("${activeTrack.displayTitle} - ${activeTrack.displayArtist} ($specInfo)"))
                            AniBoxToast.show("已复制曲目与音轨信息")
                            onDismiss()
                        },
                    )
                }

                // 底部快捷圆图标栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NamidaDialogMiniIcon(Icons.Rounded.ContentCopy, "复制", colors) {
                        clipboard.setText(AnnotatedString("${activeTrack.displayTitle} - ${activeTrack.displayArtist}"))
                        AniBoxToast.show("已复制歌曲名")
                        onDismiss()
                    }
                    if (onOpenSoundControl != null) {
                        NamidaDialogMiniIcon(Icons.Rounded.Bedtime, "定时", colors) {
                            onDismiss()
                            onOpenSoundControl()
                        }
                    }
                    if (onSwitchPlayerStyle != null) {
                        NamidaDialogMiniIcon(Icons.Rounded.SwapHoriz, "换皮肤", colors) {
                            onDismiss()
                            onSwitchPlayerStyle()
                        }
                    }
                }

                HorizontalDivider(color = colors.divider.copy(alpha = 0.35f), thickness = 0.6.dp)

                // 底栏：下一首播放 | 队尾播放
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clickable {
                                onDismiss()
                                onPlayNext()
                            },
                    ) {
                        Icon(Icons.Rounded.SkipNext, null, tint = colors.iconTinted, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("下一首播放", fontFamily = NamidaLexendFont, fontWeight = FontWeight.Medium, fontSize = 13.sp, color = colors.textLarge)
                    }
                    Box(
                        modifier = Modifier
                            .width(0.8.dp)
                            .height(24.dp)
                            .background(colors.divider.copy(alpha = 0.45f)),
                    )
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clickable {
                                onDismiss()
                                onPlayLast()
                            },
                    ) {
                        Icon(Icons.Rounded.PlaylistPlay, null, tint = colors.iconTinted, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("队尾播放", fontFamily = NamidaLexendFont, fontWeight = FontWeight.Medium, fontSize = 13.sp, color = colors.textLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun NamidaDialogActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Icon(icon, null, tint = colors.iconTinted, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontFamily = NamidaLexendFont,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                color = colors.textLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontFamily = NamidaLexendFont,
                    fontSize = 11.5.sp,
                    color = colors.textSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun NamidaDialogMiniIcon(
    icon: ImageVector,
    label: String,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .yumaClickable(pressedScale = 0.88f, onClick = onClick)
            .clip(CircleShape)
            .background(colors.card),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = colors.iconTinted, modifier = Modifier.size(18.dp))
    }
}
