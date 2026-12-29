package com.anibox.tv.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import com.anibox.tv.ui.components.tvClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SubtitlesOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.player.PlayerUiState
import com.anibox.tv.ui.components.TvAnimatedIcon
import java.util.Locale
import kotlin.math.abs

/**
 * Prime Video 风格 TV 播放器控制层总装配（对标 izuko-tv TvPlayerControlsOverlay）：
 * - 顶部：180dp 渐变 Scrim + 左上透明 Logo/大标题/集副标题 + 右上系统时钟（浮出面板打开时左侧标题柔淡让位）；
 * - 底部 380dp 渐变 Scrim（0.72 -> 0）：
 *   1. L2 吸底浮出面板（聚焦「弹幕」/「本集简介」胶囊时在胶囊上方浮出，底条按下键精准回原胶囊）；
 *   2. 上行（胶囊行）：弹幕列表 / 本集简介 + 最右底边对齐的「跳过片头」浮层胶囊（控制层淡出时唯独留它原地不跳动）；
 *   3. 中行（进度条行）：整行聚焦（圆点即示焦）、左侧当前时间、右侧 `-剩余时间`、章节标记点、圆点上方拖拽时间气泡；
 *   4. 下行（图标行）：38dp 纯白极简圆钮 + 聚焦下方浮现标签 + 分组竖线 + 弹性留白 + 右侧自描述文字反色按钮
 *      （字幕 / 音轨 / 倍速 / 画面比例 / 内核超分 / 统计）；焦点上移到胶囊行或面板时图标行优雅弹簧收起；
 *   5. 底部展开选集条：图标行按下键，控制行淡出、底部滑出 16:9 四卡选集条（并承载片尾「接下来播放」倒计时环）。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TvPlayerOsdOverlay(
    overlay: TvPlayerOverlayState,
    seriesTitle: String,
    episodeSubtitle: String,
    logoUrl: String?,
    fallbackBackdrop: String?,
    currentEpisode: FnEpisode?,
    episodes: List<FnEpisode>,
    currentEpisodeGuid: String,
    nextEpisodeGuid: String?,
    danmakuItems: List<DanmakuItem>,
    danmakuStatus: String,
    danmakuEnabled: Boolean,
    showSkipIntroTip: Boolean,
    skipIntroLabel: String,
    skipOpStepSec: Int,
    chapterRatios: List<Float>,
    playerState: PlayerUiState,
    positionSec: Double,
    repository: FnMediaRepository,
    session: FnSession?,
    progressFocus: FocusRequester,
    bottomRowFirstFocus: FocusRequester,
    skipTipFocus: FocusRequester,
    onSkipTipFocusedChanged: (Boolean) -> Unit,
    onTriggerSkipIntro: () -> Unit,
    onSeekTo: (Double) -> Unit,
    onRestart: () -> Unit,
    onNextEpisode: () -> Unit,
    onSkipOpForward: () -> Unit,
    onSelectEpisode: (FnEpisode) -> Unit,
    onToggleDanmaku: () -> Unit,
    onOpenDialog: (TvPlayerDialog) -> Unit,
    onToggleStats: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val chromeVisible = overlay.layer == TvPlayerLayer.CONTROLS
    val chromeAlpha by animateFloatAsState(
        targetValue = if (chromeVisible) 1f else 0f,
        animationSpec = tween(durationMillis = if (chromeVisible) 220 else 180),
        label = "tv_player_chrome_alpha",
    )

    // 不可见且无跳过片头胶囊时不参与绘制
    if (!chromeVisible && !showSkipIntroTip && chromeAlpha <= 0.005f) return

    val chromeModifier = Modifier
        .drawWithContent { if (chromeAlpha > 0.005f) drawContent() }
        .graphicsLayer {
            alpha = chromeAlpha
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }
    val chromeLayeredModifier = Modifier
        .drawWithContent { if (chromeAlpha > 0.005f) drawContent() }
        .graphicsLayer { alpha = chromeAlpha }

    val danmakuPillFocus = remember { FocusRequester() }
    val infoPillFocus = remember { FocusRequester() }
    val panelEntryFocus = remember { FocusRequester() }
    val firstPillFocus = danmakuPillFocus

    val hasEpisodes = episodes.isNotEmpty()
    val hasNextEpisode = !nextEpisodeGuid.isNullOrBlank()
    val hasEpisodeInfo = !currentEpisode?.overview.isNullOrBlank() || hasEpisodes

    // 焦点位于胶囊行或浮出面板时收起图标行（Prime 风格，避免下半屏臃肿）
    val hideBelowProgress by remember {
        derivedStateOf {
            overlay.focusRegion == TvPlayerFocusRegion.PILLS ||
                overlay.focusRegion == TvPlayerFocusRegion.PANEL
        }
    }
    val showBottomRow = !hideBelowProgress && chromeVisible

    // 响应「焦点送进浮出面板」请求
    LaunchedEffect(overlay.focusRequestTick, overlay.activePanel) {
        if (overlay.layer == TvPlayerLayer.CONTROLS &&
            overlay.focusRequestTarget == TvPlayerFocusTarget.PANEL &&
            overlay.activePanel != null
        ) {
            runCatching { panelEntryFocus.requestFocus() }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 底部 380dp 柔和渐变 Scrim（最深 0.72，保证白字高对比且不压黑半屏）
        Box(
            modifier = chromeModifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(TvPlayerMetrics.BottomScrimHeight)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.45f to Color.Black.copy(alpha = 0.36f),
                        1f to Color.Black.copy(alpha = TvPlayerMetrics.BottomScrimAlpha),
                    ),
                ),
        )

        // 顶部 180dp 影院信息栏（Logo/大标题 + 集副标题 + 轻量化规格行 + 右上时钟）
        TvPlayerTopInfo(
            seriesTitle = seriesTitle,
            episodeSubtitle = episodeSubtitle,
            logoUrl = logoUrl,
            danmakuStatus = danmakuStatus,
            playerState = playerState,
            titleHidden = overlay.activePanel != null,
            repository = repository,
            session = session,
            modifier = chromeModifier.align(Alignment.TopCenter),
        )

        // 底部主容器：控制行（面板 + 胶囊行 + 进度条 + 图标行）与底部选集条同位淡切（留足 26dp 过扫描安全距防底字裁切）
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(bottom = 26.dp),
        ) {
            // 控制行（未展开选集条时显示；或控制层隐去但需原位托住「跳过片头」胶囊时留布局）
            AnimatedVisibility(
                visible = !overlay.episodeStripExpanded || (!chromeVisible && showSkipIntroTip),
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(180)),
                modifier = Modifier.align(Alignment.BottomStart),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = TvPlayerMetrics.HorizontalPad),
                ) {
                    // L2 吸底浮出面板（弹幕列表 / 本集简介）
                    TvPlayerFloatingPanelHost(
                        activePanel = if (chromeVisible && !overlay.isScrubbing) overlay.activePanel else null,
                        danmakuItems = danmakuItems,
                        positionSec = positionSec,
                        currentEpisode = currentEpisode,
                        seriesTitle = seriesTitle,
                        episodeSubtitle = episodeSubtitle,
                        hasEpisodes = hasEpisodes,
                        panelEntryFocus = panelEntryFocus,
                        downToPillFocus = when (overlay.activePanel) {
                            TvPlayerPanel.DANMAKU_LIST -> danmakuPillFocus
                            TvPlayerPanel.EPISODE_INFO -> infoPillFocus
                            null -> firstPillFocus
                        },
                        onFocusedRegion = { overlay.focusRegion = TvPlayerFocusRegion.PANEL },
                        onJumpToDanmaku = { sec ->
                            onSeekTo(sec)
                            overlay.activePanel = null
                            overlay.focusRegion = TvPlayerFocusRegion.PROGRESS
                            overlay.requestFocusTarget(TvPlayerFocusTarget.PROGRESS)
                        },
                        onExpandEpisodes = { overlay.expandEpisodeStrip() },
                        modifier = chromeLayeredModifier.padding(bottom = 12.dp),
                    )

                    // 上行：胶囊行 + 右侧底边对齐的「跳过片头」浮层胶囊
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = TvPlayerMetrics.ProgressRowGap),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        // 左侧胶囊组：拖拽预览时隐形（让位给圆点上方时间气泡）
                        val pillsAlpha by animateFloatAsState(
                            targetValue = if (overlay.isScrubbing) 0f else 1f,
                            animationSpec = tween(140),
                            label = "pills_scrub_alpha",
                        )
                        Row(
                            modifier = chromeModifier
                                .weight(1f)
                                .graphicsLayer { alpha = pillsAlpha }
                                .onFocusChanged { if (it.hasFocus) overlay.focusRegion = TvPlayerFocusRegion.PILLS }
                                .focusProperties { down = progressFocus }
                                .focusRestorer()
                                .focusGroup(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // 胶囊 1：弹幕列表（聚焦上方吸底浮出当前时间附近弹幕，确定进列表）
                            TvPlayerPillShell(
                                onClick = {
                                    overlay.activePanel = TvPlayerPanel.DANMAKU_LIST
                                    overlay.requestFocusTarget(TvPlayerFocusTarget.PANEL)
                                },
                                activeBorder = overlay.activePanel == TvPlayerPanel.DANMAKU_LIST &&
                                    overlay.focusRegion == TvPlayerFocusRegion.PANEL,
                                onFocusChanged = { focused ->
                                    if (focused) {
                                        overlay.focusRegion = TvPlayerFocusRegion.PILLS
                                        overlay.activePanel = TvPlayerPanel.DANMAKU_LIST
                                    }
                                },
                                modifier = Modifier
                                    .focusRequester(danmakuPillFocus)
                                    .focusProperties {
                                        canFocus = chromeVisible && !overlay.isScrubbing
                                        down = progressFocus
                                    },
                            ) { _ ->
                                TvAnimatedIcon(
                                    imageVector = Icons.Rounded.ChatBubbleOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(TvPlayerMetrics.PillIconSize),
                                )
                                Text(
                                    text = if (danmakuItems.isNotEmpty()) "弹幕 ${danmakuItems.size}" else "弹幕",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }

                            // 胶囊 2：本集简介 / 剧集（聚焦上方浮出本集简介，确定直接展开 16:9 选集条）
                            if (hasEpisodeInfo) {
                                TvPlayerPillShell(
                                    onClick = {
                                        if (hasEpisodes) {
                                            overlay.expandEpisodeStrip()
                                        } else {
                                            overlay.activePanel = TvPlayerPanel.EPISODE_INFO
                                            overlay.requestFocusTarget(TvPlayerFocusTarget.PANEL)
                                        }
                                    },
                                    activeBorder = overlay.activePanel == TvPlayerPanel.EPISODE_INFO &&
                                        overlay.focusRegion == TvPlayerFocusRegion.PANEL,
                                    onFocusChanged = { focused ->
                                        if (focused) {
                                            overlay.focusRegion = TvPlayerFocusRegion.PILLS
                                            overlay.activePanel = TvPlayerPanel.EPISODE_INFO
                                        }
                                    },
                                    modifier = Modifier
                                        .focusRequester(infoPillFocus)
                                        .focusProperties {
                                            canFocus = chromeVisible && !overlay.isScrubbing
                                            down = progressFocus
                                        },
                                ) { _ ->
                                    TvAnimatedIcon(
                                        imageVector = Icons.Rounded.Info,
                                        contentDescription = null,
                                        modifier = Modifier.size(TvPlayerMetrics.PillIconSize),
                                    )
                                    Text(
                                        text = if (hasEpisodes) "本集与剧集" else "本集简介",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        // 右侧插槽：OP/ED 跳过胶囊（不受 chromeAlpha 隐藏影响，控制层淡出时原地悬浮！）
                        AnimatedVisibility(
                            visible = showSkipIntroTip && !overlay.isScrubbing,
                            enter = fadeIn(tween(180)),
                            exit = fadeOut(tween(160)),
                        ) {
                            TvPlayerPillShell(
                                onClick = onTriggerSkipIntro,
                                onFocusChanged = onSkipTipFocusedChanged,
                                modifier = Modifier
                                    .focusRequester(skipTipFocus)
                                    .focusProperties {
                                        if (chromeVisible) down = progressFocus
                                    },
                            ) { _ ->
                                TvAnimatedIcon(
                                    imageVector = Icons.Rounded.FastForward,
                                    contentDescription = null,
                                    modifier = Modifier.size(TvPlayerMetrics.PillIconSize),
                                )
                                Text(
                                    text = skipIntroLabel,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    // 中行：全宽精细进度条行（整行聚焦，上下键显式锚定胶囊首项与图标行首项）
                    TvPlayerProgressRow(
                        positionSec = positionSec,
                        durationSec = playerState.durationSec,
                        isScrubbing = overlay.isScrubbing,
                        scrubTargetSec = overlay.scrubTargetSec,
                        chapterRatios = chapterRatios,
                        onFocused = {
                            overlay.focusRegion = TvPlayerFocusRegion.PROGRESS
                            overlay.activePanel = null
                        },
                        modifier = chromeModifier
                            .focusRequester(progressFocus)
                            .focusProperties {
                                canFocus = chromeVisible
                                up = firstPillFocus
                                down = bottomRowFirstFocus
                            },
                    )

                    // 下行：极简图标行（聚焦胶囊/面板时优雅弹簧收起；禁用裁切避免底部标签被横削）
                    AnimatedVisibility(
                        visible = showBottomRow,
                        enter = expandVertically(
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            expandFrom = Alignment.Top,
                            clip = false,
                        ) + fadeIn(tween(180)),
                        exit = shrinkVertically(
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            shrinkTowards = Alignment.Top,
                            clip = false,
                        ) + fadeOut(tween(140)),
                    ) {
                        TvPlayerBottomIconRow(
                            overlay = overlay,
                            hasEpisodes = hasEpisodes,
                            hasNextEpisode = hasNextEpisode,
                            danmakuEnabled = danmakuEnabled,
                            skipOpStepSec = skipOpStepSec,
                            playerState = playerState,
                            firstButtonFocus = bottomRowFirstFocus,
                            upFocus = progressFocus,
                            onRestart = onRestart,
                            onNextEpisode = onNextEpisode,
                            onSkipOpForward = onSkipOpForward,
                            onExpandEpisodes = { overlay.expandEpisodeStrip() },
                            onToggleDanmaku = onToggleDanmaku,
                            onOpenDialog = onOpenDialog,
                            onToggleStats = onToggleStats,
                            modifier = chromeModifier.padding(top = TvPlayerMetrics.ProgressRowGap),
                        )
                    }
                }
            }

            // 底部 16:9 展开选集条（同时承载片尾「接下来播放」顺时针倒计时环）
            if (hasEpisodes) {
                TvPlayerEpisodeStrip(
                    visible = overlay.episodeStripExpanded && chromeVisible,
                    episodes = episodes,
                    currentEpisodeGuid = currentEpisodeGuid,
                    nextEpisodeGuid = nextEpisodeGuid,
                    countingDown = overlay.upNextCountdown,
                    countdownSeconds = overlay.upNextSecondsLeft,
                    countdownFraction = overlay.upNextProgress,
                    fallbackBackdrop = fallbackBackdrop,
                    repository = repository,
                    session = session,
                    focusRequestTick = overlay.focusRequestTick,
                    onFocusedRegion = { overlay.focusRegion = TvPlayerFocusRegion.EPISODES },
                    onSelectEpisode = onSelectEpisode,
                    modifier = chromeLayeredModifier.align(Alignment.BottomStart),
                )
            }
        }
    }
}

/**
 * 底部极简图标行（完全对照 izuko-tv TvPlayerBottomRow）：
 * 左半组：从头开始 / 下一集 / 快进跳过(85s) | 选集 / 弹幕开关 / 弹幕设置
 * 弹性留白
 * 右半组：字幕 / 音轨 / 倍速 / 画面比例（自描述文字反色钮） | 内核超分 / 播放统计
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvPlayerBottomIconRow(
    overlay: TvPlayerOverlayState,
    hasEpisodes: Boolean,
    hasNextEpisode: Boolean,
    danmakuEnabled: Boolean,
    skipOpStepSec: Int,
    playerState: PlayerUiState,
    firstButtonFocus: FocusRequester,
    upFocus: FocusRequester,
    onRestart: () -> Unit,
    onNextEpisode: () -> Unit,
    onSkipOpForward: () -> Unit,
    onExpandEpisodes: () -> Unit,
    onToggleDanmaku: () -> Unit,
    onOpenDialog: (TvPlayerDialog) -> Unit,
    onToggleStats: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val speedLabel = if (abs(playerState.speed - 1.0) < 0.04) {
        "倍速"
    } else {
        String.format(Locale.US, "%.2gx", playerState.speed)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged {
                if (it.hasFocus) {
                    overlay.focusRegion = TvPlayerFocusRegion.BOTTOM_ROW
                    overlay.activePanel = null
                }
            }
            .focusRestorer()
            .focusGroup()
            .focusProperties { up = upFocus },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 播放组：从头开始 / 下一集 / 快进 85s（首项左对齐防左侧文字越界裁切）
        TvPlayerIconButton(
            icon = Icons.Rounded.Replay,
            label = "从头开始",
            onClick = onRestart,
            iconSize = TvPlayerMetrics.IconSizeCompensated,
            labelAlignment = Alignment.TopStart,
            modifier = Modifier.focusRequester(firstButtonFocus),
        )
        if (hasNextEpisode) {
            TvPlayerIconButton(
                icon = Icons.Rounded.SkipNext,
                label = "下一集",
                onClick = onNextEpisode,
            )
        }
        TvPlayerIconButton(
            icon = Icons.Rounded.FastForward,
            label = "快进 ${skipOpStepSec}s",
            onClick = onSkipOpForward,
        )

        TvPlayerRowDivider()

        // 选集与弹幕组
        if (hasEpisodes) {
            TvPlayerIconButton(
                icon = Icons.Rounded.ViewCarousel,
                label = "剧集列表",
                onClick = onExpandEpisodes,
            )
        }
        TvPlayerIconButton(
            icon = if (danmakuEnabled) Icons.Rounded.Subtitles else Icons.Rounded.SubtitlesOff,
            label = if (danmakuEnabled) "关闭弹幕" else "开启弹幕",
            onClick = onToggleDanmaku,
            activeDot = danmakuEnabled,
        )
        TvPlayerIconButton(
            icon = Icons.Rounded.Tune,
            label = "弹幕设置",
            onClick = { onOpenDialog(TvPlayerDialog.DANMAKU_SETTINGS) },
        )

        Spacer(modifier = Modifier.weight(1f))

        // 自描述文字选项组（字幕 / 音轨 / 倍速 / 画面比例）
        TvPlayerTextOptionButton(
            text = "字幕",
            highlighted = playerState.currentSid > 0,
            onClick = { onOpenDialog(TvPlayerDialog.SUBTITLE) },
        )
        TvPlayerTextOptionButton(
            text = "音轨",
            onClick = { onOpenDialog(TvPlayerDialog.AUDIO) },
        )
        TvPlayerTextOptionButton(
            text = speedLabel,
            highlighted = abs(playerState.speed - 1.0) >= 0.04,
            onClick = { onOpenDialog(TvPlayerDialog.SPEED) },
        )
        TvPlayerTextOptionButton(
            text = playerState.aspectMode.label,
            onClick = { onOpenDialog(TvPlayerDialog.ASPECT) },
        )

        TvPlayerRowDivider()

        // 低频画质与统计组
        TvPlayerIconButton(
            icon = Icons.Rounded.AutoAwesome,
            label = "内核与画质",
            onClick = { onOpenDialog(TvPlayerDialog.ENGINE_SHADER) },
        )
        TvPlayerIconButton(
            icon = Icons.Outlined.Analytics,
            label = if (overlay.showPlayerStats) "隐藏统计" else "播放统计",
            onClick = onToggleStats,
            activeDot = overlay.showPlayerStats,
            labelAlignment = Alignment.TopEnd,
        )
    }
}

/**
 * L2 吸底浮出面板宿主（对标 izuko-tv TvPlayerPanelHost）：
 * 宽 420dp，定位在胶囊行正上方吸底展示，聚焦底项按下键精准退回原胶囊。
 */
@Composable
private fun TvPlayerFloatingPanelHost(
    activePanel: TvPlayerPanel?,
    danmakuItems: List<DanmakuItem>,
    positionSec: Double,
    currentEpisode: FnEpisode?,
    seriesTitle: String,
    episodeSubtitle: String,
    hasEpisodes: Boolean,
    panelEntryFocus: FocusRequester,
    downToPillFocus: FocusRequester,
    onFocusedRegion: () -> Unit,
    onJumpToDanmaku: (Double) -> Unit,
    onExpandEpisodes: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = activePanel,
        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
        label = "tv_player_floating_panel",
        modifier = modifier,
    ) { panel ->
        when (panel) {
            null -> Unit

            TvPlayerPanel.DANMAKU_LIST -> {
                // 选取当前播放时间附近的弹幕（按时间倒序吸底，最下面是最接近此刻的弹幕）
                val nearby = remember(danmakuItems, (positionSec / 4.0).toInt()) {
                    if (danmakuItems.isEmpty()) {
                        emptyList()
                    } else {
                        val window = danmakuItems.filter { it.timeSec <= positionSec + 30.0 }
                        val slice = if (window.size >= 8) window.takeLast(32) else danmakuItems.take(32)
                        slice.asReversed()
                    }
                }
                if (nearby.isEmpty()) {
                    PanelEmptyHint(text = "当前暂无可浏览的弹幕")
                } else {
                    LazyColumn(
                        reverseLayout = true,
                        modifier = Modifier
                            .width(420.dp)
                            .heightIn(max = 260.dp)
                            .onFocusChanged { if (it.hasFocus) onFocusedRegion() }
                            .focusGroup(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(vertical = 2.dp),
                    ) {
                        itemsIndexed(
                            items = nearby,
                            key = { idx, item -> "dm_${idx}_${item.timeSec}_${item.text.hashCode()}" },
                        ) { index, item ->
                            FloatingDanmakuRow(
                                item = item,
                                onClick = { onJumpToDanmaku(item.timeSec) },
                                modifier = Modifier
                                    .then(if (index == 0) Modifier.focusRequester(panelEntryFocus) else Modifier)
                                    .then(
                                        if (index == 0) {
                                            Modifier.focusProperties { down = downToPillFocus }
                                        } else {
                                            Modifier
                                        },
                                    ),
                            )
                        }
                    }
                }
            }

            TvPlayerPanel.EPISODE_INFO -> {
                val shape = RoundedCornerShape(14.dp)
                val interactionSource = remember { MutableInteractionSource() }
                val focused by interactionSource.collectIsFocusedAsState()
                Column(
                    modifier = Modifier
                        .width(440.dp)
                        .clip(shape)
                        .background(if (focused) Color.Black.copy(alpha = 0.80f) else Color.Black.copy(alpha = 0.58f))
                        .border(
                            width = if (focused) 1.5.dp else 0.8.dp,
                            color = if (focused) Color.White else Color.White.copy(alpha = 0.16f),
                            shape = shape,
                        )
                        .focusRequester(panelEntryFocus)
                        .focusProperties { down = downToPillFocus }
                        .onFocusChanged { if (it.hasFocus) onFocusedRegion() }
                        .tvClickable(
                            interactionSource = interactionSource,
                            indication = null,
                            useExplicitIndication = true,
                            onClick = { if (hasEpisodes) onExpandEpisodes() },
                        )
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = episodeSubtitle.ifBlank { seriesTitle },
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val overview = currentEpisode?.overview.orEmpty().trim()
                    Text(
                        text = overview.ifBlank { if (hasEpisodes) "按确定键展开全部剧集列表" else "暂无本集剧情简介" },
                        color = Color.White.copy(alpha = 0.76f),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!currentEpisode?.airDate.isNullOrBlank()) {
                        Text(
                            text = "首播 ${currentEpisode?.airDate}",
                            color = Color.White.copy(alpha = 0.52f),
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingDanmakuRow(
    item: DanmakuItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (focused) Color.Black.copy(alpha = 0.82f) else Color.Black.copy(alpha = 0.55f))
            .border(
                width = if (focused) 1.5.dp else 0.dp,
                color = if (focused) Color.White else Color.Transparent,
                shape = shape,
            )
            .tvClickable(
                interactionSource = interactionSource,
                indication = null,
                useExplicitIndication = true,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = formatClock(item.timeSec),
            color = Color.White.copy(alpha = if (focused) 0.86f else 0.58f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = item.text,
            color = Color.White,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun PanelEmptyHint(text: String) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            color = Color.White.copy(alpha = 0.72f),
            fontSize = 13.sp,
        )
    }
}
