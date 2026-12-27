package com.anibox.tv.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPivotRow
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * 16:9 宽屏继续观看横排（Apple TV 风格剧照卡片 + 精致进度条）。
 */
@Composable
fun TvContinueRow(
    items: List<FnMediaItem>,
    repository: FnMediaRepository,
    session: FnSession,
    onResume: (FnMediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val palette = TvThemeTokens.palette

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = "继续观看",
            color = palette.textPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = TvMetrics.OverscanHorizontal),
        )

        TvPivotRow {
            items(items, key = { "cont_${it.guid}" }) { item ->
                Column(
                    modifier = Modifier.width(276.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TvFocusCard(
                        onClick = { onResume(item) },
                        shape = RoundedCornerShape(TvMetrics.RadiusMd),
                        focusedScale = 1.055f,
                        modifier = Modifier
                            .width(276.dp)
                            .height(155.dp),
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            TvPosterImage(
                                repository = repository,
                                session = session,
                                path = item.backdropPath ?: item.posterPath,
                                width = 640,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(74.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            0f to Color.Transparent,
                                            1f to Color.Black.copy(alpha = 0.86f),
                                        ),
                                    ),
                            )
                            // 左下集数/剩余时间
                            val sub = buildContinueLabel(item)
                            if (sub.isNotBlank()) {
                                Text(
                                    text = sub,
                                    color = Color.White.copy(alpha = 0.90f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
                                )
                            }
                            // 底部极细高亮播放进度条
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                                    .height(3.5.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(Color.White.copy(alpha = 0.24f)),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(item.progress.coerceIn(0.03f, 1f))
                                        .height(3.5.dp)
                                        .clip(RoundedCornerShape(99.dp))
                                        .background(Color.White),
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.title,
                            color = palette.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

private fun buildContinueLabel(item: FnMediaItem): String {
    val ep = when {
        item.seasonNumber > 0 && item.episodeNumber > 0 -> "S${item.seasonNumber} E${item.episodeNumber}"
        item.episodeNumber > 0 -> "第 ${item.episodeNumber} 集"
        item.episodeTitle.isNotBlank() -> item.episodeTitle
        else -> ""
    }
    val remainMin = ((item.durationSec - item.watchedSec).coerceAtLeast(0.0) / 60.0).toInt()
    val remain = if (remainMin > 0) "剩余 $remainMin 分钟" else ""
    return listOf(ep, remain).filter { it.isNotBlank() }.joinToString("  ")
}
