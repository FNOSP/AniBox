package com.anibox.tv.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.data.TvIptvChannel
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/** 搜索页命中的直播电视频道统一模型（兼容 IPTV 订阅源与飞牛媒体库 LiveChannel，已按台名去重）。 */
internal sealed interface TvSearchLiveHit {
    val stableId: String
    val name: String
    val subtitle: String
    val logoUrl: String
    val isFavorite: Boolean

    data class Iptv(
        val channel: TvIptvChannel,
        override val isFavorite: Boolean,
    ) : TvSearchLiveHit {
        override val stableId: String get() = "iptv_${channel.id}"
        override val name: String get() = channel.name
        override val subtitle: String get() = "${channel.group}  ${channel.sources.size} 条线路"
        override val logoUrl: String get() = channel.logoUrl
    }

    data class FnLive(
        val item: FnMediaItem,
    ) : TvSearchLiveHit {
        override val stableId: String get() = "fnlive_${item.guid}"
        override val name: String get() = item.title
        override val subtitle: String get() = "飞牛电视直播源"
        override val logoUrl: String get() = item.posterPath.orEmpty()
        override val isFavorite: Boolean get() = false
    }
}

/**
 * 搜索页网格内的直播电视频道横卡：
 * - 与直播大厅保持一致的浅灰毛玻璃与台标视觉；
 * - 网格内占 2 列宽度，确保长频道名（如 CCTV5+体育赛事）完整展示不挤占截断。
 */
@Composable
internal fun TvSearchLiveChannelTile(
    hit: TvSearchLiveHit,
    repository: FnMediaRepository,
    session: FnSession?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    TvFocusCard(
        onClick = onClick,
        shape = RoundedCornerShape(TvMetrics.RadiusMd),
        focusedScale = 1.03f,
        modifier = modifier.height(92.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center,
            ) {
                if (hit.logoUrl.isNotBlank()) {
                    TvPosterImage(
                        repository = repository,
                        session = if (hit is TvSearchLiveHit.FnLive) session else null,
                        path = hit.logoUrl,
                        width = 160,
                        contentScale = ContentScale.Fit,
                        transparentFallback = true,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp),
                    )
                } else {
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.LiveTv,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = hit.name,
                    color = palette.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = hit.subtitle,
                    color = palette.textSecondary,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (hit.isFavorite) {
                TvAnimatedIcon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = "已收藏",
                    tint = palette.danger,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
