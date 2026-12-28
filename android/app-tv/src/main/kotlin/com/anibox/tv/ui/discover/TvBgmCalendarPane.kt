package com.anibox.tv.ui.discover

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.BgmCalendarDay
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import java.time.LocalDate

/**
 * Bangumi 每日新番放送表大屏视图（周一至周日切换 + 自动定位今日 + 已在库高亮）。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvBgmCalendarPane(
    session: FnSession?,
    days: List<BgmCalendarDay>,
    loading: Boolean,
    matchBgmInLibrary: (BgmCalendarItem) -> FnMediaItem?,
    onClickBgm: (BgmCalendarItem) -> Unit,
) {
    val palette = TvThemeTokens.palette
    val todayWeekday = remember { LocalDate.now().dayOfWeek.value }
    var selectedWeekday by remember { mutableIntStateOf(todayWeekday) }

    if (loading && days.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
        }
        return
    }

    val activeItems = remember(days, selectedWeekday) {
        days.firstOrNull { it.weekdayId == selectedWeekday }?.items.orEmpty()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 10.dp)
                .focusRestorer()
                .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val labels = listOf(1 to "周一", 2 to "周二", 3 to "周三", 4 to "周四", 5 to "周五", 6 to "周六", 7 to "周日")
            labels.forEach { (id, name) ->
                val text = if (id == todayWeekday) "$name 今天" else name
                TvActionPill(
                    onClick = { selectedWeekday = id },
                    selected = selectedWeekday == id,
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                ) { _, fg ->
                    Text(text, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (activeItems.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("当日暂无新番放送数据", color = palette.textSecondary, fontSize = 18.sp)
            }
        } else {
            val gridState = rememberLazyGridState()
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = 188.dp),
                contentPadding = PaddingValues(
                    start = TvMetrics.OverscanHorizontal,
                    end = TvMetrics.OverscanHorizontal,
                    top = 16.dp,
                    bottom = 44.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .tvVerticalFadingEdge(
                        gridState = gridState,
                        topFadeHeight = 24.dp,
                        bottomFadeHeight = 44.dp,
                    ),
            ) {
                items(activeItems, key = { "cal_${selectedWeekday}_${it.id}" }) { bgm ->
                    TvDiscoverPosterCard(
                        title = bgm.displayTitle,
                        imageUrl = bgm.imageUrl,
                        score = bgm.score,
                        subLabel = listOf(bgm.airTimeLabel, bgm.nextEpisodeLabel)
                            .filter { it.isNotBlank() }
                            .joinToString("  ")
                            .ifBlank { bgm.airDate },
                        inLibrary = matchBgmInLibrary(bgm) != null,
                        rankNumber = null,
                        session = session,
                        onClick = { onClickBgm(bgm) },
                    )
                }
            }
        }
    }
}
