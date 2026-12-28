package com.anibox.tv.ui.duanju

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.data.TvDuanjuItem
import com.anibox.tv.data.formatTvDuanjuClock
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * TV 端短剧 2:3 竖版大海报卡片：
 * - 复用 TvPosterImage（带 7 天磁盘缓存 + 分级内存 LRU 缓存，直连 NAS 代理封面）；
 * - 底部柔和渐暗底衬托已追集数/评分、总集数与进度条，聚焦平滑放大并浮现白框光晕。
 */
@Composable
internal fun TvDuanjuPosterCard(
    drama: TvDuanjuItem,
    favored: Boolean,
    recent: TvDuanjuItem?,
    repository: FnMediaRepository,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val lastEpIdx = recent?.lastEpIndex ?: drama.lastEpIndex
    val progress = recent?.progressRatio ?: drama.progressRatio

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TvFocusCard(
            onClick = onClick,
            shape = RoundedCornerShape(TvMetrics.RadiusMd),
            focusedScale = 1.055f,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                TvPosterImage(
                    repository = repository,
                    session = null,
                    path = drama.coverUrl.takeIf { it.isNotBlank() },
                    width = 420,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(64.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.78f),
                            ),
                        ),
                )

                if (favored) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.56f))
                            .padding(5.dp),
                    ) {
                        TvAnimatedIcon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = "已收藏",
                            tint = Color(0xFFFFD60A),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                if (lastEpIdx != null && lastEpIdx >= 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 8.dp, bottom = 9.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(palette.accent)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "第 ${lastEpIdx + 1} 集",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                } else if (drama.score.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 8.dp, bottom = 9.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "${drama.score} 分",
                            color = Color(0xFFFFD60A),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }

                if (drama.episodeCount > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 8.dp, bottom = 9.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "全 ${drama.episodeCount} 集",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }

                if (progress > 0.01f) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.5.dp)
                            .background(Color.Black.copy(alpha = 0.42f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(progress)
                                .background(palette.accent),
                        )
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = drama.title.ifBlank { "未命名短剧" },
                color = palette.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (drama.category.isNotBlank()) {
                Text(
                    text = drama.category,
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 短剧顶部「继续观看」横版快捷续播卡：一键直续上次集数与精准秒数。
 */
@Composable
internal fun TvDuanjuContinueCard(
    drama: TvDuanjuItem,
    repository: FnMediaRepository,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val epLabel = drama.lastEpIndex?.let { "续播 第 ${it + 1} 集" } ?: "继续观看"
    val timeHint = if (drama.lastPositionSec > 3.0) {
        "$epLabel  ${formatTvDuanjuClock(drama.lastPositionSec)}"
    } else {
        epLabel
    }

    TvFocusCard(
        onClick = onClick,
        shape = RoundedCornerShape(TvMetrics.RadiusMd),
        focusedScale = 1.04f,
        modifier = modifier
            .width(308.dp)
            .height(96.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(52.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(9.dp))
                    .background(palette.surface2),
            ) {
                TvPosterImage(
                    repository = repository,
                    session = null,
                    path = drama.coverUrl.takeIf { it.isNotBlank() },
                    width = 180,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = drama.title.ifBlank { "未命名短剧" },
                    color = palette.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = timeHint,
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (drama.progressRatio > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.16f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(drama.progressRatio)
                                .background(palette.accent),
                        )
                    }
                }
            }
        }
    }
}
