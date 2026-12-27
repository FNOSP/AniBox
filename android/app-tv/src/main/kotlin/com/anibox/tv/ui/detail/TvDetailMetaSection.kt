package com.anibox.tv.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaVersion
import com.anibox.core.model.FnSession
import com.anibox.core.model.TmdbCastMember
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPivotRow
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import java.util.Locale

/**
 * 详情页多版本规格卡与演职员横排。
 */
@Composable
fun TvDetailVersionsRail(
    versions: List<FnMediaVersion>,
    selectedMediaGuid: String?,
    onSelectVersion: (FnMediaVersion) -> Unit,
) {
    if (versions.size <= 1) return
    val palette = TvThemeTokens.palette

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "媒体版本",
            color = palette.textPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = TvMetrics.OverscanHorizontal),
        )
        TvPivotRow {
            items(versions, key = { "ver_${it.mediaGuid}" }) { ver ->
                val active = ver.mediaGuid == selectedMediaGuid
                TvFocusCard(
                    onClick = { onSelectVersion(ver) },
                    shape = RoundedCornerShape(TvMetrics.RadiusMd),
                    focusedScale = 1.045f,
                    unfocusedBg = if (active) palette.accentSoft else palette.surface1,
                    modifier = Modifier
                        .width(240.dp)
                        .height(82.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = ver.label,
                            color = if (active) palette.accent else palette.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val spec = buildList {
                            if (ver.resolutionPx.isNotBlank()) add(ver.resolutionPx)
                            if (ver.containerFormat.isNotBlank()) add(ver.containerFormat)
                            if (ver.sizeBytes > 0L) add(formatSizeBytes(ver.sizeBytes))
                        }.joinToString("  ")
                        Text(
                            text = spec.ifBlank { ver.fileName },
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TvDetailCastRail(
    cast: List<TmdbCastMember>,
    repository: FnMediaRepository,
    session: FnSession?,
) {
    if (cast.isEmpty()) return
    val palette = TvThemeTokens.palette

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "演职员",
            color = palette.textPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = TvMetrics.OverscanHorizontal),
        )
        TvPivotRow {
            items(cast.take(18), key = { "cast_${it.id}_${it.name}" }) { person ->
                TvFocusCard(
                    onClick = {},
                    shape = RoundedCornerShape(TvMetrics.RadiusMd),
                    focusedScale = 1.05f,
                    unfocusedBg = palette.surface1,
                    modifier = Modifier
                        .width(126.dp)
                        .height(164.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TvPosterImage(
                            repository = repository,
                            session = session,
                            path = person.profileUrl,
                            width = 240,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(76.dp)
                                .clip(CircleShape),
                        )
                        Text(
                            text = person.name,
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (person.character.isNotBlank()) {
                            Text(
                                text = person.character,
                                color = palette.textMuted,
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatSizeBytes(bytes: Long): String {
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) {
        String.format(Locale.US, "%.2f GB", gb)
    } else {
        String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
    }
}
