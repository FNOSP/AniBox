package com.anibox.mobile.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import kotlinx.coroutines.launch

/**
 * 进程内轻量化收藏/已看状态覆盖表，实现首页与媒体库跨页实时同步。
 */
object MediaActionStateBus {
    val favoriteOverrides = mutableStateMapOf<String, Boolean>()
    val watchedOverrides = mutableStateMapOf<String, Boolean>()
}

enum class MediaActionSheetMode {
    CONTINUE_WATCHING,
    LIBRARY_CARD,
}

data class MediaActionTarget(
    val guid: String,
    val title: String,
    val subtitle: String = "",
    val type: String = "",
    val isFavorite: Boolean = false,
    val watched: Boolean = false,
    val mode: MediaActionSheetMode = MediaActionSheetMode.LIBRARY_CARD,
)

/**
 * 手机端/平板端统一卡片操作面板（底部 ModalBottomSheet + 刷新元数据/解除匹配/两步删除弹窗）。
 * 适配触屏单手体验，对齐桌面端与飞牛网页端全套能力。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaCardActionHost(
    target: MediaActionTarget?,
    session: FnSession?,
    repository: FnMediaRepository,
    onDismiss: () -> Unit,
    onPlayContinue: (String) -> Unit = {},
    onRestartPlay: (String) -> Unit = {},
    onMutated: () -> Unit = {},
) {
    if (target == null) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = AniBoxColors.palette

    val effectiveFav = MediaActionStateBus.favoriteOverrides[target.guid] ?: target.isFavorite
    val effectiveWatched = MediaActionStateBus.watchedOverrides[target.guid] ?: target.watched

    var busy by remember(target.guid) { mutableStateOf(false) }
    var showRefreshDialog by remember(target.guid) { mutableStateOf(false) }
    var showUnscrapDialog by remember(target.guid) { mutableStateOf(false) }
    var showDeleteStep1 by remember(target.guid) { mutableStateOf(false) }
    var showDeleteStep2 by remember(target.guid) { mutableStateOf(false) }
    var deleteFiles by remember(target.guid) { mutableStateOf<List<Pair<String, Long>>>(emptyList()) }
    var loadingFiles by remember(target.guid) { mutableStateOf(false) }
    var refreshMode by remember(target.guid) { mutableIntStateOf(0) }

    fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    val showingSubDialog = showRefreshDialog || showUnscrapDialog || showDeleteStep1 || showDeleteStep2

    if (!showingSubDialog) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { if (!busy) onDismiss() },
            sheetState = sheetState,
            containerColor = palette.bg1,
            contentColor = palette.text0,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 标题头
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = target.title,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (target.subtitle.isNotBlank()) {
                        Text(
                            text = target.subtitle,
                            fontSize = 12.sp,
                            color = palette.text2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // 顶部快捷双按钮（已看 / 收藏）
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    QuickActionPill(
                        label = if (effectiveWatched) "标为未看" else "标为已看",
                        icon = if (effectiveWatched) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        active = effectiveWatched,
                        activeColor = Color(0xFF34C759),
                        enabled = !busy && session != null,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val s = session ?: return@QuickActionPill
                            busy = true
                            val next = !effectiveWatched
                            scope.launch {
                                repository.setItemWatched(s, target.guid, next)
                                    .onSuccess {
                                        MediaActionStateBus.watchedOverrides[target.guid] = next
                                        toast(if (next) "已标记为已观看" else "已标记为未观看")
                                        onMutated()
                                        onDismiss()
                                    }
                                    .onFailure { toast("操作失败：${it.message ?: "网络错误"}") }
                                busy = false
                            }
                        },
                    )
                    QuickActionPill(
                        label = if (effectiveFav) "取消收藏" else "收藏",
                        icon = if (effectiveFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        active = effectiveFav,
                        activeColor = Color(0xFFFF3B5C),
                        enabled = !busy && session != null,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val s = session ?: return@QuickActionPill
                            busy = true
                            val next = !effectiveFav
                            scope.launch {
                                repository.setItemFavorite(s, target.guid, next)
                                    .onSuccess {
                                        MediaActionStateBus.favoriteOverrides[target.guid] = next
                                        toast(if (next) "已加入收藏" else "已取消收藏")
                                        onMutated()
                                        onDismiss()
                                    }
                                    .onFailure { toast("收藏失败：${it.message ?: "网络错误"}") }
                                busy = false
                            }
                        },
                    )
                }

                HorizontalDivider(color = palette.border)

                if (target.mode == MediaActionSheetMode.CONTINUE_WATCHING) {
                    SheetActionRow(
                        label = "继续播放",
                        icon = Icons.Rounded.PlayArrow,
                        enabled = !busy,
                        onClick = {
                            onDismiss()
                            onPlayContinue(target.guid)
                        },
                    )
                    SheetActionRow(
                        label = "从头开始播放",
                        icon = Icons.Rounded.Replay,
                        enabled = !busy && session != null,
                        onClick = {
                            val s = session ?: return@SheetActionRow
                            busy = true
                            scope.launch {
                                repository.resetPlayRecord(s, target.guid)
                                busy = false
                                onDismiss()
                                onRestartPlay(target.guid)
                            }
                        },
                    )
                    SheetActionRow(
                        label = "从“继续观看”中移除",
                        icon = Icons.Rounded.RemoveCircleOutline,
                        enabled = !busy && session != null,
                        onClick = {
                            val s = session ?: return@SheetActionRow
                            busy = true
                            scope.launch {
                                repository.deletePlayRecord(s, target.guid)
                                    .onSuccess {
                                        toast("已从“继续观看”中移除")
                                        onMutated()
                                        onDismiss()
                                    }
                                    .onFailure { toast("移除失败：${it.message ?: "网络错误"}") }
                                busy = false
                            }
                        },
                    )
                    HorizontalDivider(color = palette.border)
                    SheetActionRow(
                        label = "删除视频",
                        icon = Icons.Rounded.DeleteOutline,
                        danger = true,
                        enabled = !busy && session != null,
                        onClick = { showDeleteStep1 = true },
                    )
                } else {
                    SheetActionRow(
                        label = "刷新元数据",
                        icon = Icons.Rounded.Refresh,
                        enabled = !busy && session != null,
                        onClick = { showRefreshDialog = true },
                    )
                    if (target.type in setOf("Movie", "TV", "Season", "Episode")) {
                        SheetActionRow(
                            label = "解除匹配影片",
                            icon = Icons.Rounded.LinkOff,
                            enabled = !busy && session != null,
                            onClick = { showUnscrapDialog = true },
                        )
                    }
                    HorizontalDivider(color = palette.border)
                    SheetActionRow(
                        label = "删除",
                        icon = Icons.Rounded.DeleteOutline,
                        danger = true,
                        enabled = !busy && session != null,
                        onClick = { showDeleteStep1 = true },
                    )
                }
            }
        }
    }

    // 刷新元数据模式弹窗
    if (showRefreshDialog) {
        AlertDialog(
            onDismissRequest = { if (!busy) onDismiss() },
            containerColor = palette.bg1,
            title = { Text("刷新元数据", color = palette.text0, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "更新《${target.title}》的影片信息、海报与字幕，同项内容 10 分钟内仅执行一次。",
                        fontSize = 13.sp,
                        color = palette.text2,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(AniBoxRadius.sm))
                            .clickable { refreshMode = 0 }
                            .padding(vertical = 4.dp),
                    ) {
                        RadioButton(selected = refreshMode == 0, onClick = { refreshMode = 0 })
                        Text("替换所有元数据", color = palette.text0, fontSize = 14.sp)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(AniBoxRadius.sm))
                            .clickable { refreshMode = 1 }
                            .padding(vertical = 4.dp),
                    ) {
                        RadioButton(selected = refreshMode == 1, onClick = { refreshMode = 1 })
                        Text("仅补充缺失的元数据", color = palette.text0, fontSize = 14.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && session != null,
                    onClick = {
                        val s = session ?: return@TextButton
                        busy = true
                        scope.launch {
                            repository.refreshItemMetadata(s, target.guid, refreshMode)
                                .onSuccess {
                                    toast("正在刷新元数据，请稍后查看")
                                    onMutated()
                                    onDismiss()
                                }
                                .onFailure { toast("刷新失败：${it.message ?: "网络错误"}") }
                            busy = false
                        }
                    },
                ) { Text("开始刷新") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
            },
        )
    }

    // 解除匹配影片二次确认弹窗
    if (showUnscrapDialog) {
        AlertDialog(
            onDismissRequest = { if (!busy) onDismiss() },
            containerColor = palette.bg1,
            title = { Text("解除影片匹配", color = palette.text0, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    text = "解除《${target.title}》的匹配后，视频将以文件形式展示并归入“其他”分类，不再自动匹配。",
                    fontSize = 13.sp,
                    color = palette.text2,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && session != null,
                    onClick = {
                        val s = session ?: return@TextButton
                        busy = true
                        scope.launch {
                            repository.unscrapItem(s, target.guid)
                                .onSuccess {
                                    toast("已解除影片匹配")
                                    onMutated()
                                    onDismiss()
                                }
                                .onFailure { toast("解除失败：${it.message ?: "网络错误"}") }
                            busy = false
                        }
                    },
                ) { Text("确认解除") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
            },
        )
    }

    // 删除一级弹窗：仅移除 vs 进入二级删除文件确认
    if (showDeleteStep1) {
        AlertDialog(
            onDismissRequest = { if (!busy) onDismiss() },
            containerColor = palette.bg1,
            title = { Text("删除视频", color = palette.text0, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    text = "即将从媒体库移除《${target.title}》。请选择仅从媒体库移除，或同时删除 NAS 关联源文件。",
                    fontSize = 13.sp,
                    color = palette.text2,
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        enabled = !busy && session != null,
                        onClick = {
                            showDeleteStep1 = false
                            showDeleteStep2 = true
                        },
                    ) { Text("移除并删文件", color = Color(0xFFFF3B30)) }
                    TextButton(
                        enabled = !busy && session != null,
                        onClick = {
                            val s = session ?: return@TextButton
                            busy = true
                            scope.launch {
                                repository.deleteMediaItem(s, target.guid, deleteFile = false)
                                    .onSuccess {
                                        toast("已从媒体库移除")
                                        onMutated()
                                        onDismiss()
                                    }
                                    .onFailure { toast("删除失败：${it.message ?: "网络错误"}") }
                                busy = false
                            }
                        },
                    ) { Text("仅移除") }
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
            },
        )
    }

    // 删除二级弹窗：拉取关联文件列表并二次确认彻底删除
    if (showDeleteStep2) {
        LaunchedEffect(target.guid) {
            val s = session ?: return@LaunchedEffect
            loadingFiles = true
            deleteFiles = repository.fetchItemFiles(s, target.guid).getOrDefault(emptyList())
            loadingFiles = false
        }
        AlertDialog(
            onDismissRequest = { if (!busy) onDismiss() },
            containerColor = palette.bg1,
            title = { Text("彻底删除关联文件", color = Color(0xFFFF3B30), fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "彻底删除《${target.title}》的源文件后无法恢复${if (!loadingFiles && deleteFiles.isNotEmpty()) "（共 ${deleteFiles.size} 个文件）" else ""}：",
                        fontSize = 13.sp,
                        color = palette.text2,
                    )
                    if (loadingFiles) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("正在读取关联文件…", fontSize = 12.sp, color = palette.text2)
                        }
                    } else if (deleteFiles.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            deleteFiles.forEach { (path, _) ->
                                Text(
                                    text = path,
                                    fontSize = 12.sp,
                                    color = palette.text1,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    } else {
                        Text("未返回文件明细，仍可执行删除。", fontSize = 12.sp, color = palette.text2)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && !loadingFiles && session != null,
                    onClick = {
                        val s = session ?: return@TextButton
                        busy = true
                        scope.launch {
                            repository.deleteMediaItem(s, target.guid, deleteFile = true)
                                .onSuccess {
                                    toast("已移除并删除关联文件")
                                    onMutated()
                                    onDismiss()
                                }
                                .onFailure { toast("删除失败：${it.message ?: "网络错误"}") }
                            busy = false
                        }
                    },
                ) { Text("彻底删除文件", color = Color(0xFFFF3B30)) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
            },
        )
    }
}

@Composable
private fun QuickActionPill(
    label: String,
    icon: ImageVector,
    active: Boolean,
    activeColor: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val bg = if (active) activeColor.copy(alpha = 0.16f) else palette.bg2
    val border = if (active) activeColor.copy(alpha = 0.45f) else palette.border
    val tint = if (active) activeColor else palette.text0

    Row(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(AniBoxRadius.md))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(AniBoxRadius.md))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = tint)
    }
}

@Composable
private fun SheetActionRow(
    label: String,
    icon: ImageVector,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val color = if (danger) Color(0xFFFF3B30) else palette.text0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AniBoxRadius.sm))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color.copy(alpha = if (enabled) 1f else 0.45f),
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = color.copy(alpha = if (enabled) 1f else 0.45f),
        )
    }
}
