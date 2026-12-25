package com.anibox.mobile.ui.detail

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.model.TmdbDetailExtras
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxSpace

private enum class ArtworkCategory(val roleKey: String, val label: String) {
    STILL("backdrop", "剧照"),
    POSTER("poster", "海报"),
    LOGO("logo", "Logo"),
}

/**
 * 详情页「剧照与艺术图」模块（对齐桌面端 PolarisArtwork，无边框设计）：
 * - 支持剧照 / 海报 / Logo 分类切换；
 * - 已选定偏好图自动置顶第 1 位并标「当前」微胶囊；
 * - 点击任意一张打开全屏灯箱，可设为当前默认图并实时替换详情页对应展示。
 */
@Composable
fun DetailArtworkSection(
    extras: TmdbDetailExtras?,
    artworkPicks: DetailArtworkPicks,
    loading: Boolean,
    repository: FnMediaRepository,
    session: FnSession,
    cardBg: Color,
    onOpenLightbox: (ArtworkLightboxState) -> Unit,
) {
    val palette = AniBoxColors.palette
    var category by remember { mutableStateOf(ArtworkCategory.STILL) }

    val pickedUrl = when (category) {
        ArtworkCategory.STILL -> artworkPicks.backdrop
        ArtworkCategory.POSTER -> artworkPicks.poster
        ArtworkCategory.LOGO -> artworkPicks.logo
    }

    val rawUrls = when (category) {
        ArtworkCategory.STILL -> extras?.backdrops.orEmpty()
        ArtworkCategory.POSTER -> extras?.posters.orEmpty()
        ArtworkCategory.LOGO -> extras?.logos.orEmpty()
    }

    // 对齐桌面端 PolarisArtwork：已选定偏好图置顶第 1 位并去重
    val activeUrls = remember(rawUrls, pickedUrl) {
        if (!pickedUrl.isNullOrBlank()) {
            listOf(pickedUrl) + rawUrls.filter { it != pickedUrl }
        } else {
            rawUrls
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 无边框分类切换胶囊
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AniBoxSpace.lg),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ArtworkCategory.entries.forEach { cat ->
                val count = when (cat) {
                    ArtworkCategory.STILL -> extras?.backdrops?.size ?: 0
                    ArtworkCategory.POSTER -> extras?.posters?.size ?: 0
                    ArtworkCategory.LOGO -> extras?.logos?.size ?: 0
                }
                val selected = cat == category
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (selected) palette.primary else cardBg)
                        .clickable { category = cat }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = if (count > 0) "${cat.label} $count" else cat.label,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) palette.primaryOn else palette.text1,
                    )
                }
            }
        }

        if (activeUrls.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AniBoxSpace.lg)
                    .clip(RoundedCornerShape(14.dp))
                    .background(cardBg)
                    .padding(18.dp),
            ) {
                Text(
                    text = if (loading) "正在拉取 TMDB 剧照与艺术图..." else "暂无${category.label}数据",
                    fontSize = 13.sp,
                    color = palette.text2,
                )
            }
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = AniBoxSpace.lg),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(activeUrls, key = { idx, url -> "${idx}_$url" }) { idx, url ->
                    val widthDp = if (category == ArtworkCategory.POSTER) 114.dp else 210.dp
                    val ratio = if (category == ArtworkCategory.POSTER) 2f / 3f else 16f / 9f
                    val isCurrentPicked = !pickedUrl.isNullOrBlank() && url == pickedUrl
                    Box(
                        modifier = Modifier
                            .width(widthDp)
                            .aspectRatio(ratio)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.bg2)
                            .clickable {
                                onOpenLightbox(
                                    ArtworkLightboxState(
                                        urls = activeUrls,
                                        initialIndex = idx,
                                        roleKey = category.roleKey,
                                        roleLabel = category.label,
                                    )
                                )
                            },
                    ) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = url,
                            width = 780,
                            contentScale = if (category == ArtworkCategory.LOGO) ContentScale.Fit else ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (isCurrentPicked) {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.primary)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = palette.primaryOn,
                                    modifier = Modifier.size(11.dp),
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = "当前",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.primaryOn,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
