package com.anibox.mobile.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.core.model.TraktWatchHistorySummary
import com.anibox.core.network.TraktClient
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import java.util.Locale

@Composable
fun TraktHistoryDialog(
    traktClient: TraktClient,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    var loading by remember { mutableStateOf(true) }
    var summary by remember { mutableStateOf<TraktWatchHistorySummary?>(null) }

    LaunchedEffect(Unit) {
        loading = true
        summary = traktClient.fetchWatchHistory()
        loading = false
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(if (palette.isDark) Color(0xFF151926) else Color(0xFFF7F9FC))
                .border(1.dp, palette.border, RoundedCornerShape(22.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Trakt 观看历史", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = palette.text0)
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = palette.text0, modifier = Modifier.size(16.dp))
                }
            }

            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.4.dp, color = palette.primary)
                }
            } else if (summary == null || summary!!.entries == 0) {
                Text(
                    text = "暂无最近观看记录",
                    fontSize = 13.sp,
                    color = palette.text2,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            } else {
                val s = summary!!
                val hours = s.totalMinutes / 60.0
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatMiniCell(String.format(Locale.US, "%.1fh", hours), "近百条时长", Modifier.weight(1f))
                    StatMiniCell("${s.episodes}", "剧集集数", Modifier.weight(1f))
                    StatMiniCell("${s.movies}", "电影部数", Modifier.weight(1f))
                    StatMiniCell("${s.activeDays}", "活跃天数", Modifier.weight(1f))
                }

                if (s.topTitles.isNotEmpty()) {
                    Text("常看作品", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = palette.text1)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        s.topTitles.forEachIndexed { idx, t ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .liquidGlassSurface(cornerRadius = 10.dp, isDark = palette.isDark)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${idx + 1}. ${t.title}",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.text0,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${t.plays} 次  ${t.minutes}m",
                                    fontSize = 11.5.sp,
                                    color = palette.text2,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatMiniCell(value: String, label: String, modifier: Modifier = Modifier) {
    val palette = AniBoxColors.palette
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .liquidGlassSurface(cornerRadius = 12.dp, isDark = palette.isDark)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = palette.text0)
        Text(label, fontSize = 10.sp, color = palette.text2)
    }
}
