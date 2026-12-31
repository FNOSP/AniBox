package com.anibox.tv.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * ExoPlayer 兼容直通模式专用大屏文字字幕叠层：
 * - 填补 Media3 ExoPlayer 纯 SurfaceView 渲染下缺少内嵌字幕画面的空白，
 *   让 Android 5.0–7.1 锁定 ExoPlayer 的老电视盒子以及 Android 8.0+ 杜比视界直通模式都能正常显示内封/外挂文字字幕；
 * - 遵循客厅 3 米可读性（高对比纯白粗体 + 柔和暗透底衬 + 双层阴影），不抢夺遥控器焦点。
 */
@Composable
internal fun TvExoSubtitleOverlay(
    cues: List<String>,
    subtitleScale: Float,
    modifier: Modifier = Modifier,
    bottomPaddingDp: Int = 52,
) {
    if (cues.isEmpty()) return
    val clampedScale = subtitleScale.coerceIn(0.65f, 2.0f)
    val fontSizeSp = (26f * clampedScale).coerceIn(18f, 48f)
    val lineHeightSp = (fontSizeSp * 1.28f)

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 64.dp)
            .padding(bottom = bottomPaddingDp.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(0.86f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            cues.forEach { line ->
                if (line.isNotBlank()) {
                    Text(
                        text = line,
                        color = Color.White,
                        fontSize = fontSizeSp.sp,
                        lineHeight = lineHeightSp.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        style = TextStyle(
                            shadow = Shadow(
                                color = Color.Black.copy(alpha = 0.92f),
                                offset = Offset(0f, 2f),
                                blurRadius = 6f,
                            ),
                        ),
                        modifier = Modifier
                            .padding(vertical = 2.dp)
                            .background(
                                color = Color.Black.copy(alpha = 0.48f),
                                shape = RoundedCornerShape(8.dp),
                            )
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}
