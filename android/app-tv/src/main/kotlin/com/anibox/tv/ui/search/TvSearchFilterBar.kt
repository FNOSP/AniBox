package com.anibox.tv.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * 搜索页右侧顶部筛选控制栏（独立表现层组件）：
 * - 「仅筛选已有资源」（默认开启）：关闭后放开检索 TMDB 全部影视片库；
 * - 「搜索直播电视源」（默认关闭）：开启后同步检索已配置的 IPTV 电视直播频道；
 * - 显式串联左右焦点，确保遥控器可从左侧输入框/清空钮一键右移直达两枚筛选开关。
 */
@Composable
internal fun TvSearchFilterBar(
    onlyLibraryResources: Boolean,
    includeLiveChannels: Boolean,
    compact: Boolean,
    totalHits: Int,
    showTotalHits: Boolean,
    firstFilterFocus: FocusRequester,
    onToggleOnlyLibrary: () -> Unit,
    onToggleIncludeLive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val liveFilterFocus = remember { FocusRequester() }
    val verticalPad = if (compact) 9.dp else 11.dp

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(if (compact) 46.dp else 52.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvActionPill(
                onClick = onToggleOnlyLibrary,
                selected = onlyLibraryResources,
                horizontalPadding = 16.dp,
                verticalPadding = verticalPad,
                modifier = Modifier
                    .focusRequester(firstFilterFocus)
                    .focusProperties { right = liveFilterFocus },
            ) { _, fg ->
                TvAnimatedIcon(
                    imageVector = if (onlyLibraryResources) {
                        Icons.Rounded.CheckCircle
                    } else {
                        Icons.Rounded.RadioButtonUnchecked
                    },
                    contentDescription = "仅筛选已有资源",
                    tint = fg,
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    text = "仅筛选已有资源",
                    color = fg,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            TvActionPill(
                onClick = onToggleIncludeLive,
                selected = includeLiveChannels,
                horizontalPadding = 16.dp,
                verticalPadding = verticalPad,
                modifier = Modifier
                    .focusRequester(liveFilterFocus)
                    .focusProperties { left = firstFilterFocus },
            ) { _, fg ->
                TvAnimatedIcon(
                    imageVector = if (includeLiveChannels) {
                        Icons.Rounded.CheckCircle
                    } else {
                        Icons.Rounded.RadioButtonUnchecked
                    },
                    contentDescription = "搜索直播电视源",
                    tint = fg,
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    text = "搜索直播电视源",
                    color = fg,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        if (showTotalHits && totalHits > 0) {
            Text(
                text = "共 $totalHits 项",
                color = palette.textSecondary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
