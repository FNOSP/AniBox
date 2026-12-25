package com.anibox.mobile.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaVersion
import com.anibox.core.model.FnQualityOption
import com.anibox.core.model.FnTrackItem
import com.anibox.core.model.MpvTrack
import com.anibox.core.model.ShaderPreset
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.network.DandanplayClient
import com.anibox.core.network.DandanplayMatchResult
import com.anibox.core.player.MpvPlayerController
import com.anibox.core.player.PlayerUiState
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 播放器右侧悬浮液态玻璃面板（承接桌面端 mpv 悬停弹窗：弹幕 / 字幕 / 音轨 / 超分 / 倍速 / 选集）。
 */
@Composable
fun PlayerSideSheet(
    sheet: PlayerPanelSheet,
    controller: MpvPlayerController,
    playerState: PlayerUiState,
    dandanplayClient: DandanplayClient,
    defaultDanmakuQuery: String,
    activeEpisodeNum: Int,
    danmakuConfig: DanmakuConfig,
    danmakuStatus: String,
    danmakuMatchTitle: String,
    nasSubtitles: List<FnTrackItem>,
    activeNasSubGuid: String?,
    loadingNasSubGuid: String?,
    mediaVersions: List<FnMediaVersion> = emptyList(),
    activeMediaGuid: String? = null,
    qualityOptions: List<FnQualityOption> = emptyList(),
    activeQualityId: String = "original",
    switchingQuality: Boolean = false,
    skipConfig: SkipConfig,
    sleepPreset: SleepTimerPreset = SleepTimerPreset.OFF,
    sleepRemainingMs: Long = 0L,
    onSelectSleepPreset: (SleepTimerPreset) -> Unit = {},
    showFavoriteButton: Boolean = false,
    isFavorite: Boolean = false,
    sleepBadgeText: String = "",
    backgroundAudioEnabled: Boolean = false,
    onToggleFavorite: () -> Unit = {},
    onOpenSleep: () -> Unit = {},
    onToggleBackgroundAudio: () -> Unit = {},
    onTakeScreenshot: () -> Unit = {},
    episodes: List<FnEpisode>,
    currentGuid: String?,
    onSelectShader: (ShaderPreset) -> Unit,
    onToggleShaderDeblur: (Boolean) -> Unit = {},
    onToggleFrameInterpolation: (Boolean) -> Unit = {},
    onSelectDynamicRangePolicy: (String) -> Unit = {},
    onSelectAspect: (VideoAspectMode) -> Unit,
    onSetHwdec: (String) -> Unit,
    onToggleDeband: (Boolean) -> Unit,
    onSelectToneMapping: (String) -> Unit,
    onUpdateColorEq: (Int, Int, Int, Int) -> Unit,
    onResetColorEq: () -> Unit,
    longPressSpeed: Float = 2.0f,
    onSelectLongPressSpeed: (Float) -> Unit = {},
    onSelectSpeed: (Double) -> Unit,
    onUpdateSkipConfig: (SkipConfig) -> Unit,
    onSkipIntroNow: () -> Unit,
    onSelectAudio: (Int) -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
    onSelectNasSubtitle: (FnTrackItem) -> Unit,
    onChangeSubtitleScale: (Float) -> Unit = {},
    onChangeSubtitleDelay: (Double) -> Unit = {},
    onChangeSubtitleColorPreset: (String) -> Unit = {},
    onImportLocalSubtitle: () -> Unit = {},
    onApplyOnlineSubtitle: (LocalSubtitleImportResult) -> Unit = {},
    onSelectVersion: (FnMediaVersion) -> Unit = {},
    onSelectQuality: (FnQualityOption) -> Unit = {},
    onUpdateDanmakuConfig: (DanmakuConfig) -> Unit,
    onApplyManualDanmaku: (DandanplayMatchResult) -> Unit,
    onReloadDanmaku: () -> Unit,
    onSelectEpisode: (FnEpisode) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = when (sheet) {
        PlayerPanelSheet.DANMAKU -> "弹幕设置"
        PlayerPanelSheet.SUBTITLE -> "字幕轨道"
        PlayerPanelSheet.AUDIO -> "音轨切换"
        PlayerPanelSheet.VERSION -> "切换版本"
        PlayerPanelSheet.BITRATE -> "切换码率"
        PlayerPanelSheet.SHADER -> "画质与超分"
        PlayerPanelSheet.SPEED -> "播放倍速"
        PlayerPanelSheet.SKIP -> "跳过片头片尾"
        PlayerPanelSheet.SLEEP -> "定时关闭"
        PlayerPanelSheet.EPISODES -> "选集 (${episodes.size})"
        PlayerPanelSheet.STATS -> "更多与详情"
    }

    val layout = LocalAniBoxLayout.current
    val isTabletUi = layout.smallestWidthDp >= 460 || (layout.widthDp >= 840 && layout.heightDp >= 460)
    val isNarrowPortrait = !isTabletUi && layout.widthDp < 500
    val isWideSheet = sheet == PlayerPanelSheet.STATS || sheet == PlayerPanelSheet.SHADER ||
        sheet == PlayerPanelSheet.SKIP || sheet == PlayerPanelSheet.DANMAKU ||
        sheet == PlayerPanelSheet.SUBTITLE
    val sheetWidth = when {
        isNarrowPortrait -> (layout.widthDp * 0.86f).dp.coerceIn(280.dp, 360.dp)
        isTabletUi && isWideSheet -> 446.dp
        isTabletUi -> 392.dp
        isWideSheet -> 388.dp
        else -> 336.dp
    }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .width(sheetWidth)
            .background(
                Brush.horizontalGradient(
                    0.00f to Color(0x000D0F14),
                    0.07f to Color(0x330D0F14),
                    0.15f to Color(0x880D0F14),
                    0.23f to Color(0xCC0D0F14),
                    0.38f to Color(0xE00D0F14),
                    1.00f to Color(0xEE0D0F14),
                )
            )
            .padding(
                start = when {
                    isNarrowPortrait -> 24.dp
                    isTabletUi -> 88.dp
                    else -> 82.dp
                },
                end = if (isTabletUi) 24.dp else 18.dp,
                top = if (isTabletUi) 22.dp else 16.dp,
                bottom = if (isTabletUi) 20.dp else 16.dp,
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = if (isTabletUi) 18.sp else 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            MpvControlButton(onClick = onDismiss, size = if (isTabletUi) 38.dp else 30.dp) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    tint = PlayerGlassTokens.MutedText,
                    modifier = Modifier.size(if (isTabletUi) 22.dp else 18.dp),
                )
            }
        }

        HorizontalDivider(
            color = Color.White.copy(alpha = 0.08f),
            thickness = 0.6.dp,
            modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when (sheet) {
                PlayerPanelSheet.SHADER -> {
                    item {
                        PlayerQualitySheetContent(
                            state = playerState,
                            onSetHwdec = onSetHwdec,
                            onSelectShader = onSelectShader,
                            onToggleShaderDeblur = onToggleShaderDeblur,
                            onToggleFrameInterpolation = onToggleFrameInterpolation,
                            onSelectDynamicRangePolicy = onSelectDynamicRangePolicy,
                            onToggleDeband = onToggleDeband,
                            onSelectToneMapping = onSelectToneMapping,
                            onUpdateColorEq = onUpdateColorEq,
                            onResetColorEq = onResetColorEq,
                        )
                    }
                }

                PlayerPanelSheet.SPEED -> {
                    item {
                        val curSpeed = playerState.speed.toFloat().coerceIn(0.25f, 4.0f)
                        val speedDisplay = String.format(java.util.Locale.US, "%.2fx", curSpeed)
                            .replace(Regex("0x$"), "x")
                        val curLp = longPressSpeed.coerceIn(1.2f, 4.0f)
                        val lpDisplay = String.format(java.util.Locale.US, "%.1fx", curLp)

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            // 1. 常规自定义倍速
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "自定义倍速",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = speedDisplay,
                                        color = PlayerGlassTokens.SeekFg,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                Slider(
                                    value = curSpeed,
                                    onValueChange = { v ->
                                        val snapped = (v * 20f).roundToInt() / 20.0
                                        onSelectSpeed(snapped.coerceIn(0.25, 4.0))
                                    },
                                    valueRange = 0.25f..4.0f,
                                    modifier = Modifier.height(28.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color.White,
                                        activeTrackColor = PlayerGlassTokens.SeekFg,
                                        inactiveTrackColor = PlayerGlassTokens.SeekBg,
                                    ),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    SpeedMicroChip(
                                        label = "-0.1x",
                                        onClick = {
                                            val next = (((playerState.speed - 0.1) * 20.0).roundToInt() / 20.0).coerceIn(0.25, 4.0)
                                            onSelectSpeed(next)
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    SpeedMicroChip(
                                        label = "1.0x",
                                        selected = kotlin.math.abs(playerState.speed - 1.0) < 0.01,
                                        onClick = { onSelectSpeed(1.0) },
                                        modifier = Modifier.weight(1f),
                                    )
                                    SpeedMicroChip(
                                        label = "+0.1x",
                                        onClick = {
                                            val next = (((playerState.speed + 0.1) * 20.0).roundToInt() / 20.0).coerceIn(0.25, 4.0)
                                            onSelectSpeed(next)
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.6.dp)

                            // 2. 长按倍速（与上方样式完全统一）
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "长按倍速",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = lpDisplay,
                                        color = PlayerGlassTokens.SeekFg,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                Slider(
                                    value = curLp,
                                    onValueChange = { v ->
                                        val snapped = (v * 10f).roundToInt() / 10f
                                        onSelectLongPressSpeed(snapped.coerceIn(1.2f, 4.0f))
                                    },
                                    valueRange = 1.2f..4.0f,
                                    modifier = Modifier.height(28.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color.White,
                                        activeTrackColor = PlayerGlassTokens.SeekFg,
                                        inactiveTrackColor = PlayerGlassTokens.SeekBg,
                                    ),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    SpeedMicroChip(
                                        label = "-0.1x",
                                        onClick = {
                                            val next = (((curLp - 0.1f) * 10f).roundToInt() / 10f).coerceIn(1.2f, 4.0f)
                                            onSelectLongPressSpeed(next)
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    SpeedMicroChip(
                                        label = "2.0x",
                                        selected = kotlin.math.abs(curLp - 2.0f) < 0.05f,
                                        onClick = { onSelectLongPressSpeed(2.0f) },
                                        modifier = Modifier.weight(1f),
                                    )
                                    SpeedMicroChip(
                                        label = "+0.1x",
                                        onClick = {
                                            val next = (((curLp + 0.1f) * 10f).roundToInt() / 10f).coerceIn(1.2f, 4.0f)
                                            onSelectLongPressSpeed(next)
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                PlayerPanelSheet.SKIP -> {
                    item {
                        val livePosSec by controller.playbackPositionSec.collectAsState()
                        PlayerSkipSheetContent(
                            config = skipConfig,
                            positionSec = livePosSec,
                            durationSec = playerState.durationSec,
                            onUpdateConfig = onUpdateSkipConfig,
                            onSkipIntroNow = onSkipIntroNow,
                        )
                    }
                }

                PlayerPanelSheet.SLEEP -> {
                    item {
                        PlayerSleepSheetContent(
                            activePreset = sleepPreset,
                            remainingMs = sleepRemainingMs,
                            onSelectPreset = onSelectSleepPreset,
                        )
                    }
                }

                PlayerPanelSheet.AUDIO -> {
                    if (playerState.audioTracks.isEmpty()) {
                        item { SheetEmptyHint("当前视频无可选音轨") }
                    } else {
                        items(playerState.audioTracks, key = { it.id }) { track ->
                            SheetOptionRow(
                                label = TrackFormatHelper.formatAudioPrimary(track),
                                subtitle = TrackFormatHelper.formatAudioSubtitle(track),
                                selected = track.id == playerState.currentAid || track.selected,
                                onClick = { onSelectAudio(track.id) },
                            )
                        }
                    }
                }

                PlayerPanelSheet.VERSION -> {
                    if (mediaVersions.isEmpty()) {
                        item { SheetEmptyHint("当前视频暂无可选版本") }
                    } else {
                        items(mediaVersions, key = { it.mediaGuid }) { ver ->
                            val selected = ver.mediaGuid == activeMediaGuid ||
                                (activeMediaGuid.isNullOrBlank() && ver == mediaVersions.first())
                            val sizeTag = formatSheetFileSize(ver.sizeBytes)
                            val sub = buildList {
                                if (sizeTag.isNotBlank()) add(sizeTag)
                                if (ver.isStrm && !ver.label.contains("STRM", ignoreCase = true)) add("STRM")
                                if (ver.fileName.isNotBlank()) add(ver.fileName)
                            }.joinToString("  ")
                            SheetOptionRow(
                                label = ver.label,
                                subtitle = sub,
                                selected = selected,
                                onClick = { onSelectVersion(ver) },
                            )
                        }
                    }
                }

                PlayerPanelSheet.BITRATE -> {
                    if (qualityOptions.isEmpty()) {
                        item { SheetEmptyHint("当前视频仅支持原画播放") }
                    } else {
                        items(qualityOptions, key = { it.id }) { opt ->
                            val selected = opt.id == activeQualityId
                            SheetOptionRow(
                                label = if (switchingQuality && !selected) opt.label else opt.label,
                                subtitle = if (opt.isOriginal) "直连无损播放" else "NAS 实时转码 HLS",
                                selected = selected,
                                onClick = { if (!switchingQuality) onSelectQuality(opt) },
                            )
                        }
                        if (switchingQuality) {
                            item { SheetEmptyHint("正在切换码率...") }
                        }
                    }
                }

                PlayerPanelSheet.SUBTITLE -> {
                    item {
                        SubtitleScaleControl(
                            scale = playerState.subtitleScale,
                            onChangeScale = onChangeSubtitleScale,
                        )
                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.08f),
                            thickness = 0.6.dp,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    item {
                        SheetOptionRow(
                            label = "关闭字幕",
                            selected = playerState.currentSid <= 0 && activeNasSubGuid == null,
                            onClick = { onSelectSubtitle(null) },
                        )
                    }
                    val embeddedSubTracks = if (nasSubtitles.isNotEmpty()) {
                        playerState.subtitleTracks.filterNot { it.external }
                    } else {
                        playerState.subtitleTracks
                    }
                    if (embeddedSubTracks.isNotEmpty()) {
                        items(embeddedSubTracks, key = { "mpv_${it.id}" }) { track ->
                            SheetOptionRow(
                                label = TrackFormatHelper.formatSubtitlePrimary(track),
                                subtitle = TrackFormatHelper.formatSubtitleMeta(track),
                                selected = activeNasSubGuid == null && (track.id == playerState.currentSid || track.selected),
                                onClick = { onSelectSubtitle(track.id) },
                            )
                        }
                    }
                    if (nasSubtitles.isNotEmpty()) {
                        item {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "飞牛 NAS 字幕",
                                color = PlayerGlassTokens.MutedText,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                        items(nasSubtitles, key = { "nas_${it.guid}" }) { sub ->
                            val subLabel = buildList {
                                if (sub.title.isNotBlank()) add(sub.title)
                                val langText = TrackFormatHelper.formatLanguage(sub.language)
                                if (langText.isNotBlank() && !sub.title.contains(langText, true)) add(langText)
                                val codecText = TrackFormatHelper.formatCodec(sub.codec)
                                if (codecText.isNotBlank()) add(codecText)
                            }.joinToString("  ").ifBlank { "外挂字幕" }
                            val isLoading = loadingNasSubGuid == sub.guid
                            SheetOptionRow(
                                label = if (isLoading) "正在加载 $subLabel..." else subLabel,
                                subtitle = if (sub.isExternal) "外挂字幕" else "",
                                selected = activeNasSubGuid == sub.guid,
                                onClick = { if (!isLoading) onSelectNasSubtitle(sub) },
                            )
                        }
                    }
                    if (embeddedSubTracks.isEmpty() && nasSubtitles.isEmpty()) {
                        item { SheetEmptyHint("当前视频暂无内置字幕轨") }
                    }
                    item {
                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.08f),
                            thickness = 0.6.dp,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                        PlayerSubtitleExtraSection(
                            subtitleDelaySec = playerState.subtitleDelaySec,
                            subtitleColorPreset = playerState.subtitleColorPreset,
                            defaultQuery = defaultDanmakuQuery,
                            activeEpisodeNum = activeEpisodeNum,
                            onChangeDelay = onChangeSubtitleDelay,
                            onChangeColorPreset = onChangeSubtitleColorPreset,
                            onImportLocalSubtitle = onImportLocalSubtitle,
                            onApplyOnlineSubtitle = onApplyOnlineSubtitle,
                        )
                    }
                }

                PlayerPanelSheet.DANMAKU -> {
                    item {
                        PlayerDanmakuSheetContent(
                            dandanplayClient = dandanplayClient,
                            defaultQuery = defaultDanmakuQuery,
                            activeEpisodeNum = activeEpisodeNum,
                            config = danmakuConfig,
                            danmakuStatus = danmakuStatus,
                            danmakuMatchTitle = danmakuMatchTitle,
                            onUpdateConfig = onUpdateDanmakuConfig,
                            onApplyMatch = onApplyManualDanmaku,
                            onReloadAuto = onReloadDanmaku,
                        )
                    }
                }

                PlayerPanelSheet.EPISODES -> {
                    items(episodes, key = { it.guid }) { ep ->
                        val isCurrent = ep.guid == currentGuid
                        val label = if (ep.seasonNumber == 0) {
                            "${ep.episodeNumber}.  ${ep.title.trim().ifBlank { "视频 ${ep.episodeNumber}" }}"
                        } else {
                            buildString {
                                append("第 ${ep.episodeNumber} 集")
                                val clean = ep.title.trim()
                                if (clean.isNotBlank() && !clean.replace(" ", "").startsWith("第${ep.episodeNumber}集")) {
                                    append("  ")
                                    append(clean)
                                }
                            }
                        }
                        SheetOptionRow(
                            label = label,
                            selected = isCurrent,
                            onClick = { onSelectEpisode(ep) },
                        )
                    }
                }

                PlayerPanelSheet.STATS -> {
                    item {
                        PlayerStatsSheetContent(
                            controller = controller,
                            aspectMode = playerState.aspectMode,
                            showFavoriteButton = showFavoriteButton,
                            isFavorite = isFavorite,
                            sleepBadgeText = sleepBadgeText,
                            backgroundAudioEnabled = backgroundAudioEnabled,
                            onToggleFavorite = onToggleFavorite,
                            onOpenSleep = onOpenSleep,
                            onToggleBackgroundAudio = onToggleBackgroundAudio,
                            onTakeScreenshot = onTakeScreenshot,
                            onSelectAspect = onSelectAspect,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetOptionRow(
    label: String,
    subtitle: String = "",
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color.White.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                color = if (selected) PlayerGlassTokens.SeekFg else Color.White.copy(alpha = 0.90f),
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = PlayerGlassTokens.MutedText,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = PlayerGlassTokens.SeekFg,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

private fun formatSheetFileSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    if (gb >= 1.0) return String.format("%.1f GB", gb)
    val mb = bytes / (1024.0 * 1024.0)
    return String.format("%.0f MB", mb)
}

@Composable
private fun SubtitleScaleControl(
    scale: Float,
    onChangeScale: (Float) -> Unit,
) {
    val pct = (scale * 100f).roundToInt()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "字幕字号  $pct%",
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ScaleStepChip(label = "A-") {
                    onChangeScale((scale - 0.10f).coerceIn(0.5f, 2.5f))
                }
                ScaleStepChip(label = "A+") {
                    onChangeScale((scale + 0.10f).coerceIn(0.5f, 2.5f))
                }
                ScaleStepChip(label = "重置") {
                    onChangeScale(1.18f)
                }
            }
        }
        Slider(
            value = scale.coerceIn(0.5f, 2.5f),
            onValueChange = onChangeScale,
            valueRange = 0.5f..2.5f,
            steps = 39,
            colors = SliderDefaults.colors(
                thumbColor = PlayerGlassTokens.SeekFg,
                activeTrackColor = PlayerGlassTokens.SeekFg,
                inactiveTrackColor = Color.White.copy(alpha = 0.22f),
            ),
            modifier = Modifier.height(28.dp),
        )
    }
}

@Composable
private fun ScaleStepChip(
    label: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun SpeedMicroChip(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (selected) Color.White.copy(alpha = 0.22f)
                else Color.White.copy(alpha = 0.06f),
            )
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) PlayerGlassTokens.SeekFg else Color.White,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun SheetEmptyHint(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = PlayerGlassTokens.MutedText, fontSize = 12.sp)
    }
}
