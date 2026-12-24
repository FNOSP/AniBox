package com.anibox.mobile.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.launch

/**
 * 进程内轻量化收藏/已看/播放进度状态覆盖表，实现播放器、首页、详情页与媒体库跨页 0ms 实时同步。
 */
object MediaActionStateBus {
    data class ProgressOverride(
        val watchedSec: Double,
        val durationSec: Double,
    ) {
        val progress: Float
            get() = if (durationSec > 1.0) (watchedSec / durationSec).toFloat().coerceIn(0f, 1f) else 0f
    }

    val favoriteOverrides = mutableStateMapOf<String, Boolean>()
    val watchedOverrides = mutableStateMapOf<String, Boolean>()
    val progressOverrides = mutableStateMapOf<String, ProgressOverride>()

    fun recordProgress(guid: String, watchedSec: Double, durationSec: Double) {
        if (guid.isBlank() || durationSec <= 1.0 || watchedSec <= 0.5) return
        progressOverrides[guid] = ProgressOverride(
            watchedSec = watchedSec.coerceIn(0.0, durationSec),
            durationSec = durationSec,
        )
        if (watchedSec / durationSec >= 0.92) {
            watchedOverrides[guid] = true
        }
    }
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

private fun fmtBytes(bytes: Long): String {
    if (bytes <= 0L) return ""
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024.0 && i < units.lastIndex) {
        v /= 1024.0
        i++
    }
    return if (v >= 100.0 || i == 0) "${v.toInt()} ${units[i]}" else String.format("%.1f %s", v, units[i])
}

/**
 * 手机端/平板端统一卡片操作面板与液态玻璃弹窗宿主。
 * 全部二级弹窗统一采用 liquidGlassSurface（与 ProfileDialogs 等项目弹窗完全一致），
 * 不使用原生 Material AlertDialog / RadioButton。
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
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            containerColor = palette.bg1,
            contentColor = palette.text0,
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 10.dp, bottom = 6.dp)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(AniBoxRadius.pill))
                        .background(palette.text3.copy(alpha = 0.5f)),
                )
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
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
                        activeColor = palette.success,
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
                        enabled = !busy,
                        onClick = {
                            onDismiss()
                            onRestartPlay(target.guid)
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

    // 1. 刷新元数据液态玻璃弹窗
    if (showRefreshDialog) {
        AniBoxGlassDialog(
            title = "刷新元数据",
            icon = Icons.Rounded.Refresh,
            busy = busy,
            onDismiss = onDismiss,
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassDialogButton(
                        label = "取消",
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        onClick = onDismiss,
                    )
                    GlassDialogButton(
                        label = "开始刷新",
                        style = GlassButtonStyle.PRIMARY,
                        loading = busy,
                        enabled = !busy && session != null,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val s = session ?: return@GlassDialogButton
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
                    )
                }
            },
        ) {
            Text(
                text = "更新《${target.title}》的影片信息、海报与字幕，同项内容 10 分钟内仅执行一次。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = palette.text2,
            )
            Spacer(modifier = Modifier.height(4.dp))
            GlassSelectRow(
                label = "替换所有元数据",
                selected = refreshMode == 0,
                onClick = { refreshMode = 0 },
            )
            GlassSelectRow(
                label = "仅补充缺失的元数据",
                selected = refreshMode == 1,
                onClick = { refreshMode = 1 },
            )
        }
    }

    // 2. 解除匹配影片液态玻璃弹窗
    if (showUnscrapDialog) {
        AniBoxGlassDialog(
            title = "解除影片匹配",
            icon = Icons.Rounded.LinkOff,
            busy = busy,
            onDismiss = onDismiss,
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassDialogButton(
                        label = "取消",
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        onClick = onDismiss,
                    )
                    GlassDialogButton(
                        label = "确认解除",
                        style = GlassButtonStyle.PRIMARY,
                        loading = busy,
                        enabled = !busy && session != null,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val s = session ?: return@GlassDialogButton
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
                    )
                }
            },
        ) {
            Text(
                text = "解除《${target.title}》的匹配后，视频将以文件形式展示并归入“其他”分类，不再自动匹配。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = palette.text2,
            )
        }
    }

    // 3. 删除视频一级液态玻璃弹窗
    if (showDeleteStep1) {
        AniBoxGlassDialog(
            title = "删除视频",
            icon = Icons.Rounded.WarningAmber,
            danger = true,
            busy = busy,
            onDismiss = onDismiss,
            footer = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassDialogButton(
                        label = "仅从媒体库移除",
                        style = GlassButtonStyle.PRIMARY,
                        loading = busy,
                        enabled = !busy && session != null,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val s = session ?: return@GlassDialogButton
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
                    )
                    GlassDialogButton(
                        label = "移除并删除源文件",
                        style = GlassButtonStyle.DANGER_SOFT,
                        enabled = !busy && session != null,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            showDeleteStep1 = false
                            showDeleteStep2 = true
                        },
                    )
                    GlassDialogButton(
                        label = "取消",
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onDismiss,
                    )
                }
            },
        ) {
            Text(
                text = "即将从媒体库移除《${target.title}》。移除后所选视频文件将不再被自动扫描添加回当前媒体库。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = palette.text2,
            )
        }
    }

    // 4. 彻底删除关联文件二级液态玻璃弹窗
    if (showDeleteStep2) {
        LaunchedEffect(target.guid) {
            val s = session ?: return@LaunchedEffect
            loadingFiles = true
            deleteFiles = repository.fetchItemFiles(s, target.guid).getOrDefault(emptyList())
            loadingFiles = false
        }
        AniBoxGlassDialog(
            title = "彻底删除关联文件",
            icon = Icons.Rounded.DeleteOutline,
            danger = true,
            busy = busy,
            onDismiss = onDismiss,
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassDialogButton(
                        label = "返回",
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            showDeleteStep2 = false
                            showDeleteStep1 = true
                        },
                    )
                    GlassDialogButton(
                        label = "彻底删除",
                        style = GlassButtonStyle.DANGER,
                        loading = busy,
                        enabled = !busy && !loadingFiles && session != null,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val s = session ?: return@GlassDialogButton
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
                    )
                }
            },
        ) {
            Text(
                text = "彻底删除《${target.title}》的源文件后无法恢复${if (!loadingFiles && deleteFiles.isNotEmpty()) "，共关联 ${deleteFiles.size} 个文件" else ""}。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = palette.text2,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.bg2.copy(alpha = 0.65f))
                    .border(0.6.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(10.dp),
            ) {
                if (loadingFiles) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = palette.primary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("正在读取关联文件…", fontSize = 12.sp, color = palette.text2)
                    }
                } else if (deleteFiles.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        deleteFiles.forEach { (path, size) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Description,
                                    contentDescription = null,
                                    tint = palette.text2,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = path,
                                    fontSize = 12.sp,
                                    color = palette.text1,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                val sz = fmtBytes(size)
                                if (sz.isNotEmpty()) {
                                    Text(
                                        text = sz,
                                        fontSize = 11.sp,
                                        color = palette.text2,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = "未返回文件明细，仍可执行彻底删除。",
                        fontSize = 12.sp,
                        color = palette.text2,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                }
            }
        }
    }
}

/** 项目统一液态玻璃弹窗壳（对齐 ProfileDialogs / DanmakuDefaultDialog） */
@Composable
private fun AniBoxGlassDialog(
    title: String,
    icon: ImageVector,
    danger: Boolean = false,
    busy: Boolean = false,
    onDismiss: () -> Unit,
    footer: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val cardMaxWidth = if (layout.isTablet) 420.dp else 368.dp
    val accentColor = if (danger) palette.danger else palette.primary
    val accentBg = if (danger) palette.danger.copy(alpha = 0.14f) else palette.primarySoft

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .widthIn(max = cardMaxWidth)
                .fillMaxWidth()
                .liquidGlassSurface(cornerRadius = 22.dp, isDark = palette.isDark, strong = true)
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.90f else 0.94f))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(accentBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    Text(
                        text = title,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !busy, onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = palette.text2,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )

            Spacer(modifier = Modifier.height(2.dp))
            footer()
        }
    }
}

private enum class GlassButtonStyle {
    SECONDARY,
    PRIMARY,
    DANGER,
    DANGER_SOFT,
}

@Composable
private fun GlassDialogButton(
    label: String,
    style: GlassButtonStyle = GlassButtonStyle.SECONDARY,
    loading: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val shape = RoundedCornerShape(12.dp)
    val bg = when (style) {
        GlassButtonStyle.SECONDARY -> palette.bg2.copy(alpha = 0.72f)
        GlassButtonStyle.PRIMARY -> palette.primary
        GlassButtonStyle.DANGER -> palette.danger
        GlassButtonStyle.DANGER_SOFT -> palette.danger.copy(alpha = 0.14f)
    }
    val fg = when (style) {
        GlassButtonStyle.SECONDARY -> palette.text0
        GlassButtonStyle.PRIMARY -> palette.primaryOn
        GlassButtonStyle.DANGER -> Color.White
        GlassButtonStyle.DANGER_SOFT -> palette.danger
    }
    val borderColor = when (style) {
        GlassButtonStyle.SECONDARY -> palette.border
        GlassButtonStyle.DANGER_SOFT -> palette.danger.copy(alpha = 0.35f)
        else -> Color.Transparent
    }

    Row(
        modifier = modifier
            .height(40.dp)
            .clip(shape)
            .background(bg.copy(alpha = if (enabled) bg.alpha else bg.alpha * 0.5f))
            .then(if (borderColor != Color.Transparent) Modifier.border(0.8.dp, borderColor, shape) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = fg,
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg.copy(alpha = if (enabled) 1f else 0.55f),
            maxLines = 1,
        )
    }
}

@Composable
private fun GlassSelectRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) palette.primarySoft else palette.bg2.copy(alpha = 0.55f))
            .border(
                width = 0.8.dp,
                color = if (selected) palette.primary.copy(alpha = 0.45f) else palette.border,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) palette.primary else palette.text0,
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = palette.primary,
                modifier = Modifier.size(18.dp),
            )
        }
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
    val bg = if (active) activeColor.copy(alpha = 0.16f) else palette.bg2.copy(alpha = 0.72f)
    val border = if (active) activeColor.copy(alpha = 0.45f) else palette.border
    val tint = if (active) activeColor else palette.text0

    Row(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(AniBoxRadius.md))
            .background(bg)
            .border(0.8.dp, border, RoundedCornerShape(AniBoxRadius.md))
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
    val color = if (danger) palette.danger else palette.text0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AniBoxRadius.md))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp),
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
