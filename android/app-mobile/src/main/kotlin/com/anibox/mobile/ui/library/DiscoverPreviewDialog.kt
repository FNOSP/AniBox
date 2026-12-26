package com.anibox.mobile.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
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
import androidx.compose.ui.window.Dialog
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import java.util.Locale

@Composable
fun DiscoverPreviewDialog(
    session: FnSession?,
    repository: FnMediaRepository?,
    tmdbItem: DiscoverMediaItem? = null,
    bgmItem: BgmCalendarItem? = null,
    onSearchInLib: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val title = tmdbItem?.title ?: bgmItem?.displayTitle.orEmpty()
    val originalTitle = tmdbItem?.originalTitle?.takeIf { it.isNotBlank() && it != title }
        ?: bgmItem?.name?.takeIf { it.isNotBlank() && it != title }
    val imageUrl = tmdbItem?.backdropUrl ?: tmdbItem?.posterUrl ?: bgmItem?.imageUrl
    val score = tmdbItem?.voteAverage ?: bgmItem?.score ?: 0.0
    val dateOrYear = tmdbItem?.date?.ifBlank { tmdbItem.year } ?: bgmItem?.airDate.orEmpty()
    val overview = tmdbItem?.overview?.ifBlank { "暂无剧情简介" } ?: "来源 Bangumi 每日放送表"
    val kindLabel = when {
        tmdbItem?.mediaType == "movie" -> "电影"
        tmdbItem != null -> "剧集"
        else -> "番剧"
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassSurface(cornerRadius = 22.dp, isDark = palette.isDark, strong = true)
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.90f else 0.94f))
                .verticalScroll(rememberScrollState()),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(palette.bg2),
            ) {
                if (!imageUrl.isNullOrBlank()) {
                    FnPosterImage(
                        repository = repository,
                        session = session,
                        path = imageUrl,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.55f to Color.Transparent,
                                1f to palette.bg1.copy(alpha = 0.85f),
                            )
                        ),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .size(30.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0x66000000))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                if (!originalTitle.isNullOrBlank()) {
                    Text(
                        text = originalTitle,
                        fontSize = 12.sp,
                        color = palette.text2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(palette.primarySoft)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text(kindLabel, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = palette.primary)
                    }
                    if (score > 0.1) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = null,
                                tint = Color(0xFFF5B400),
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f", score),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                            )
                        }
                    }
                    if (dateOrYear.isNotBlank()) {
                        Text(text = dateOrYear, fontSize = 12.sp, color = palette.text2)
                    }
                }
                Text(
                    text = overview,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = palette.text1,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.primary)
                            .clickable {
                                onDismiss()
                                onSearchInLib(title)
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = palette.primaryOn,
                                modifier = Modifier.size(16.dp),
                            )
                            Text("在媒体库与全库检索", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                        }
                    }
                }
            }
        }
    }
}
