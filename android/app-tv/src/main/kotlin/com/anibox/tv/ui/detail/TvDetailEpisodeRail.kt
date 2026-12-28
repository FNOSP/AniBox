package com.anibox.tv.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnSeason
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPivotRow
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * 详情页选季与 16:9 分集横排（带已看角标与播放进度细条）。
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun TvDetailEpisodeRail(
    seasons: List<FnSeason>,
    selectedSeasonGuid: String,
    episodes: List<FnEpisode>,
    fallbackBackdrop: String?,
    repository: FnMediaRepository,
    session: FnSession?,
    onSelectSeason: (FnSeason) -> Unit,
    onPlayEpisode: (FnEpisode) -> Unit,
) {
    if (seasons.isEmpty() && episodes.isEmpty()) return
    val palette = TvThemeTokens.palette

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "剧集列表",
                color = palette.textPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (seasons.size > 1) {
                FlowRow(
                    modifier = Modifier
                        .focusRestorer()
                        .focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    seasons.forEach { season ->
                        TvActionPill(
                            onClick = { onSelectSeason(season) },
                            selected = season.guid == selectedSeasonGuid,
                            horizontalPadding = 18.dp,
                            verticalPadding = 8.dp,
                        ) { _, fg ->
                            Text(season.title, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        if (episodes.isNotEmpty()) {
            TvPivotRow {
                items(episodes, key = { "ep_${it.guid}" }) { ep ->
                    Column(
                        modifier = Modifier.width(288.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TvFocusCard(
                            onClick = { onPlayEpisode(ep) },
                            shape = RoundedCornerShape(TvMetrics.RadiusMd),
                            focusedScale = 1.055f,
                            modifier = Modifier
                                .width(288.dp)
                                .height(162.dp),
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                TvPosterImage(
                                    repository = repository,
                                    session = session,
                                    path = ep.stillPath ?: fallbackBackdrop,
                                    width = 600,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .height(68.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                0f to Color.Transparent,
                                                1f to Color.Black.copy(alpha = 0.84f),
                                            ),
                                        ),
                                )
                                Text(
                                    text = if (ep.episodeNumber > 0) "第 ${ep.episodeNumber} 集" else ep.title,
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(start = 12.dp, bottom = 14.dp),
                                )
                                if (ep.watched) {
                                    TvAnimatedIcon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = "已看",
                                        tint = palette.success,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(10.dp)
                                            .size(22.dp),
                                    )
                                }
                                if (ep.progress > 0.01f && !ep.watched) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 7.dp)
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(99.dp))
                                            .background(Color.White.copy(alpha = 0.25f)),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(ep.progress.coerceIn(0.03f, 1f))
                                                .height(4.dp)
                                                .clip(RoundedCornerShape(99.dp))
                                                .background(Color.White),
                                        )
                                    }
                                }
                            }
                        }

                        Text(
                            text = ep.title,
                            color = palette.textPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (ep.overview.isNotBlank()) {
                            Text(
                                text = ep.overview,
                                color = palette.textMuted,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
