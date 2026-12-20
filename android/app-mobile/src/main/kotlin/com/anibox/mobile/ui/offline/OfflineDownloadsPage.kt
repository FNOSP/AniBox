package com.anibox.mobile.ui.offline

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.offline.OfflineCacheManager
import com.anibox.mobile.offline.OfflineCacheTask
import com.anibox.mobile.offline.OfflineDownloadStatus
import com.anibox.mobile.offline.formatCacheBytes
import com.anibox.mobile.ui.profile.ProfileSubPageScaffold
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxSpace

/**
 * 离线缓存管理页：
 * - 查看所有已缓存 / 下载中 / 暂停的剧集与打包弹幕条数；
 * - 配置仅 Wi-Fi 缓存与同时下载并发数（1/2/3）；
 * - 点击已完成剧集直接离线播放（自动加载打包好的本地弹幕）。
 */
@Composable
fun OfflineDownloadsPage(
    session: FnSession?,
    repository: FnMediaRepository?,
    onPlayOffline: (PlaybackRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette

    LaunchedEffect(Unit) {
        OfflineCacheManager.ensureInitialized(context)
    }

    val tasks by OfflineCacheManager.tasks.collectAsState()
    val settings by OfflineCacheManager.settings.collectAsState()
    val totalBytes = OfflineCacheManager.totalCachedBytes()
    val completedCount = tasks.count { it.status == OfflineDownloadStatus.COMPLETED }

    val cardBg = if (palette.isDark) Color(0xFF1A1F2B) else Color.White

    ProfileSubPageScaffold(
        title = "离线缓存",
        onBack = onDismiss,
        scrollable = false,
        trailingAction = {
            if (tasks.isNotEmpty()) {
                Text(
                    text = "清空",
                    color = Color(0xFFE5484D),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { OfflineCacheManager.clearAll(context) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = AniBoxSpace.lg, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. 缓存策略与空间概览卡
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(cardBg)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "已缓存 $completedCount 集 / 共 ${tasks.size} 项",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                        )
                        Text(
                            text = "已占 ${formatCacheBytes(totalBytes)}",
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "仅 Wi-Fi 下缓存",
                            fontSize = 13.sp,
                            color = palette.text0,
                        )
                        Switch(
                            checked = settings.wifiOnly,
                            onCheckedChange = {
                                OfflineCacheManager.updateSettings(context, settings.copy(wifiOnly = it))
                            },
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = palette.accent,
                            ),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "同时缓存任务数",
                            fontSize = 13.sp,
                            color = palette.text0,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(1, 2, 3).forEach { count ->
                                val active = settings.maxConcurrent == count
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (active) palette.accent.copy(alpha = 0.16f)
                                            else if (palette.isDark) Color.White.copy(0.06f) else Color.Black.copy(0.05f),
                                        )
                                        .clickable {
                                            OfflineCacheManager.updateSettings(
                                                context,
                                                settings.copy(maxConcurrent = count),
                                            )
                                        }
                                        .padding(horizontal = 12.dp, vertical = 5.dp),
                                ) {
                                    Text(
                                        text = "$count",
                                        fontSize = 12.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (active) palette.accent else palette.text1,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (tasks.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 56.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Downloading,
                            contentDescription = null,
                            tint = palette.text2.copy(alpha = 0.55f),
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = "暂无离线缓存剧集",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text1,
                        )
                        Text(
                            text = "可在剧集详情页的选集栏点击「缓存」批量下载，并自动打包该集弹幕",
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                    }
                }
            } else {
                items(tasks, key = { it.guid }) { task ->
                    OfflineTaskCard(
                        task = task,
                        cardBg = cardBg,
                        onPlay = {
                            onPlayOffline(
                                PlaybackRequest(
                                    url = "file://${task.localVideoPath}",
                                    title = task.displayName,
                                )
                            )
                        },
                        onPause = { OfflineCacheManager.pauseTask(context, task.guid) },
                        onResume = { OfflineCacheManager.resumeTask(context, session, repository, task.guid) },
                        onDelete = { OfflineCacheManager.deleteTask(context, task.guid) },
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineTaskCard(
    task: OfflineCacheTask,
    cardBg: Color,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val isDone = task.status == OfflineDownloadStatus.COMPLETED

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cardBg)
            .clickable(enabled = isDone, onClick = onPlay)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(
                        if (isDone) palette.accent.copy(alpha = 0.14f)
                        else if (palette.isDark) Color.White.copy(0.08f) else Color.Black.copy(0.05f),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isDone) Icons.Rounded.DownloadDone else Icons.Rounded.Downloading,
                    contentDescription = null,
                    tint = if (isDone) palette.accent else palette.text1,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = task.displayName,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val statusText = when (task.status) {
                    OfflineDownloadStatus.COMPLETED -> buildString {
                        append("已缓存 ${formatCacheBytes(task.totalBytes)}")
                        if (task.danmakuCount > 0) append("  含 ${task.danmakuCount} 条离线弹幕")
                    }
                    OfflineDownloadStatus.DOWNLOADING -> buildString {
                        append("缓存中 ${formatCacheBytes(task.downloadedBytes)}")
                        if (task.totalBytes > 0L) append(" / ${formatCacheBytes(task.totalBytes)}")
                        if (task.speedBytesPerSec > 0L) append("  ${formatCacheBytes(task.speedBytesPerSec)}/s")
                    }
                    OfflineDownloadStatus.QUEUED -> "等待下载..."
                    OfflineDownloadStatus.PAUSED -> task.error.ifBlank { "已暂停" }
                    OfflineDownloadStatus.FAILED -> task.error.ifBlank { "缓存失败" }
                }
                Text(
                    text = statusText,
                    fontSize = 12.sp,
                    color = if (task.status == OfflineDownloadStatus.FAILED) Color(0xFFE5484D) else palette.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (task.status) {
                    OfflineDownloadStatus.COMPLETED -> {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(palette.accent.copy(alpha = 0.14f))
                                .clickable(onClick = onPlay),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "离线播放",
                                tint = palette.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    OfflineDownloadStatus.DOWNLOADING, OfflineDownloadStatus.QUEUED -> {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onPause),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = "暂停",
                                tint = palette.text1,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    OfflineDownloadStatus.PAUSED, OfflineDownloadStatus.FAILED -> {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onResume),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "继续/重试",
                                tint = palette.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDelete),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除缓存",
                        tint = palette.text2,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        if (!isDone) {
            LinearProgressIndicator(
                progress = { task.progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = if (task.status == OfflineDownloadStatus.FAILED) Color(0xFFE5484D) else palette.accent,
                trackColor = if (palette.isDark) Color.White.copy(0.08f) else Color.Black.copy(0.06f),
            )
        }
    }
}
