package com.anibox.tv.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.core.player.PlayerUiState
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import java.util.Locale

/**
 * Apple TV 风格底部磨砂控制条与顶部精简标题栏。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvPlayerOsdOverlay(
    visible: Boolean,
    title: String,
    danmakuStatus: String,
    danmakuEnabled: Boolean,
    hasEpisodes: Boolean,
    hasNextEpisode: Boolean,
    playerState: PlayerUiState,
    positionSec: Double,
    playButtonFocus: FocusRequester,
    onTogglePause: () -> Unit,
    onSeekBy: (Double) -> Unit,
    onNextEpisode: () -> Unit,
    onToggleDanmaku: () -> Unit,
    onOpenEpisodes: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val duration = playerState.durationSec.coerceAtLeast(1.0)
    val fraction = (positionSec / duration).toFloat().coerceIn(0f, 1f)

    Box(modifier = modifier.fillMaxSize()) {
        // 顶部柔和渐变标题栏
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn() + slideInVertically { -it / 2 },
            exit = fadeOut() + slideOutVertically { -it / 2 },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.76f),
                            1f to Color.Transparent,
                        ),
                    )
                    .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 26.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                    Text(
                        text = title.ifBlank { "AniBox 播放" },
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (danmakuStatus.isNotBlank()) {
                        Text(
                            text = danmakuStatus,
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OsdBadge(if (playerState.activeEngine == PlaybackEngineMode.EXOPLAYER) "Exo 直通" else "libmpv")
                    if (playerState.isDolbyVision) OsdBadge("Dolby Vision")
                    if (playerState.videoWidth > 0 && playerState.videoHeight > 0) {
                        OsdBadge("${playerState.videoWidth}×${playerState.videoHeight}")
                    }
                    if (playerState.speed != 1.0) {
                        OsdBadge(String.format(Locale.US, "%.2gx", playerState.speed))
                    }
                }
            }
        }

        // 底部磨砂播控栏
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.4f to Color.Black.copy(alpha = 0.56f),
                            1f to Color.Black.copy(alpha = 0.90f),
                        ),
                    )
                    .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 26.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 时间与进度条
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = formatClock(positionSec),
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = formatClock(playerState.durationSec),
                            color = palette.textSecondary,
                            fontSize = 14.sp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color.White.copy(alpha = 0.24f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(6.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(Color.White),
                        )
                    }
                }

                // 快捷播控按钮排
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRestorer()
                        .focusGroup(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvActionPill(
                            onClick = { onSeekBy(-15.0) },
                            horizontalPadding = 14.dp,
                            verticalPadding = 10.dp,
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.FastRewind, "快退", tint = fg, modifier = Modifier.size(18.dp))
                        }

                        TvActionPill(
                            onClick = onTogglePause,
                            primary = true,
                            horizontalPadding = 22.dp,
                            verticalPadding = 10.dp,
                            modifier = Modifier.focusRequester(playButtonFocus),
                        ) { _, fg ->
                            TvAnimatedIcon(
                                if (playerState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                if (playerState.isPlaying) "暂停" else "播放",
                                tint = fg,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = if (playerState.isPlaying) "暂停" else "播放",
                                color = fg,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }

                        TvActionPill(
                            onClick = { onSeekBy(15.0) },
                            horizontalPadding = 14.dp,
                            verticalPadding = 10.dp,
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.FastForward, "快进", tint = fg, modifier = Modifier.size(18.dp))
                        }

                        if (hasNextEpisode) {
                            TvActionPill(
                                onClick = onNextEpisode,
                                horizontalPadding = 16.dp,
                                verticalPadding = 10.dp,
                            ) { _, fg ->
                                TvAnimatedIcon(Icons.Rounded.SkipNext, "下一集", tint = fg, modifier = Modifier.size(18.dp))
                                Text("下一集", color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (hasEpisodes) {
                            TvActionPill(
                                onClick = onOpenEpisodes,
                                horizontalPadding = 16.dp,
                                verticalPadding = 10.dp,
                            ) { _, fg ->
                                TvAnimatedIcon(Icons.Rounded.List, "选集", tint = fg, modifier = Modifier.size(18.dp))
                                Text("选集", color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        TvActionPill(
                            onClick = onToggleDanmaku,
                            selected = danmakuEnabled,
                            horizontalPadding = 16.dp,
                            verticalPadding = 10.dp,
                        ) { _, fg ->
                            TvAnimatedIcon(
                                if (danmakuEnabled) Icons.Rounded.ChatBubble else Icons.Rounded.ChatBubbleOutline,
                                "弹幕",
                                tint = fg,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(if (danmakuEnabled) "弹幕 开" else "弹幕 关", color = fg, fontSize = 14.sp)
                        }
                        TvActionPill(
                            onClick = onOpenSettings,
                            horizontalPadding = 16.dp,
                            verticalPadding = 10.dp,
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.Tune, "设置", tint = fg, modifier = Modifier.size(18.dp))
                            Text("设置与音轨", color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OsdBadge(text: String) {
    val palette = TvThemeTokens.palette
    val shape = RoundedCornerShape(7.dp)
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.90f),
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(shape)
            .background(Color(0xA6141926))
            .border(0.8.dp, palette.glassBorder, shape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    )
}

internal fun formatClock(sec: Double): String {
    val total = sec.coerceAtLeast(0.0).toLong()
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
