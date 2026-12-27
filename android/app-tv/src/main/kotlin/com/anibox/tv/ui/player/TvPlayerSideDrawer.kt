package com.anibox.tv.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnTrackItem
import com.anibox.core.model.MpvMediaStats
import com.anibox.core.model.ShaderPreset
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.core.player.PlayerUiState
import com.anibox.tv.data.TvDanmakuPrefs
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.theme.TvThemeTokens
import java.util.Locale

enum class TvPlayerDrawerTab(val label: String) {
    EPISODES("选集"),
    TRACKS("音轨与字幕"),
    PLAYBACK("画面与内核"),
    DANMAKU("弹幕"),
    STATS("参数"),
}

/**
 * 大屏右侧半透明毛玻璃播放器抽屉（选集 / 音轨与外挂字幕 / 画面倍速与双引擎 / 弹幕样式 / 实时媒体参数）。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvPlayerSideDrawer(
    visible: Boolean,
    initialTab: TvPlayerDrawerTab,
    episodes: List<FnEpisode>,
    currentEpisodeGuid: String,
    nasSubtitles: List<FnTrackItem>,
    playerState: PlayerUiState,
    danmakuPrefs: TvDanmakuPrefs,
    mediaStats: MpvMediaStats,
    onSelectEpisode: (FnEpisode) -> Unit,
    onSelectAudio: (Int) -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
    onLoadNasSubtitle: (FnTrackItem) -> Unit,
    onSelectSpeed: (Double) -> Unit,
    onSelectAspect: (VideoAspectMode) -> Unit,
    onSelectEngine: (PlaybackEngineMode) -> Unit,
    onSelectShader: (ShaderPreset) -> Unit,
    onUpdateDanmaku: ((TvDanmakuPrefs) -> TvDanmakuPrefs) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    var tab by remember(initialTab, visible) { mutableStateOf(initialTab) }
    val tabFocus = remember { FocusRequester() }

    LaunchedEffect(visible) {
        if (visible) {
            runCatching { tabFocus.requestFocus() }
        }
    }

    val availableTabs = remember(episodes.isNotEmpty()) {
        if (episodes.isNotEmpty()) TvPlayerDrawerTab.entries else TvPlayerDrawerTab.entries.filter { it != TvPlayerDrawerTab.EPISODES }
    }
    if (tab == TvPlayerDrawerTab.EPISODES && episodes.isEmpty()) {
        tab = TvPlayerDrawerTab.TRACKS
    }

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            Column(
                modifier = Modifier
                    .width(440.dp)
                    .fillMaxHeight()
                    .background(Color(0xF00B0F1A))
                    .border(1.dp, palette.glassBorder)
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // 顶部抽屉分类切换
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(tabFocus)
                        .focusRestorer()
                        .focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    availableTabs.forEach { t ->
                        TvActionPill(
                            onClick = { tab = t },
                            selected = tab == t,
                            horizontalPadding = 11.dp,
                            verticalPadding = 7.dp,
                        ) { _, fg ->
                            Text(t.label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (tab) {
                        TvPlayerDrawerTab.EPISODES -> {
                            itemsIndexed(episodes, key = { _, ep -> "dep_${ep.guid}" }) { idx, ep ->
                                val active = ep.guid == currentEpisodeGuid
                                DrawerOptionCard(
                                    title = if (ep.episodeNumber > 0) "第 ${ep.episodeNumber} 集  ${ep.title}" else "${idx + 1}  ${ep.title}",
                                    subtitle = if (ep.watched) "已看完" else if (ep.watchedSec > 10.0) "已观看 ${formatClock(ep.watchedSec)}" else "",
                                    selected = active,
                                    onClick = { onSelectEpisode(ep) },
                                )
                            }
                        }

                        TvPlayerDrawerTab.TRACKS -> {
                            item { DrawerSectionTitle("音轨") }
                            if (playerState.audioTracks.isEmpty()) {
                                item { Text("暂无可选音轨", color = palette.textMuted, fontSize = 13.sp) }
                            } else {
                                items(playerState.audioTracks, key = { "aid_${it.id}" }) { tr ->
                                    DrawerOptionCard(
                                        title = tr.displayLabel,
                                        subtitle = tr.codec.uppercase(),
                                        selected = tr.id == playerState.currentAid,
                                        onClick = { onSelectAudio(tr.id) },
                                    )
                                }
                            }

                            item { DrawerSectionTitle("内嵌与当前字幕") }
                            item {
                                DrawerOptionCard(
                                    title = "关闭字幕",
                                    selected = playerState.currentSid <= 0,
                                    onClick = { onSelectSubtitle(null) },
                                )
                            }
                            items(playerState.subtitleTracks, key = { "sid_${it.id}" }) { tr ->
                                DrawerOptionCard(
                                    title = tr.displayLabel,
                                    subtitle = tr.codec.uppercase(),
                                    selected = tr.id == playerState.currentSid,
                                    onClick = { onSelectSubtitle(tr.id) },
                                )
                            }

                            if (nasSubtitles.isNotEmpty()) {
                                item { DrawerSectionTitle("飞牛 NAS 外挂字幕（点击下载挂载）") }
                                items(nasSubtitles, key = { "nas_sub_${it.guid}" }) { sub ->
                                    DrawerOptionCard(
                                        title = sub.title,
                                        subtitle = listOf(sub.language, sub.codec).filter { it.isNotBlank() }.joinToString("  "),
                                        selected = false,
                                        onClick = { onLoadNasSubtitle(sub) },
                                    )
                                }
                            }
                        }

                        TvPlayerDrawerTab.PLAYBACK -> {
                            item { DrawerSectionTitle("播放倍速") }
                            item {
                                OptionPillGrid(
                                    options = listOf(0.75, 1.0, 1.25, 1.5, 2.0, 3.0),
                                    labelOf = { String.format(Locale.US, "%.2gx", it) },
                                    selected = { kotlin.math.abs(it - playerState.speed) < 0.05 },
                                    onSelect = onSelectSpeed,
                                )
                            }

                            item { DrawerSectionTitle("画面比例") }
                            item {
                                OptionPillGrid(
                                    options = VideoAspectMode.entries,
                                    labelOf = { it.label },
                                    selected = { it == playerState.aspectMode },
                                    onSelect = onSelectAspect,
                                )
                            }

                            item { DrawerSectionTitle("播放内核") }
                            item {
                                OptionPillGrid(
                                    options = PlaybackEngineMode.entries,
                                    labelOf = { it.displayName },
                                    selected = { it == playerState.preferredEngineMode },
                                    onSelect = onSelectEngine,
                                )
                            }

                            item { DrawerSectionTitle("Anime4K 实时超分（仅 libmpv）") }
                            item {
                                OptionPillGrid(
                                    options = ShaderPreset.entries.filter { it.tvRecommended },
                                    labelOf = { it.displayName },
                                    selected = { it == playerState.shaderPreset },
                                    onSelect = onSelectShader,
                                )
                            }
                        }

                        TvPlayerDrawerTab.DANMAKU -> {
                            item {
                                DrawerOptionCard(
                                    title = if (danmakuPrefs.enabled) "弹幕显示：已开启" else "弹幕显示：已关闭",
                                    selected = danmakuPrefs.enabled,
                                    onClick = { onUpdateDanmaku { it.copy(enabled = !it.enabled) } },
                                )
                            }
                            item { DrawerSectionTitle("不透明度") }
                            item {
                                OptionPillGrid(
                                    options = listOf(0.45f, 0.70f, 0.88f, 1.0f),
                                    labelOf = { "${(it * 100).toInt()}%" },
                                    selected = { kotlin.math.abs(it - danmakuPrefs.opacity) < 0.05f },
                                    onSelect = { v -> onUpdateDanmaku { it.copy(opacity = v) } },
                                )
                            }
                            item { DrawerSectionTitle("大屏字号") }
                            item {
                                OptionPillGrid(
                                    options = listOf(16f, 20f, 24f, 28f),
                                    labelOf = { "${it.toInt()}sp" },
                                    selected = { kotlin.math.abs(it - danmakuPrefs.fontSizeSp) < 1f },
                                    onSelect = { v -> onUpdateDanmaku { it.copy(fontSizeSp = v) } },
                                )
                            }
                            item { DrawerSectionTitle("显示区域") }
                            item {
                                OptionPillGrid(
                                    options = listOf(0.35f to "顶部 1/3", 0.50f to "半屏", 0.70f to "3/4 屏", 1.0f to "全屏"),
                                    labelOf = { it.second },
                                    selected = { kotlin.math.abs(it.first - danmakuPrefs.areaRatio) < 0.08f },
                                    onSelect = { v -> onUpdateDanmaku { it.copy(areaRatio = v.first) } },
                                )
                            }
                        }

                        TvPlayerDrawerTab.STATS -> {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    StatRow("当前内核", playerState.activeEngine.displayName)
                                    StatRow("解码方式", mediaStats.hwdec.ifBlank { playerState.hwdecCurrent.ifBlank { "未知" } })
                                    StatRow("分辨率", if (mediaStats.width > 0) "${mediaStats.width}×${mediaStats.height}" else "探测中")
                                    StatRow("视频编码", mediaStats.videoCodec.uppercase().ifBlank { "-" })
                                    val effFps = mediaStats.fps.takeIf { it > 0.1 } ?: playerState.videoFps.toDouble()
                                    StatRow("帧率", if (effFps > 0.1) String.format(Locale.US, "%.2f fps", effFps) else "-")
                                    StatRow("音频编码", listOf(mediaStats.audioCodec.uppercase(), if (mediaStats.audioChannels > 0) "${mediaStats.audioChannels}ch" else "").filter { it.isNotBlank() }.joinToString("  ").ifBlank { "-" })
                                    StatRow("音频透传", if (playerState.audioPassthroughEnabled) "开启" else "关闭")
                                    StatRow("动态范围", if (mediaStats.isDolbyVision) "Dolby Vision" else mediaStats.colorGamma.ifBlank { "SDR" })
                                    StatRow("丢帧数", "${mediaStats.droppedFrames}")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerSectionTitle(text: String) {
    Text(
        text = text,
        color = TvThemeTokens.palette.textSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun DrawerOptionCard(
    title: String,
    subtitle: String = "",
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = TvThemeTokens.palette
    TvFocusCard(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        focusedScale = 1.025f,
        unfocusedBg = if (selected) palette.accentSoft else palette.surface1,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                color = if (selected) palette.accent else palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun <T> OptionPillGrid(
    options: List<T>,
    labelOf: (T) -> String,
    selected: (T) -> Boolean,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.chunked(3).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { opt ->
                    TvActionPill(
                        onClick = { onSelect(opt) },
                        selected = selected(opt),
                        horizontalPadding = 12.dp,
                        verticalPadding = 9.dp,
                        modifier = Modifier.weight(1f),
                    ) { _, fg ->
                        Text(labelOf(opt), color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    val palette = TvThemeTokens.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.surface1, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = palette.textSecondary, fontSize = 13.sp)
        Text(value, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
