package com.anibox.mobile.ui.person

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.skeletonShimmer
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import java.util.Locale

/**
 * 单张参演作品海报卡（对齐手机端 RecommendationsGrid + 桌面端 PersonWorkCard 信息密度）。
 */
@Composable
fun PersonWorkCard(
    entry: PersonWorkEntry,
    repository: FnMediaRepository,
    session: FnSession,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val work = entry.work
    val posterPath = work.posterUrl?.takeIf { it.isNotBlank() } ?: entry.libraryItem?.posterPath
    val roleText = work.character.ifBlank { work.job }
        .replace(Regex("\\s*\\(voice\\)\\s*$", RegexOption.IGNORE_CASE), "")
        .trim()
    val metaLine = buildList {
        if (work.year.isNotBlank()) add(work.year)
        if (work.mediaType == "movie") {
            add("电影")
        } else if (work.episodeCount > 0) {
            add("${work.episodeCount} 集")
        } else {
            add("剧集")
        }
    }.joinToString(" / ")

    Column(
        modifier = modifier.clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(AniBoxRadius.md))
                .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)),
        ) {
            if (!posterPath.isNullOrBlank()) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = posterPath,
                    width = 342,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = work.title.take(1).ifBlank { "?" },
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text2,
                    )
                }
            }

            if (entry.owned) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xE62E6BE6))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "库内",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            } else if (work.voteAverage > 0.0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xB3000000))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = String.format(Locale.US, "%.1f", work.voteAverage),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }

            if (roleText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.78f),
                            ),
                        )
                        .padding(start = 6.dp, end = 6.dp, top = 16.dp, bottom = 5.dp),
                ) {
                    Text(
                        text = roleText,
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.92f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Text(
            text = work.title.ifBlank { "未命名作品" },
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text0,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = metaLine,
            fontSize = 12.sp,
            color = palette.text2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun PersonSectionHeader(
    title: String,
    badge: String,
    horizontalPad: Dp,
    badgeAccent: Boolean = false,
) {
    val palette = AniBoxColors.palette
    val badgeBg = when {
        badgeAccent && palette.isDark -> Color(0x337CA8FF)
        badgeAccent -> Color(0x1F2E6BE6)
        palette.isDark -> Color.White.copy(alpha = 0.08f)
        else -> Color.Black.copy(alpha = 0.06f)
    }
    val badgeFg = when {
        badgeAccent && palette.isDark -> Color(0xFF9EC0FF)
        badgeAccent -> Color(0xFF2E6BE6)
        else -> palette.text1
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = palette.text0,
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(AniBoxRadius.pill))
                .background(badgeBg)
                .padding(horizontal = 8.dp, vertical = 2.dp),
        ) {
            Text(
                text = badge,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = badgeFg,
            )
        }
    }
}

@Composable
fun PersonFilterChips(
    active: PersonWorkFilter,
    totalCount: Int,
    seriesCount: Int,
    movieCount: Int,
    horizontalPad: Dp,
    cardBg: Color,
    onSelect: (PersonWorkFilter) -> Unit,
) {
    val palette = AniBoxColors.palette
    val options = listOf(
        Triple(PersonWorkFilter.ALL, "全部", totalCount),
        Triple(PersonWorkFilter.SERIES, "剧集", seriesCount),
        Triple(PersonWorkFilter.MOVIE, "电影", movieCount),
    )
    LazyRow(
        contentPadding = PaddingValues(horizontal = horizontalPad),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(options, key = { it.first.name }) { (filter, label, count) ->
            val selected = filter == active
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(AniBoxRadius.pill))
                    .background(if (selected) palette.primary else cardBg)
                    .clickable { onSelect(filter) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "$label $count",
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) palette.primaryOn else palette.text1,
                )
            }
        }
    }
}

@Composable
fun PersonWorksSkeletonRow(
    columns: Int,
    horizontalPad: Dp,
) {
    val palette = AniBoxColors.palette
    val baseColor = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.07f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        repeat(columns) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(AniBoxRadius.md))
                        .background(baseColor)
                        .skeletonShimmer(isDark = palette.isDark),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.76f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(baseColor)
                        .skeletonShimmer(isDark = palette.isDark),
                )
                Spacer(modifier = Modifier.height(2.dp))
            }
        }
    }
}
