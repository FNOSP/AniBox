package com.anibox.mobile.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.profile.SubtitleApiStore
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 播放器字幕面板扩展区：
 * - 时间轴偏移（sub-delay）微调
 * - 字幕颜色预设（原色 / 统一白色 / 统一金色）
 * - 导入手机本地外挂字幕（SRT / ASS / VTT）
 * - 在线字幕搜索与一键下载挂载（OpenSubtitles / SubDL）
 */
@Composable
fun PlayerSubtitleExtraSection(
    subtitleDelaySec: Double,
    subtitleColorPreset: String,
    defaultQuery: String,
    activeEpisodeNum: Int,
    onChangeDelay: (Double) -> Unit,
    onChangeColorPreset: (String) -> Unit,
    onImportLocalSubtitle: () -> Unit,
    onApplyOnlineSubtitle: (LocalSubtitleImportResult) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apiStore = remember(context) { SubtitleApiStore(context) }
    val apiConfig = remember(context) { apiStore.load() }

    var query by remember(defaultQuery) { mutableStateOf(defaultQuery) }
    var searching by remember { mutableStateOf(false) }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var hits by remember { mutableStateOf<List<OnlineSubtitleHit>>(emptyList()) }
    var statusMsg by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. 字幕时间偏移
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "时间偏移",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                val delayLabel = when {
                    kotlin.math.abs(subtitleDelaySec) < 0.05 -> "无偏移"
                    subtitleDelaySec > 0 -> String.format(Locale.US, "+%.1fs", subtitleDelaySec)
                    else -> String.format(Locale.US, "%.1fs", subtitleDelaySec)
                }
                Text(
                    text = delayLabel,
                    color = PlayerGlassTokens.SeekFg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SubActionChip(
                    label = "-0.5s",
                    onClick = { onChangeDelay(subtitleDelaySec - 0.5) },
                    modifier = Modifier.weight(1f),
                )
                SubActionChip(
                    label = "归零",
                    selected = kotlin.math.abs(subtitleDelaySec) < 0.05,
                    onClick = { onChangeDelay(0.0) },
                    modifier = Modifier.weight(1f),
                )
                SubActionChip(
                    label = "+0.5s",
                    onClick = { onChangeDelay(subtitleDelaySec + 0.5) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 2. 字幕颜色预设
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "字幕颜色",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SubActionChip(
                    label = "原色",
                    selected = subtitleColorPreset == "default",
                    onClick = { onChangeColorPreset("default") },
                    modifier = Modifier.weight(1f),
                )
                SubActionChip(
                    label = "统一白色",
                    selected = subtitleColorPreset == "white",
                    onClick = { onChangeColorPreset("white") },
                    modifier = Modifier.weight(1f),
                )
                SubActionChip(
                    label = "统一金色",
                    selected = subtitleColorPreset == "gold",
                    onClick = { onChangeColorPreset("gold") },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.6.dp)

        // 3. 本地外挂字幕导入
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .clickable(onClick = onImportLocalSubtitle)
                .padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.FolderOpen,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.90f),
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "加载本地字幕（SRT / ASS / VTT）",
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.6.dp)

        // 4. 在线字幕搜索与下载
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "在线字幕",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = apiConfig.summaryText(),
                    color = PlayerGlassTokens.MutedText,
                    fontSize = 12.sp,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = "输入片名搜索字幕",
                            color = PlayerGlassTokens.MutedText,
                            fontSize = 12.sp,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                        cursorBrush = SolidColor(PlayerGlassTokens.SeekFg),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(PlayerGlassTokens.SeekFg.copy(alpha = 0.24f))
                        .clickable(enabled = !searching) {
                            scope.launch {
                                searching = true
                                statusMsg = ""
                                val res = OnlineSubtitleClient.search(
                                    query = query,
                                    episodeNumber = activeEpisodeNum.takeIf { it > 0 },
                                    config = apiConfig,
                                )
                                res.onSuccess { list ->
                                    hits = list
                                    statusMsg = if (list.isEmpty()) "未找到匹配的在线字幕" else "找到 ${list.size} 条字幕"
                                }.onFailure { err ->
                                    hits = emptyList()
                                    statusMsg = err.message ?: "搜索失败"
                                }
                                searching = false
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (searching) {
                        CircularProgressIndicator(
                            color = PlayerGlassTokens.SeekFg,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(15.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "搜索在线字幕",
                            tint = PlayerGlassTokens.SeekFg,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            if (statusMsg.isNotBlank()) {
                Text(
                    text = statusMsg,
                    color = PlayerGlassTokens.MutedText,
                    fontSize = 12.sp,
                )
            }

            hits.take(12).forEach { hit ->
                val isDownloading = downloadingId == hit.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .clickable(enabled = downloadingId == null) {
                            scope.launch {
                                downloadingId = hit.id
                                statusMsg = "正在下载 ${hit.title.take(24)}..."
                                val dl = OnlineSubtitleClient.downloadToCache(context, hit, apiConfig)
                                dl.onSuccess { imported ->
                                    statusMsg = "已挂载在线字幕"
                                    onApplyOnlineSubtitle(imported)
                                }.onFailure { err ->
                                    statusMsg = err.message ?: "下载字幕失败"
                                }
                                downloadingId = null
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = if (isDownloading) "下载中..." else hit.title,
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val meta = buildList {
                            add(hit.provider.label)
                            if (hit.language.isNotBlank()) add(hit.language)
                            if (hit.downloadCount > 0) add("${hit.downloadCount}次下载")
                        }.joinToString("  ")
                        Text(
                            text = meta,
                            color = PlayerGlassTokens.MutedText,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun SubActionChip(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(
                if (selected) PlayerGlassTokens.SeekFg.copy(alpha = 0.24f)
                else Color.White.copy(alpha = 0.08f)
            )
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) PlayerGlassTokens.SeekFg else Color.White.copy(alpha = 0.88f),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}
