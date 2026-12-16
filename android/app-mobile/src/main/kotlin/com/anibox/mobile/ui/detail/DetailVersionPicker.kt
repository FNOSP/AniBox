package com.anibox.mobile.ui.detail

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaVersion
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 详情页多版本选择器（仅在存在 2 个及以上可选版本时显示）：
 * - 无边框胶囊横滑选择，支持 4K DV / 1080P / STRM 等多文件版本切换；
 * - 选中态使用纯单色高对比底色，无刺眼蓝块、不用中点分隔符。
 */
@Composable
internal fun DetailVersionPicker(
    versions: List<FnMediaVersion>,
    selectedMediaGuid: String?,
    onSelectVersion: (FnMediaVersion) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (versions.size <= 1) return
    val palette = AniBoxColors.palette
    val activeGuid = selectedMediaGuid ?: versions.first().mediaGuid

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "版本",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text2,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            versions.forEach { ver ->
                val selected = ver.mediaGuid == activeGuid
                val bg by animateColorAsState(
                    targetValue = if (selected) {
                        if (palette.isDark) Color.White else Color(0xFF161A23)
                    } else {
                        if (palette.isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)
                    },
                    animationSpec = tween(180),
                    label = "verBg_${ver.mediaGuid}",
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) {
                        if (palette.isDark) Color(0xFF141821) else Color.White
                    } else {
                        palette.text0
                    },
                    animationSpec = tween(180),
                    label = "verFg_${ver.mediaGuid}",
                )
                val subFg = fg.copy(alpha = if (selected) 0.72f else 0.62f)
                val sizeTag = formatVersionSize(ver.sizeBytes)
                val secondary = buildList {
                    if (sizeTag.isNotBlank()) add(sizeTag)
                    if (ver.isStrm && !ver.label.contains("STRM", ignoreCase = true)) add("STRM")
                }.joinToString("  ")

                Column(
                    modifier = Modifier
                        .glasmioPressScale(0.96f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(bg)
                        .clickable { onSelectVersion(ver) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = ver.label,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (secondary.isNotBlank()) {
                        Text(
                            text = secondary,
                            fontSize = 11.sp,
                            color = subFg,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

private fun formatVersionSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    if (gb >= 1.0) return String.format("%.1f GB", gb)
    val mb = bytes / (1024.0 * 1024.0)
    return String.format("%.0f MB", mb)
}
