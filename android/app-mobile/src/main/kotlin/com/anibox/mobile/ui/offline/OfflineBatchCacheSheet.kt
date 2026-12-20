package com.anibox.mobile.ui.offline

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.offline.OfflineCacheManager
import com.anibox.mobile.offline.OfflineDownloadStatus
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxSpace

/**
 * 详情页「离线缓存选集」底部抽屉：
 * 支持多选 / 全选未缓存集数，一键加入离线缓存队列并同步打包每集弹幕。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineBatchCacheSheet(
    seriesTitle: String,
    posterPath: String?,
    episodes: List<FnEpisode>,
    session: FnSession,
    repository: FnMediaRepository,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(Unit) {
        OfflineCacheManager.ensureInitialized(context)
    }
    val tasks by OfflineCacheManager.tasks.collectAsState()
    val statusByGuid = remember(tasks) { tasks.associate { it.guid to it.status } }
    val selectedGuids = remember(episodes) { mutableStateListOf<String>() }

    val selectableEpisodes = remember(episodes, statusByGuid) {
        episodes.filter { ep ->
            val st = statusByGuid[ep.guid]
            st != OfflineDownloadStatus.COMPLETED &&
                st != OfflineDownloadStatus.DOWNLOADING &&
                st != OfflineDownloadStatus.QUEUED
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = if (palette.isDark) Color(0xFF171B24) else Color(0xFFF7F8FA),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = AniBoxSpace.lg)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "离线缓存剧集",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text0,
                    )
                    Text(
                        text = "缓存视频时自动打包该集弹幕",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
                if (selectableEpisodes.isNotEmpty()) {
                    val allSelected = selectedGuids.size == selectableEpisodes.size
                    Text(
                        text = if (allSelected) "取消全选" else "全选未缓存",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                if (allSelected) {
                                    selectedGuids.clear()
                                } else {
                                    selectedGuids.clear()
                                    selectedGuids.addAll(selectableEpisodes.map { it.guid })
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(episodes, key = { it.guid }) { ep ->
                    val status = statusByGuid[ep.guid]
                    val alreadyCached = status == OfflineDownloadStatus.COMPLETED
                    val inQueue = status == OfflineDownloadStatus.DOWNLOADING || status == OfflineDownloadStatus.QUEUED
                    val disabled = alreadyCached || inQueue
                    val selected = ep.guid in selectedGuids

                    val bg = when {
                        alreadyCached -> palette.accent.copy(alpha = 0.12f)
                        selected -> palette.accent.copy(alpha = 0.20f)
                        palette.isDark -> Color.White.copy(alpha = 0.06f)
                        else -> Color.White
                    }
                    val borderCol = when {
                        selected -> palette.accent
                        alreadyCached -> palette.accent.copy(alpha = 0.35f)
                        else -> Color.Transparent
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(bg)
                            .border(1.dp, borderCol, RoundedCornerShape(10.dp))
                            .clickable(enabled = !disabled) {
                                if (selected) selectedGuids.remove(ep.guid)
                                else selectedGuids.add(ep.guid)
                            }
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = if (ep.episodeNumber > 0) "第${ep.episodeNumber}集" else ep.title,
                                fontSize = 12.sp,
                                fontWeight = if (selected || alreadyCached) FontWeight.SemiBold else FontWeight.Normal,
                                color = when {
                                    alreadyCached || selected -> palette.accent
                                    inQueue -> palette.text2
                                    else -> palette.text0
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (alreadyCached) {
                                Icon(
                                    imageVector = Icons.Rounded.DownloadDone,
                                    contentDescription = null,
                                    tint = palette.accent,
                                    modifier = Modifier.size(13.dp),
                                )
                            } else if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = palette.accent,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }
                }
            }

            val canCommit = selectedGuids.isNotEmpty()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (canCommit) palette.accent else palette.text2.copy(alpha = 0.22f))
                    .clickable(enabled = canCommit) {
                        val chosen = episodes.filter { it.guid in selectedGuids }
                        val added = OfflineCacheManager.enqueueEpisodes(
                            context = context,
                            session = session,
                            repository = repository,
                            seriesTitle = seriesTitle,
                            episodes = chosen,
                            posterPath = posterPath,
                        )
                        Toast.makeText(
                            context,
                            "已加入 $added 集至离线缓存队列（含弹幕）",
                            Toast.LENGTH_SHORT,
                        ).show()
                        onDismiss()
                    }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (canCommit) "开始缓存已选 ${selectedGuids.size} 集" else "请选择要缓存的集数",
                    color = if (canCommit) palette.accentOn else palette.text2,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
