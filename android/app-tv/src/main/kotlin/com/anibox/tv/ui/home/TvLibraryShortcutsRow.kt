package com.anibox.tv.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPivotRow
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * 媒体库快捷入口横排（对齐桌面端首页媒体库条，封面柔和透底 + 库名）。
 */
@Composable
fun TvLibraryShortcutsRow(
    libraries: List<FnLibrary>,
    itemsByLibrary: Map<String, List<FnMediaItem>>,
    repository: FnMediaRepository,
    session: FnSession,
    onOpenLibrary: (FnLibrary) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (libraries.isEmpty()) return
    val palette = TvThemeTokens.palette

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = "媒体库",
            color = palette.textPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = TvMetrics.OverscanHorizontal),
        )

        TvPivotRow {
            items(libraries, key = { "lib_short_${it.guid}" }) { lib ->
                val sample = itemsByLibrary[lib.guid].orEmpty().firstOrNull {
                    !it.backdropPath.isNullOrBlank() || !it.posterPath.isNullOrBlank()
                }
                TvFocusCard(
                    onClick = { onOpenLibrary(lib) },
                    shape = RoundedCornerShape(TvMetrics.RadiusMd),
                    focusedScale = 1.055f,
                    modifier = Modifier
                        .width(214.dp)
                        .height(104.dp),
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (sample != null) {
                            TvPosterImage(
                                repository = repository,
                                session = session,
                                path = sample.backdropPath ?: sample.posterPath,
                                width = 460,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            Color(0xD80A0E17),
                                            Color(0x8A101624),
                                        ),
                                    ),
                                ),
                        )
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = lib.name,
                                color = palette.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val count = lib.itemCount.takeIf { it > 0 } ?: itemsByLibrary[lib.guid]?.size ?: 0
                            if (count > 0) {
                                Text(
                                    text = "$count 部作品",
                                    color = palette.textSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
