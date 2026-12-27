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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Folder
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
import com.anibox.core.model.FnLibrary
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPivotRow
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import java.util.Locale

/**
 * 2:3 电影海报墙横排（Apple TV 焦点浮起 + 白色微光外环 + 精简角标）。
 */
@Composable
fun TvMediaShelfRow(
    library: FnLibrary,
    items: List<FnMediaItem>,
    repository: FnMediaRepository,
    session: FnSession,
    onOpenItem: (FnMediaItem) -> Unit,
    onOpenLibrary: (FnLibrary) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val palette = TvThemeTokens.palette

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = library.name,
                color = palette.textPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            )
            TvActionPill(
                onClick = { onOpenLibrary(library) },
                horizontalPadding = 14.dp,
                verticalPadding = 6.dp,
            ) { _, fg ->
                Text(
                    text = "全部",
                    color = fg,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                TvAnimatedIcon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        TvPivotRow {
            items(items, key = { "${library.guid}_${it.guid}" }) { item ->
                TvMediaPosterTile(
                    item = item,
                    repository = repository,
                    session = session,
                    onClick = { onOpenItem(item) },
                )
            }
        }
    }
}

@Composable
fun TvMediaPosterTile(
    item: FnMediaItem,
    repository: FnMediaRepository,
    session: FnSession?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val isFolder = item.type == "Directory" || item.type == "Folder"

    Column(
        modifier = modifier.width(158.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TvFocusCard(
            onClick = onClick,
            shape = RoundedCornerShape(TvMetrics.RadiusMd),
            focusedScale = 1.06f,
            modifier = Modifier
                .width(158.dp)
                .height(234.dp),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                TvPosterImage(
                    repository = repository,
                    session = session,
                    path = item.posterPath ?: item.backdropPath,
                    width = 400,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (isFolder && item.posterPath.isNullOrBlank()) {
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(44.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(54.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.78f),
                            ),
                        ),
                )
                if (item.voteAverage > 0.0) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color(0xB8090C12))
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        TvAnimatedIcon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = palette.gold,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f", item.voteAverage),
                            color = palette.gold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                val tag = item.resolution.ifBlank { item.releaseYear }
                if (tag.isNotBlank()) {
                    Text(
                        text = tag,
                        color = Color.White.copy(alpha = 0.90f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }

        Text(
            text = item.title,
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}
