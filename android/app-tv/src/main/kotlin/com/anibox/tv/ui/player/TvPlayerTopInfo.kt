package com.anibox.tv.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.core.player.PlayerUiState
import com.anibox.tv.app.TvImageCache
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Prime 影院顶部信息栏（对标 izuko-tv TvPlayerTopInfo + SystemTime）：
 * - 180dp 顶部柔和渐变 Scrim（0.64 -> 0）；
 * - 左上：作品透明 Logo（无则 28sp 大标题）+ 分集副标题（白 78%）+ 轻量媒体规格行（白 60%，不用中点）；
 * - 浮出面板打开时左侧标题块 200ms 柔和淡出让位给上方空间；
 * - 右上：极简实时系统时钟 HH:mm（带柔和投影，常驻右上不让位）。
 */
@Composable
internal fun TvPlayerTopInfo(
    seriesTitle: String,
    episodeSubtitle: String,
    logoUrl: String?,
    danmakuStatus: String,
    playerState: PlayerUiState,
    titleHidden: Boolean,
    repository: FnMediaRepository,
    session: FnSession?,
    modifier: Modifier = Modifier,
) {
    val titleAlpha by animateFloatAsState(
        targetValue = if (titleHidden) 0f else 1f,
        animationSpec = tween(durationMillis = 200),
        label = "tv_player_top_title_alpha",
    )
    val textShadow = remember {
        Shadow(
            color = Color.Black.copy(alpha = 0.55f),
            offset = Offset(0f, 1.5f),
            blurRadius = 6f,
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(TvPlayerMetrics.TopScrimHeight)
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = TvPlayerMetrics.TopScrimAlpha),
                    1f to Color.Transparent,
                ),
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvPlayerMetrics.HorizontalPad, vertical = 32.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer { alpha = titleAlpha },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val mainTitle = seriesTitle.ifBlank { episodeSubtitle }.ifBlank { "AniBox 播放" }
                val logoKey = TvImageCache.cacheKey(session, logoUrl, width = 920)
                var logoBitmap by remember(logoKey) { mutableStateOf(TvImageCache.peek(logoKey)) }
                LaunchedEffect(logoKey, repository) {
                    if (logoKey == null || logoUrl.isNullOrBlank()) {
                        logoBitmap = null
                        return@LaunchedEffect
                    }
                    val hit = TvImageCache.peek(logoKey)
                    if (hit != null) {
                        logoBitmap = hit
                    } else {
                        logoBitmap = TvImageCache.loadBitmap(repository, session, logoUrl, width = 920)
                    }
                }

                val readyLogo = logoBitmap
                if (readyLogo != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.48f)
                            .height(76.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Image(
                            bitmap = readyLogo.asImageBitmap(),
                            contentDescription = mainTitle,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    Text(
                        text = mainTitle,
                        color = Color.White,
                        style = TextStyle(
                            fontSize = 34.sp,
                            lineHeight = 42.sp,
                            fontWeight = FontWeight.Bold,
                            shadow = textShadow,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (episodeSubtitle.isNotBlank() && episodeSubtitle != mainTitle) {
                    Text(
                        text = episodeSubtitle,
                        color = Color.White.copy(alpha = 0.90f),
                        style = TextStyle(
                            fontSize = 20.sp,
                            lineHeight = 27.sp,
                            fontWeight = FontWeight.SemiBold,
                            shadow = textShadow,
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // 轻量化规格信息行（用清晰间距区分，不用中点也不堆厚重边框）
                val metaParts = remember(
                    playerState.activeEngine,
                    playerState.videoWidth,
                    playerState.videoHeight,
                    playerState.isDolbyVision,
                    playerState.speed,
                    danmakuStatus,
                ) {
                    buildList {
                        add(if (playerState.activeEngine == PlaybackEngineMode.EXOPLAYER) "Exo 直通" else "libmpv")
                        if (playerState.isDolbyVision) add("Dolby Vision")
                        if (playerState.videoWidth > 0 && playerState.videoHeight > 0) {
                            add("${playerState.videoWidth}×${playerState.videoHeight}")
                        }
                        if (kotlin.math.abs(playerState.speed - 1.0) > 0.04) {
                            add(String.format(Locale.US, "%.2gx", playerState.speed))
                        }
                        if (danmakuStatus.isNotBlank()) add(danmakuStatus)
                    }
                }
                if (metaParts.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        metaParts.forEach { part ->
                            Text(
                                text = part,
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(24.dp))

            TvPlayerSystemClock(textShadow = textShadow)
        }
    }
}

/**
 * 右上角极简系统时钟 HH:mm（每秒自更新，局限于本小组件重组）。
 */
@Composable
private fun TvPlayerSystemClock(textShadow: Shadow) {
    val formatter = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    var timeText by remember { mutableStateOf(formatter.format(Date())) }

    LaunchedEffect(Unit) {
        while (true) {
            timeText = formatter.format(Date())
            delay(5_000L)
        }
    }

    Text(
        text = timeText,
        color = Color.White.copy(alpha = 0.94f),
        style = TextStyle(
            fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold,
            shadow = textShadow,
        ),
        maxLines = 1,
    )
}
