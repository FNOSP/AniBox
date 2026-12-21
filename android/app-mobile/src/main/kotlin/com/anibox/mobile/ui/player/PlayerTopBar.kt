package com.anibox.mobile.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 播放器顶部透明悬浮栏：
 * - 左侧：返回 - 第几季第几集 + 集标题（统一字号、字重、纯白亮度与轻柔阴影）
 * - 右侧：省略号（视频详情）
 */
@Composable
fun PlayerTopBar(
    episodeTag: String,
    episodeTitle: String,
    shaderPreset: ShaderPreset,
    showRotateButton: Boolean = true,
    backgroundAudioEnabled: Boolean = false,
    onBack: () -> Unit,
    onToggleBackgroundAudio: () -> Unit = {},
    onTakeScreenshot: () -> Unit = {},
    onToggleOrientation: () -> Unit = {},
    onOpenShader: () -> Unit,
    onOpenStats: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val layout = LocalAniBoxLayout.current
    val isTabletUi = layout.smallestWidthDp >= 460 || (layout.widthDp >= 840 && layout.heightDp >= 460)
    val btnSize = if (isTabletUi) 48.dp else 36.dp
    val backIconSize = if (isTabletUi) 28.dp else 22.dp
    val moreIconSize = if (isTabletUi) 29.dp else 23.dp
    val titleSize = if (isTabletUi) 19.sp else 15.sp

    val fullHeading = listOf(episodeTag, episodeTitle)
        .filter { it.isNotBlank() }
        .joinToString("  ")

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to Color(0x88000000),
                    0.65f to Color(0x36000000),
                    1f to Color.Transparent,
                )
            )
            .padding(
                start = if (isTabletUi) 22.dp else 14.dp,
                end = if (isTabletUi) 24.dp else 16.dp,
                top = if (isTabletUi) 18.dp else 12.dp,
                bottom = if (isTabletUi) 28.dp else 22.dp,
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MpvControlButton(onClick = onBack, size = btnSize) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White,
                    modifier = Modifier.size(backIconSize),
                )
            }
            if (fullHeading.isNotBlank()) {
                Spacer(modifier = Modifier.width(if (isTabletUi) 10.dp else 6.dp))
                Text(
                    text = fullHeading,
                    style = TextStyle(
                        color = Color.White,
                        fontSize = titleSize,
                        fontWeight = FontWeight.Medium,
                        shadow = Shadow(
                            color = Color(0x66000000),
                            offset = Offset(0f, 1.5f),
                            blurRadius = 4f,
                        ),
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isTabletUi) 8.dp else 4.dp),
        ) {
            MpvControlButton(onClick = onToggleBackgroundAudio, size = btnSize) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = if (backgroundAudioEnabled) "关闭后台播放" else "开启后台播放",
                    tint = if (backgroundAudioEnabled) PlayerGlassTokens.SeekFg else Color.White,
                    modifier = Modifier.size(if (isTabletUi) 23.dp else 19.dp),
                )
            }
            MpvControlButton(onClick = onTakeScreenshot, size = btnSize) {
                Icon(
                    imageVector = Icons.Rounded.PhotoCamera,
                    contentDescription = "带弹幕截图",
                    tint = Color.White,
                    modifier = Modifier.size(if (isTabletUi) 23.dp else 19.dp),
                )
            }
            if (showRotateButton) {
                MpvControlButton(onClick = onToggleOrientation, size = btnSize) {
                    Icon(
                        imageVector = Icons.Rounded.ScreenRotation,
                        contentDescription = "切换横竖屏",
                        tint = Color.White,
                        modifier = Modifier.size(if (isTabletUi) 24.dp else 19.dp),
                    )
                }
            }
            MpvControlButton(onClick = onOpenStats, size = btnSize) {
                Icon(
                    imageVector = Icons.Rounded.MoreHoriz,
                    contentDescription = "视频详情与媒体统计",
                    tint = Color.White,
                    modifier = Modifier.size(moreIconSize),
                )
            }
            PlayerStatusCluster(isTabletUi = isTabletUi)
        }
    }
}
