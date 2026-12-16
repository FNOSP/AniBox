package com.anibox.mobile.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Movie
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
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 统一的媒体条目卡片（支持电影/剧集海报、个人视频文件夹、个人视频、电视直播频道）。
 * 首页按库网格与媒体库详情页共用，保持一致的视觉层级与同心圆角。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaItemCard(
    title: String,
    type: String,
    imagePath: String?,
    repository: FnMediaRepository?,
    session: FnSession?,
    fallbackColorA: Color = Color(0xFF2B416E),
    fallbackColorB: Color = Color(0xFF131D33),
    imageWidth: Int = 480,
    onClick: () -> Unit,
    onMoreClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val isDirectory = type == "Directory" || type == "Folder"
    val isLive = type == "LiveChannel"
    val isPersonalVideo = type == "Video"
    val hasImage = !imagePath.isNullOrBlank()
    val cardShape = RoundedCornerShape(AniBoxRadius.md)
    val badgeShape = RoundedCornerShape(6.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .glasmioPressScale(pressedScale = 0.96f)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onMoreClick,
            ),
        verticalArrangement = Arrangement.spacedBy(AniBoxSpace.xs),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(cardShape)
                .border(0.6.dp, palette.border, cardShape),
        ) {
            if (hasImage) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = imagePath,
                    width = imageWidth,
                    fallbackColorA = fallbackColorA,
                    fallbackColorB = fallbackColorB,
                    contentScale = if (isLive) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (isLive) {
                                Modifier.background(
                                    if (palette.isDark) Color(0xFF161E2E) else Color(0xFFF1F5FB)
                                )
                            } else {
                                Modifier
                            }
                        ),
                )
            } else if (isDirectory || isLive || isPersonalVideo) {
                val bgBrush = when {
                    isDirectory -> Brush.linearGradient(
                        if (palette.isDark) {
                            listOf(Color(0xFF22304A), Color(0xFF151E30))
                        } else {
                            listOf(Color(0xFFEAF1FC), Color(0xFFDCE6F7))
                        }
                    )
                    isLive -> Brush.linearGradient(
                        if (palette.isDark) {
                            listOf(Color(0xFF1F2D45), Color(0xFF131B2B))
                        } else {
                            listOf(Color(0xFFEDF2FA), Color(0xFFE0E8F5))
                        }
                    )
                    else -> Brush.linearGradient(
                        if (palette.isDark) {
                            listOf(Color(0xFF232B3A), Color(0xFF151A24))
                        } else {
                            listOf(Color(0xFFF0F3F8), Color(0xFFE2E7F0))
                        }
                    )
                }
                val iconTint = when {
                    isDirectory -> if (palette.isDark) Color(0xFF8AB4FF) else Color(0xFF3E63DD)
                    isLive -> if (palette.isDark) Color(0xFFE58A94) else Color(0xFFC62A2F)
                    else -> palette.text2
                }
                val iconVector = when {
                    isDirectory -> Icons.Rounded.Folder
                    isLive -> Icons.Rounded.LiveTv
                    else -> Icons.Rounded.Movie
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(bgBrush),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = iconVector,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(38.dp),
                    )
                }
            } else {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = null,
                    width = imageWidth,
                    fallbackColorA = fallbackColorA,
                    fallbackColorB = fallbackColorB,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // 文件夹有封面时左上角给轻量图标提示，直播频道左上角给克制的红点徽章
            if (isDirectory && hasImage) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(badgeShape)
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(13.dp),
                    )
                }
            } else if (isLive) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(badgeShape)
                        .background(Color.Black.copy(alpha = 0.58f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFE5484D)),
                    )
                    Text(
                        text = "直播",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }
            if (onMoreClick != null && !isDirectory && !isLive) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.52f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .clickable { onMoreClick() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = "更多操作",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        Text(
            text = title,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text0,
            maxLines = 2,
            lineHeight = 16.sp,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
