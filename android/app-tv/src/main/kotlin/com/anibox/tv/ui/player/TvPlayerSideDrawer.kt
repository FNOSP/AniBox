package com.anibox.tv.ui.player

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnTrackItem
import com.anibox.core.model.MpvMediaStats
import com.anibox.core.model.ShaderPreset
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.core.player.PlayerEngineCapabilities
import com.anibox.core.player.PlayerUiState
import com.anibox.tv.data.TvDanmakuPrefs
import com.anibox.tv.data.TvPlayerPrefs
import com.anibox.tv.player.TvAfrMode
import java.util.Locale
import kotlin.math.abs

/**
 * 播放器轻透玻璃居中弹窗体系（对标 izuko-tv AniCenteredPanelDialog + PlayerStatsOverlay）：
 * 彻底取代原本远离视线中心的 440dp 侧栏黑柱，将字幕、音轨、倍速、画面比例、内核超分、弹幕设置
 * 拆分为独立轻透居中弹窗（圆角 24dp、中性深灰 88%、细白描边、下层视频隐约透出，返回精准还焦）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvPlayerCenterDialogHost(
    activeDialog: TvPlayerDialog?,
    nasSubtitles: List<FnTrackItem>,
    playerState: PlayerUiState,
    playerPrefs: TvPlayerPrefs,
    danmakuPrefs: TvDanmakuPrefs,
    danmakuStatus: String = "",
    onReloadDanmaku: () -> Unit = {},
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSelectAudio: (Int) -> Unit,
    onTogglePassthrough: (Boolean) -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
    onLoadNasSubtitle: (FnTrackItem) -> Unit,
    onSelectSubtitleScale: (Float) -> Unit,
    onSelectSubtitleDelay: (Double) -> Unit,
    onSelectSpeed: (Double) -> Unit,
    onSelectAspect: (VideoAspectMode) -> Unit,
    onSelectEngine: (PlaybackEngineMode) -> Unit,
    onSelectHwdec: (String) -> Unit,
    onSelectShader: (ShaderPreset) -> Unit,
    onSelectAfr: (TvAfrMode) -> Unit,
    onUpdateDanmaku: ((TvDanmakuPrefs) -> TvDanmakuPrefs) -> Unit,
) {
    val dialog = activeDialog ?: return
    val entryFocus = remember(dialog) { FocusRequester() }
    val dialogBringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 32.dp, bottomMargin = 48.dp)

    CompositionLocalProvider(LocalBringIntoViewSpec provides dialogBringSpec) {
    when (dialog) {
        TvPlayerDialog.SUBTITLE -> {
            TvPlayerGlassDialog(
                title = "字幕",
                widthFraction = 0.72f,
                maxWidth = 700.dp,
                entryFocusRequester = entryFocus,
                onDismiss = onDismiss,
                onTogglePlayPause = onTogglePlayPause,
            ) {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        TvGlassOptionRow(
                            title = "关闭字幕",
                            selected = playerState.currentSid <= 0,
                            onClick = {
                                onSelectSubtitle(null)
                                onDismiss()
                            },
                            modifier = Modifier.focusRequester(entryFocus),
                        )
                    }
                    items(playerState.subtitleTracks, key = { "sub_${it.id}" }) { tr ->
                        TvGlassOptionRow(
                            title = tr.displayLabel,
                            subtitle = tr.codec.uppercase(),
                            selected = tr.id == playerState.currentSid,
                            onClick = {
                                onSelectSubtitle(tr.id)
                                onDismiss()
                            },
                        )
                    }
                    if (nasSubtitles.isNotEmpty()) {
                        item { TvGlassSectionTitle("飞牛 NAS 外挂字幕") }
                        items(nasSubtitles, key = { "nas_sub_${it.guid}" }) { sub ->
                            TvGlassOptionRow(
                                title = sub.title,
                                subtitle = listOf(sub.language, sub.codec.uppercase())
                                    .filter { it.isNotBlank() }
                                    .joinToString("  "),
                                selected = false,
                                onClick = {
                                    onLoadNasSubtitle(sub)
                                    onDismiss()
                                },
                            )
                        }
                    }
                    item { TvGlassSectionTitle("字号缩放") }
                    item {
                        GlassChoiceRow(
                            options = listOf(0.85f, 1.0f, 1.15f, 1.35f, 1.6f),
                            labelOf = { "${(it * 100).toInt()}%" },
                            selected = { abs(it - playerState.subtitleScale) < 0.06f },
                            onSelect = onSelectSubtitleScale,
                        )
                    }
                    item { TvGlassSectionTitle("时间偏移") }
                    item {
                        GlassChoiceRow(
                            options = listOf(-1.0, -0.5, 0.0, 0.5, 1.0),
                            labelOf = {
                                when {
                                    it > 0 -> "+${String.format(Locale.US, "%.1fs", it)}"
                                    it < 0 -> String.format(Locale.US, "%.1fs", it)
                                    else -> "0.0s"
                                }
                            },
                            selected = { abs(it - playerState.subtitleDelaySec) < 0.15 },
                            onSelect = onSelectSubtitleDelay,
                        )
                    }
                }
            }
        }

        TvPlayerDialog.AUDIO -> {
            TvPlayerGlassDialog(
                title = "音轨与音频输出",
                entryFocusRequester = entryFocus,
                onDismiss = onDismiss,
                onTogglePlayPause = onTogglePlayPause,
            ) {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (playerState.audioTracks.isEmpty()) {
                        item {
                            Text(
                                text = "当前媒体仅有默认音轨",
                                color = Color.White.copy(alpha = 0.62f),
                                fontSize = 14.sp,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    } else {
                        items(playerState.audioTracks, key = { "aid_${it.id}" }) { tr ->
                            val isFirst = tr == playerState.audioTracks.firstOrNull()
                            TvGlassOptionRow(
                                title = tr.displayLabel,
                                subtitle = tr.codec.uppercase(),
                                selected = tr.id == playerState.currentAid,
                                onClick = {
                                    onSelectAudio(tr.id)
                                    onDismiss()
                                },
                                modifier = if (isFirst) Modifier.focusRequester(entryFocus) else Modifier,
                            )
                        }
                    }
                    item { TvGlassSectionTitle("音频输出") }
                    item {
                        TvGlassOptionRow(
                            title = "HDMI 音频源码透传",
                            subtitle = if (playerPrefs.audioPassthrough) "已开启  直通功放解码" else "已关闭  本机解码输出",
                            selected = playerPrefs.audioPassthrough,
                            onClick = { onTogglePassthrough(!playerPrefs.audioPassthrough) },
                            modifier = if (playerState.audioTracks.isEmpty()) Modifier.focusRequester(entryFocus) else Modifier,
                        )
                    }
                }
            }
        }

        TvPlayerDialog.SPEED -> {
            val speeds = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0, 2.5, 3.0)
            val activeSpeedIdx = speeds.indexOfFirst { abs(it - playerState.speed) < 0.04 }
                .takeIf { it >= 0 }
                ?: speeds.indexOf(1.0).coerceAtLeast(0)
            TvPlayerGlassDialog(
                title = "播放倍速",
                maxWidth = 480.dp,
                entryFocusRequester = entryFocus,
                onDismiss = onDismiss,
                onTogglePlayPause = onTogglePlayPause,
            ) {
                val speedListState = rememberLazyListState(initialFirstVisibleItemIndex = activeSpeedIdx)
                LazyColumn(
                    state = speedListState,
                    contentPadding = PaddingValues(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(speeds, key = { "spd_$it" }) { spd ->
                        val active = abs(spd - playerState.speed) < 0.04
                        val spdLabel = when {
                            spd == 1.0 -> "1.0x  正常速度"
                            abs(spd * 100 - kotlin.math.round(spd * 100)) < 0.01 && (kotlin.math.round(spd * 100).toInt() % 10 != 0) ->
                                String.format(Locale.US, "%.2fx", spd)
                            else -> String.format(Locale.US, "%.1fx", spd)
                        }
                        val isEntry = speeds.indexOf(spd) == activeSpeedIdx
                        TvGlassOptionRow(
                            title = spdLabel,
                            selected = active,
                            onClick = {
                                onSelectSpeed(spd)
                                onDismiss()
                            },
                            modifier = if (isEntry) Modifier.focusRequester(entryFocus) else Modifier,
                        )
                    }
                }
            }
        }

        TvPlayerDialog.ASPECT -> {
            val activeAspectIdx = VideoAspectMode.entries.indexOf(playerState.aspectMode).coerceAtLeast(0)
            TvPlayerGlassDialog(
                title = "画面比例",
                maxWidth = 480.dp,
                entryFocusRequester = entryFocus,
                onDismiss = onDismiss,
                onTogglePlayPause = onTogglePlayPause,
            ) {
                val aspectListState = rememberLazyListState(initialFirstVisibleItemIndex = activeAspectIdx)
                LazyColumn(
                    state = aspectListState,
                    contentPadding = PaddingValues(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(VideoAspectMode.entries, key = { "asp_${it.name}" }) { mode ->
                        val active = mode == playerState.aspectMode
                        TvGlassOptionRow(
                            title = mode.label,
                            selected = active,
                            onClick = {
                                onSelectAspect(mode)
                                onDismiss()
                            },
                            modifier = if (active) Modifier.focusRequester(entryFocus) else Modifier,
                        )
                    }
                }
            }
        }

        TvPlayerDialog.ENGINE_SHADER -> {
            TvPlayerGlassDialog(
                title = "内核与画质",
                widthFraction = 0.78f,
                maxWidth = 780.dp,
                entryFocusRequester = entryFocus,
                onDismiss = onDismiss,
                onTogglePlayPause = onTogglePlayPause,
            ) {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val libmpvSupported = PlayerEngineCapabilities.isLibmpvSupported
                    val afrSupported = PlayerEngineCapabilities.isAfrDisplayModeSupported

                    item { TvGlassSectionTitle("播放内核") }
                    item {
                        GlassChoiceRow(
                            options = PlayerEngineCapabilities.availableEngineModes,
                            labelOf = { mode ->
                                when (mode) {
                                    PlaybackEngineMode.AUTO -> "自动推荐"
                                    PlaybackEngineMode.MPV -> "libmpv"
                                    PlaybackEngineMode.EXOPLAYER -> if (libmpvSupported) "ExoPlayer 直通" else "ExoPlayer 兼容硬解"
                                }
                            },
                            selected = { it == playerState.preferredEngineMode },
                            onSelect = onSelectEngine,
                            firstItemModifier = Modifier.focusRequester(entryFocus),
                        )
                    }
                    if (!libmpvSupported) {
                        item {
                            Text(
                                text = PlayerEngineCapabilities.unavailableReason(),
                                color = Color.White.copy(alpha = 0.66f),
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                            )
                        }
                    }

                    if (libmpvSupported) {
                        item { TvGlassSectionTitle("硬件解码") }
                        item {
                            GlassChoiceRow(
                                options = listOf(
                                    "mediacodec-copy" to "MediaCodec 拷贝",
                                    "mediacodec" to "MediaCodec 直通",
                                    "no" to "软件解码",
                                ),
                                labelOf = { it.second },
                                selected = { it.first == playerPrefs.hwdecMode },
                                onSelect = { onSelectHwdec(it.first) },
                            )
                        }

                        item { TvGlassSectionTitle("Anime4K 实时超分（libmpv）") }
                        item {
                            val presets = remember { ShaderPreset.entries.filter { it.tvRecommended } }
                            GlassChoiceRow(
                                options = presets,
                                labelOf = { it.displayName.substringBefore("（").trim() },
                                selected = { it == playerState.shaderPreset },
                                onSelect = onSelectShader,
                            )
                        }
                    }

                    if (afrSupported) {
                        item { TvGlassSectionTitle("AFR 自动刷新率匹配") }
                        item {
                            GlassChoiceRow(
                                options = TvAfrMode.entries,
                                labelOf = { it.label },
                                selected = { it == playerPrefs.afrMode },
                                onSelect = onSelectAfr,
                            )
                        }
                    }
                }
            }
        }

        TvPlayerDialog.DANMAKU_SETTINGS -> {
            TvPlayerGlassDialog(
                title = "弹幕设置",
                widthFraction = 0.70f,
                maxWidth = 700.dp,
                entryFocusRequester = entryFocus,
                onDismiss = onDismiss,
                onTogglePlayPause = onTogglePlayPause,
            ) {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        TvGlassOptionRow(
                            title = if (danmakuPrefs.enabled) "弹幕显示  已开启" else "弹幕显示  已关闭",
                            subtitle = danmakuStatus.ifBlank { "自动多源并发匹配（官方 + NAS + 自建）" },
                            selected = danmakuPrefs.enabled,
                            onClick = { onUpdateDanmaku { it.copy(enabled = !it.enabled) } },
                            modifier = Modifier.focusRequester(entryFocus),
                        )
                    }
                    item {
                        TvGlassOptionRow(
                            title = "重新匹配弹幕",
                            subtitle = "并发检索官方弹弹play、NAS 与自建弹幕源",
                            selected = false,
                            onClick = {
                                onReloadDanmaku()
                                onDismiss()
                            },
                        )
                    }
                    item { TvGlassSectionTitle("不透明度") }
                    item {
                        GlassChoiceRow(
                            options = listOf(0.45f, 0.70f, 0.88f, 1.0f),
                            labelOf = { "${(it * 100).toInt()}%" },
                            selected = { abs(it - danmakuPrefs.opacity) < 0.05f },
                            onSelect = { v -> onUpdateDanmaku { it.copy(opacity = v) } },
                        )
                    }
                    item { TvGlassSectionTitle("大屏字号") }
                    item {
                        GlassChoiceRow(
                            options = listOf(16f, 20f, 24f, 28f),
                            labelOf = { "${it.toInt()}sp" },
                            selected = { abs(it - danmakuPrefs.fontSizeSp) < 1f },
                            onSelect = { v -> onUpdateDanmaku { it.copy(fontSizeSp = v) } },
                        )
                    }
                    item { TvGlassSectionTitle("显示区域") }
                    item {
                        GlassChoiceRow(
                            options = listOf(
                                0.35f to "顶部 1/3",
                                0.50f to "半屏",
                                0.70f to "3/4 屏",
                                1.0f to "全屏",
                            ),
                            labelOf = { it.second },
                            selected = { abs(it.first - danmakuPrefs.areaRatio) < 0.08f },
                            onSelect = { v -> onUpdateDanmaku { it.copy(areaRatio = v.first) } },
                        )
                    }
                    item { TvGlassSectionTitle("滚动速度") }
                    item {
                        GlassChoiceRow(
                            options = listOf(0.75f to "较慢", 1.0f to "标准", 1.25f to "较快", 1.5f to "极速"),
                            labelOf = { it.second },
                            selected = { abs(it.first - danmakuPrefs.speedFactor) < 0.08f },
                            onSelect = { v -> onUpdateDanmaku { it.copy(speedFactor = v.first) } },
                        )
                    }
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> GlassChoiceRow(
    options: List<T>,
    labelOf: (T) -> String,
    selected: (T) -> Boolean,
    onSelect: (T) -> Unit,
    firstItemModifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        options.forEachIndexed { idx, opt ->
            TvGlassChoiceChip(
                label = labelOf(opt),
                selected = selected(opt),
                onClick = { onSelect(opt) },
                modifier = if (idx == 0) firstItemModifier else Modifier,
            )
        }
    }
}

/**
 * 左上角紧凑实时媒体统计悬浮层（对标 izuko-tv PlayerStatsOverlay）：
 * 仅占据左上小块黑透玻璃区域，等宽字体对齐，打开时可边观影边实时观察解码与丢帧，不抢遥控焦点。
 */
@Composable
internal fun TvPlayerStatsOverlay(
    visible: Boolean,
    playerState: PlayerUiState,
    mediaStats: MpvMediaStats,
    positionSec: Double,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(Color(0xB84D5462))
            .border(0.8.dp, Color.White.copy(alpha = 0.28f), shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = "播放统计",
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
        )
        StatsMonoRow("内核", playerState.activeEngine.displayName)
        StatsMonoRow("解码", mediaStats.hwdec.ifBlank { playerState.hwdecCurrent.ifBlank { "探测中" } })
        StatsMonoRow(
            "进度",
            "${formatClock(positionSec)} / ${formatClock(playerState.durationSec)}",
        )
        val res = if (mediaStats.width > 0) {
            "${mediaStats.width}×${mediaStats.height}"
        } else if (playerState.videoWidth > 0) {
            "${playerState.videoWidth}×${playerState.videoHeight}"
        } else {
            "探测中"
        }
        StatsMonoRow("画面", res)
        val fps = mediaStats.fps.takeIf { it > 0.1 } ?: playerState.videoFps.toDouble()
        if (fps > 0.1) {
            StatsMonoRow("帧率", String.format(Locale.US, "%.2f fps", fps))
        }
        if (mediaStats.videoCodec.isNotBlank()) {
            StatsMonoRow("视频", mediaStats.videoCodec.uppercase())
        }
        val audioSummary = listOf(
            mediaStats.audioCodec.uppercase(),
            if (mediaStats.audioChannels > 0) "${mediaStats.audioChannels}ch" else "",
            if (playerState.audioPassthroughEnabled) "透传" else "",
        ).filter { it.isNotBlank() }.joinToString("  ")
        if (audioSummary.isNotBlank()) {
            StatsMonoRow("音频", audioSummary)
        }
        StatsMonoRow(
            "动态",
            if (mediaStats.isDolbyVision || playerState.isDolbyVision) "Dolby Vision" else mediaStats.colorGamma.ifBlank { "SDR" },
        )
        StatsMonoRow("丢帧", "${mediaStats.droppedFrames}")
    }
}

@Composable
private fun StatsMonoRow(label: String, value: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.68f),
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            text = value,
            color = Color.White,
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}
