package com.anibox.mobile.ui.detail

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaFileItem
import com.anibox.core.model.FnScrapHit
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.MediaActionStateBus
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class EpisodeActionRequest(
    val episode: FnEpisode,
    val seriesTitle: String,
    val seriesTrimId: String = "",
)

/**
 * 选集单集操作面板与全套液态玻璃二级弹窗（对齐飞牛网页端单集 6 项菜单）：
 * 顶部已看/收藏胶囊 + 管理版本 / 手动匹配影片 / 解除匹配影片 / 刷新元数据 / 编辑元数据 / 删除。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpisodeActionHost(
    request: EpisodeActionRequest?,
    repository: FnMediaRepository,
    session: FnSession,
    onDismiss: () -> Unit,
    onMutated: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = AniBoxColors.palette

    var showVersions by remember { mutableStateOf<EpisodeActionRequest?>(null) }
    var showMatch by remember { mutableStateOf<Pair<EpisodeActionRequest, List<String>>?>(null) }
    var showEdit by remember { mutableStateOf<EpisodeActionRequest?>(null) }
    var showRefresh by remember { mutableStateOf<EpisodeActionRequest?>(null) }
    var showUnscrap by remember { mutableStateOf<Pair<EpisodeActionRequest, List<String>>?>(null) }
    var showDelete by remember { mutableStateOf<Pair<EpisodeActionRequest, List<String>>?>(null) }

    fun toast(msg: String) {
        AniBoxToast.show(msg)
    }

    if (request != null) {
        val ep = request.episode
        val watched = MediaActionStateBus.watchedOverrides[ep.guid] ?: ep.watched
        val fav = MediaActionStateBus.favoriteOverrides[ep.guid] ?: ep.isFavorite
        val hasTrim = ep.trimId.isNotBlank() || request.seriesTrimId.isNotBlank()
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val epLabel = "第 ${ep.seasonNumber} 季 第 ${ep.episodeNumber} 集"

        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = palette.bg1,
            contentColor = palette.text0,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 10.dp, bottom = 6.dp)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.divider),
                )
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 26.dp),
            ) {
                Text(
                    text = ep.title.ifBlank { "第 ${ep.episodeNumber} 集" },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${request.seriesTitle} · $epLabel",
                    fontSize = 12.sp,
                    color = palette.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Spacer(Modifier.height(14.dp))

                // 顶部快捷胶囊：已看 + 收藏
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    EpQuickPill(
                        modifier = Modifier.weight(1f),
                        icon = if (watched) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        label = if (watched) "标记为未观看" else "标记为已观看",
                        active = watched,
                        activeColor = palette.success,
                        onClick = {
                            val next = !watched
                            MediaActionStateBus.watchedOverrides[ep.guid] = next
                            onDismiss()
                            scope.launch {
                                val r = repository.setItemWatched(session, ep.guid, next)
                                if (r.isSuccess) {
                                    toast(if (next) "已标记为已观看" else "已标记为未观看")
                                    onMutated()
                                } else {
                                    MediaActionStateBus.watchedOverrides[ep.guid] = watched
                                    toast("操作失败：${r.exceptionOrNull()?.message ?: "未知错误"}")
                                }
                            }
                        },
                    )
                    EpQuickPill(
                        modifier = Modifier.weight(1f),
                        icon = if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        label = if (fav) "取消收藏" else "收藏",
                        active = fav,
                        activeColor = palette.danger,
                        onClick = {
                            val next = !fav
                            MediaActionStateBus.favoriteOverrides[ep.guid] = next
                            onDismiss()
                            scope.launch {
                                val r = repository.setItemFavorite(session, ep.guid, next)
                                if (r.isSuccess) {
                                    toast(if (next) "已加入收藏" else "已取消收藏")
                                    onMutated()
                                } else {
                                    MediaActionStateBus.favoriteOverrides[ep.guid] = fav
                                    toast("收藏失败：${r.exceptionOrNull()?.message ?: "未知错误"}")
                                }
                            }
                        },
                    )
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = palette.divider)
                Spacer(Modifier.height(6.dp))

                if (hasTrim) {
                    EpSheetItem(
                        icon = Icons.Rounded.Layers,
                        label = "管理版本",
                        onClick = {
                            val req = request
                            onDismiss()
                            showVersions = req
                        },
                    )
                }
                EpSheetItem(
                    icon = Icons.Rounded.Search,
                    label = "手动匹配影片",
                    onClick = {
                        val req = request
                        onDismiss()
                        showMatch = req to emptyList()
                    },
                )
                if (hasTrim) {
                    EpSheetItem(
                        icon = Icons.Rounded.LinkOff,
                        label = "解除匹配影片",
                        onClick = {
                            val req = request
                            onDismiss()
                            showUnscrap = req to emptyList()
                        },
                    )
                }

                HorizontalDivider(
                    color = palette.divider,
                    modifier = Modifier.padding(vertical = 6.dp),
                )

                EpSheetItem(
                    icon = Icons.Rounded.Refresh,
                    label = "刷新元数据",
                    onClick = {
                        val req = request
                        onDismiss()
                        showRefresh = req
                    },
                )
                EpSheetItem(
                    icon = Icons.Rounded.Edit,
                    label = "编辑元数据",
                    onClick = {
                        val req = request
                        onDismiss()
                        showEdit = req
                    },
                )

                HorizontalDivider(
                    color = palette.divider,
                    modifier = Modifier.padding(vertical = 6.dp),
                )

                EpSheetItem(
                    icon = Icons.Rounded.DeleteOutline,
                    label = "删除",
                    danger = true,
                    onClick = {
                        val req = request
                        onDismiss()
                        showDelete = req to emptyList()
                    },
                )
            }
        }
    }

    // 1. 管理版本弹窗
    showVersions?.let { req ->
        EpisodeManageVersionsDialog(
            request = req,
            repository = repository,
            session = session,
            onDismiss = { showVersions = null },
            onDeleteSelected = { guids ->
                showVersions = null
                showDelete = req to guids
            },
            onUnscrapSelected = { guids ->
                showVersions = null
                showUnscrap = req to guids
            },
            onRematchSelected = { guids ->
                showVersions = null
                showMatch = req to guids
            },
        )
    }

    // 2. 手动匹配影片弹窗
    showMatch?.let { (req, mediaGuids) ->
        EpisodeScrapMatchDialog(
            request = req,
            mediaGuids = mediaGuids,
            repository = repository,
            session = session,
            onDismiss = { showMatch = null },
            onApplied = {
                showMatch = null
                toast("已提交飞牛重新匹配，稍后刷新查看")
                onMutated()
            },
        )
    }

    // 3. 编辑元数据弹窗（单集精简表单：标题 / 播出时间 / 简介）
    showEdit?.let { req ->
        EpisodeEditMetaDialog(
            request = req,
            repository = repository,
            session = session,
            onDismiss = { showEdit = null },
            onSaved = {
                showEdit = null
                toast("已保存到飞牛")
                onMutated()
            },
        )
    }

    // 4. 刷新元数据模式选择弹窗
    showRefresh?.let { req ->
        var mode by remember { mutableIntStateOf(0) }
        var busy by remember { mutableStateOf(false) }
        EpGlassDialog(
            title = "刷新元数据",
            icon = Icons.Rounded.Refresh,
            onDismiss = { if (!busy) showRefresh = null },
            actions = {
                EpGlassActionBtn("取消", enabled = !busy) { showRefresh = null }
                EpGlassActionBtn("开始刷新", primary = true, busy = busy, enabled = !busy) {
                    busy = true
                    scope.launch {
                        val r = repository.refreshItemMetadata(session, req.episode.guid, mode)
                        busy = false
                        showRefresh = null
                        if (r.isSuccess) {
                            toast("正在刷新元数据，请稍后查看")
                            onMutated()
                        } else {
                            toast("刷新失败：${r.exceptionOrNull()?.message ?: "未知错误"}")
                        }
                    }
                }
            },
        ) {
            Text(
                text = "更新《${req.seriesTitle}》第 ${req.episode.seasonNumber} 季 第 ${req.episode.episodeNumber} 集的信息与剧照。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = palette.text1,
            )
            Spacer(Modifier.height(12.dp))
            EpRadioRow("替换所有元数据", mode == 0) { mode = 0 }
            Spacer(Modifier.height(8.dp))
            EpRadioRow("仅补充缺失的元数据", mode == 1) { mode = 1 }
        }
    }

    // 5. 解除匹配确认弹窗（支持单集全量或指定 mediaGuids）
    showUnscrap?.let { (req, mediaGuids) ->
        var busy by remember { mutableStateOf(false) }
        val descSuffix = if (mediaGuids.isNotEmpty()) "所选 ${mediaGuids.size} 个版本" else "第 ${req.episode.seasonNumber} 季 第 ${req.episode.episodeNumber} 集"
        EpGlassDialog(
            title = "解除影片匹配",
            icon = Icons.Rounded.LinkOff,
            onDismiss = { if (!busy) showUnscrap = null },
            actions = {
                EpGlassActionBtn("取消", enabled = !busy) { showUnscrap = null }
                EpGlassActionBtn("确认解除", primary = true, busy = busy, enabled = !busy) {
                    busy = true
                    scope.launch {
                        val r = repository.unscrapItem(session, req.episode.guid, mediaGuids)
                        busy = false
                        showUnscrap = null
                        if (r.isSuccess) {
                            toast("已解除匹配")
                            onMutated()
                        } else {
                            toast("解除匹配失败：${r.exceptionOrNull()?.message ?: "未知错误"}")
                        }
                    }
                }
            },
        ) {
            Text(
                text = "解除《${req.seriesTitle}》$descSuffix 的匹配后，视频将以文件形式展示，后续可随时手动重新匹配。",
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = palette.text1,
            )
        }
    }

    // 6. 两步删除确认弹窗（支持单集全量或指定 mediaGuids）
    showDelete?.let { (req, mediaGuids) ->
        var stepTwo by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var loadingFiles by remember { mutableStateOf(false) }
        var files by remember { mutableStateOf<List<FnMediaFileItem>>(emptyList()) }
        val targetLabel = buildString {
            append("《${req.seriesTitle}》第 ${req.episode.seasonNumber} 季 第 ${req.episode.episodeNumber} 集")
            if (mediaGuids.isNotEmpty()) append(" 的 ${mediaGuids.size} 个版本")
        }

        LaunchedEffect(stepTwo) {
            if (!stepTwo) return@LaunchedEffect
            loadingFiles = true
            val all = repository.fetchItemFileDetails(session, req.episode.guid).getOrDefault(emptyList())
            files = if (mediaGuids.isNotEmpty()) {
                val set = mediaGuids.toSet()
                all.filter { it.mediaGuid.isBlank() || it.mediaGuid in set }
            } else {
                all
            }
            loadingFiles = false
        }

        if (!stepTwo) {
            EpGlassDialog(
                title = "删除视频",
                icon = Icons.Rounded.WarningAmber,
                dangerHeader = true,
                onDismiss = { if (!busy) showDelete = null },
                actions = {
                    EpGlassActionBtn("取消", enabled = !busy) { showDelete = null }
                    EpGlassActionBtn("移除并删文件", dangerOutline = true, enabled = !busy) { stepTwo = true }
                    EpGlassActionBtn("仅移除", primary = true, busy = busy, enabled = !busy) {
                        busy = true
                        scope.launch {
                            val r = repository.deleteMediaItem(session, req.episode.guid, false, mediaGuids)
                            busy = false
                            showDelete = null
                            if (r.isSuccess) {
                                toast("已从媒体库移除")
                                onMutated()
                            } else {
                                toast("删除失败：${r.exceptionOrNull()?.message ?: "未知错误"}")
                            }
                        }
                    }
                },
            ) {
                Text(
                    text = "即将从媒体库移除 $targetLabel。移除后，所选视频文件将不再被自动扫描添加回当前媒体库。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = palette.text1,
                )
            }
        } else {
            EpGlassDialog(
                title = "彻底删除关联文件",
                icon = Icons.Rounded.DeleteOutline,
                dangerHeader = true,
                onDismiss = { if (!busy) showDelete = null },
                actions = {
                    EpGlassActionBtn("上一步", enabled = !busy) { stepTwo = false }
                    EpGlassActionBtn("彻底删除文件", dangerSolid = true, busy = busy, enabled = !busy && !loadingFiles) {
                        busy = true
                        scope.launch {
                            val r = repository.deleteMediaItem(session, req.episode.guid, true, mediaGuids)
                            busy = false
                            showDelete = null
                            if (r.isSuccess) {
                                toast("已移除并删除关联文件")
                                onMutated()
                            } else {
                                toast("删除失败：${r.exceptionOrNull()?.message ?: "未知错误"}")
                            }
                        }
                    }
                },
            ) {
                Text(
                    text = "彻底删除 $targetLabel 的源文件后无法恢复。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = palette.text1,
                )
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.bg2.copy(alpha = 0.65f))
                        .border(0.75.dp, palette.divider, RoundedCornerShape(12.dp))
                        .padding(10.dp),
                ) {
                    if (loadingFiles) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.primary)
                            Text("正在读取关联文件…", fontSize = 12.sp, color = palette.text2)
                        }
                    } else if (files.isEmpty()) {
                        Text("未返回具体文件明细，仍可执行删除操作。", fontSize = 12.sp, color = palette.text2)
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            files.forEach { f ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Rounded.Description, null, tint = palette.text2, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = f.filePath,
                                        fontSize = 12.sp,
                                        color = palette.text0,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EpisodeManageVersionsDialog(
    request: EpisodeActionRequest,
    repository: FnMediaRepository,
    session: FnSession,
    onDismiss: () -> Unit,
    onDeleteSelected: (List<String>) -> Unit,
    onUnscrapSelected: (List<String>) -> Unit,
    onRematchSelected: (List<String>) -> Unit,
) {
    val palette = AniBoxColors.palette
    var loading by remember { mutableStateOf(true) }
    var err by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<FnMediaFileItem>>(emptyList()) }
    val selected = remember { mutableStateListOf<String>() }

    LaunchedEffect(request.episode.guid) {
        loading = true
        err = ""
        val r = repository.fetchItemFileDetails(session, request.episode.guid)
        if (r.isSuccess) {
            files = r.getOrDefault(emptyList())
        } else {
            err = r.exceptionOrNull()?.message ?: "加载版本列表失败"
        }
        loading = false
    }

    EpGlassDialog(
        title = "管理版本",
        icon = Icons.Rounded.Layers,
        onDismiss = onDismiss,
        actions = {
            EpGlassActionBtn(
                label = "删除",
                dangerOutline = true,
                enabled = selected.isNotEmpty(),
            ) { onDeleteSelected(selected.toList()) }
            EpGlassActionBtn(
                label = "解除匹配",
                enabled = selected.isNotEmpty(),
            ) { onUnscrapSelected(selected.toList()) }
            EpGlassActionBtn(
                label = "匹配其他",
                primary = true,
                enabled = selected.isNotEmpty(),
            ) { onRematchSelected(selected.toList()) }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "《${request.seriesTitle}》第 ${request.episode.seasonNumber} 季 第 ${request.episode.episodeNumber} 集",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Text(
                text = "共 ${files.size} 个版本",
                fontSize = 12.sp,
                color = palette.text2,
            )
        }
        Spacer(Modifier.height(10.dp))

        when {
            loading -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("正在加载版本列表…", fontSize = 13.sp, color = palette.text2)
                }
            }
            err.isNotBlank() -> {
                Text(err, fontSize = 13.sp, color = palette.danger)
            }
            files.isEmpty() -> {
                Text("未查询到关联视频文件", fontSize = 13.sp, color = palette.text2)
            }
            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    files.forEachIndexed { idx, f ->
                        val checked = f.mediaGuid.isNotBlank() && f.mediaGuid in selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (checked) palette.primarySoft
                                    else palette.bg2.copy(alpha = 0.55f),
                                )
                                .border(
                                    width = if (checked) 1.dp else 0.75.dp,
                                    color = if (checked) palette.primary.copy(alpha = 0.6f) else palette.divider,
                                    shape = RoundedCornerShape(14.dp),
                                )
                                .clickable {
                                    if (f.mediaGuid.isNotBlank()) {
                                        if (checked) selected.remove(f.mediaGuid) else selected.add(f.mediaGuid)
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "${idx + 1}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text2,
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = f.filename,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.text0,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    val durMin = (f.durationSec / 60.0).toInt()
                                    if (durMin > 0) {
                                        Text("${durMin} 分钟", fontSize = 11.sp, color = palette.text2)
                                    }
                                    if (f.createTimeMs > 0L) {
                                        val ts = if (f.createTimeMs < 1_000_000_000_000L) f.createTimeMs * 1000L else f.createTimeMs
                                        val dateStr = remember(ts) {
                                            SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ts))
                                        }
                                        Text("添加于 $dateStr", fontSize = 11.sp, color = palette.text2)
                                    }
                                    f.badges.forEach { badge ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(palette.bg1.copy(alpha = 0.7f))
                                                .padding(horizontal = 5.dp, vertical = 1.dp),
                                        ) {
                                            Text(badge, fontSize = 10.sp, fontWeight = FontWeight.Medium, color = palette.text1)
                                        }
                                    }
                                }
                                Text(
                                    text = "位置：${f.filePath}",
                                    fontSize = 11.sp,
                                    color = palette.text2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (checked) palette.primary else Color.Transparent)
                                    .border(
                                        width = 1.5.dp,
                                        color = if (checked) palette.primary else palette.text3,
                                        shape = RoundedCornerShape(6.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (checked) {
                                    Icon(Icons.Rounded.Check, null, tint = palette.primaryOn, modifier = Modifier.size(13.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeEditMetaDialog(
    request: EpisodeActionRequest,
    repository: FnMediaRepository,
    session: FnSession,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }
    var loadedOk by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf(request.episode.title) }
    var airDate by remember { mutableStateOf(request.episode.airDate.take(10)) }
    var overview by remember { mutableStateOf(request.episode.overview) }

    LaunchedEffect(request.episode.guid) {
        loading = true
        err = ""
        val r = repository.fetchEpisodeEditFields(session, request.episode.guid)
        if (r.isSuccess) {
            val fields = r.getOrThrow()
            loadedOk = true
            title = fields.title.ifBlank { request.episode.title }
            airDate = fields.airDate.ifBlank { request.episode.airDate.take(10) }
            overview = fields.overview.ifBlank { request.episode.overview }
        } else {
            err = r.exceptionOrNull()?.message ?: "加载元数据失败"
        }
        loading = false
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = palette.primary,
        unfocusedBorderColor = palette.divider,
        focusedTextColor = palette.text0,
        unfocusedTextColor = palette.text0,
        focusedLabelColor = palette.primary,
        unfocusedLabelColor = palette.text2,
    )

    EpGlassDialog(
        title = "编辑元数据",
        icon = Icons.Rounded.Edit,
        onDismiss = { if (!saving) onDismiss() },
        actions = {
            EpGlassActionBtn("取消", enabled = !saving) { onDismiss() }
            EpGlassActionBtn("保存到飞牛", primary = true, busy = saving, enabled = !loading && !saving && loadedOk) {
                saving = true
                err = ""
                scope.launch {
                    val r = repository.saveEpisodeEditFields(
                        session = session,
                        itemGuid = request.episode.guid,
                        title = title,
                        airDate = airDate,
                        overview = overview,
                    )
                    saving = false
                    if (r.isSuccess) {
                        onSaved()
                    } else {
                        err = r.exceptionOrNull()?.message ?: "保存失败"
                    }
                }
            }
        },
    ) {
        if (loading) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.primary)
                Spacer(Modifier.width(8.dp))
                Text("正在读取单集元数据…", fontSize = 13.sp, color = palette.text2)
            }
        } else {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("标题") },
                singleLine = true,
                colors = fieldColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = airDate,
                onValueChange = { airDate = it },
                label = { Text("播出时间（YYYY-MM-DD）") },
                singleLine = true,
                colors = fieldColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = overview,
                onValueChange = { overview = it },
                label = { Text("简介") },
                minLines = 3,
                maxLines = 5,
                colors = fieldColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            if (err.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(err, fontSize = 12.sp, color = palette.danger)
            }
        }
    }
}

@Composable
private fun EpisodeScrapMatchDialog(
    request: EpisodeActionRequest,
    mediaGuids: List<String>,
    repository: FnMediaRepository,
    session: FnSession,
    onDismiss: () -> Unit,
    onApplied: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    var keyword by remember { mutableStateOf(request.seriesTitle.ifBlank { request.episode.title }) }
    var seasonText by remember { mutableStateOf(request.episode.seasonNumber.toString()) }
    var episodeText by remember { mutableStateOf(request.episode.episodeNumber.toString()) }
    var searching by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<FnScrapHit>>(emptyList()) }
    var selectedIdx by remember { mutableIntStateOf(-1) }

    fun doSearch() {
        val kw = keyword.trim()
        if (kw.isEmpty() || searching) return
        searching = true
        err = ""
        selectedIdx = -1
        scope.launch {
            val r = repository.scrapSearch(session, kw, request.episode.guid)
            searching = false
            if (r.isSuccess) {
                hits = r.getOrDefault(emptyList())
                if (hits.isNotEmpty()) selectedIdx = 0
            } else {
                err = r.exceptionOrNull()?.message ?: "搜索失败"
                hits = emptyList()
            }
        }
    }

    LaunchedEffect(request.episode.guid) {
        if (keyword.isNotBlank()) doSearch()
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = palette.primary,
        unfocusedBorderColor = palette.divider,
        focusedTextColor = palette.text0,
        unfocusedTextColor = palette.text0,
        focusedLabelColor = palette.primary,
        unfocusedLabelColor = palette.text2,
    )

    EpGlassDialog(
        title = if (mediaGuids.isNotEmpty()) "匹配所选 ${mediaGuids.size} 个版本" else "手动匹配影片",
        icon = Icons.Rounded.Search,
        onDismiss = { if (!applying) onDismiss() },
        actions = {
            EpGlassActionBtn("取消", enabled = !applying) { onDismiss() }
            EpGlassActionBtn(
                label = "应用匹配",
                primary = true,
                busy = applying,
                enabled = !applying && selectedIdx in hits.indices,
            ) {
                val hit = hits.getOrNull(selectedIdx) ?: return@EpGlassActionBtn
                applying = true
                err = ""
                scope.launch {
                    val sNo = seasonText.trim().toIntOrNull() ?: request.episode.seasonNumber
                    val eNo = episodeText.trim().toIntOrNull() ?: request.episode.episodeNumber
                    val r = repository.scrapRescrap(
                        session = session,
                        itemGuid = request.episode.guid,
                        hit = hit,
                        mediaGuids = mediaGuids,
                        seasonNumber = sNo,
                        episodeNumber = eNo,
                    )
                    applying = false
                    if (r.isSuccess) {
                        onApplied()
                    } else {
                        err = r.exceptionOrNull()?.message ?: "匹配失败"
                    }
                }
            }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = keyword,
                onValueChange = { keyword = it },
                label = { Text("影片标题") },
                singleLine = true,
                colors = fieldColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f),
            )
            EpGlassActionBtn("搜索", primary = true, busy = searching, enabled = !searching && keyword.isNotBlank()) {
                doSearch()
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = seasonText,
                onValueChange = { seasonText = it.filter { c -> c.isDigit() } },
                label = { Text("季号") },
                singleLine = true,
                colors = fieldColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = episodeText,
                onValueChange = { episodeText = it.filter { c -> c.isDigit() } },
                label = { Text("集号") },
                singleLine = true,
                colors = fieldColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))

        if (err.isNotBlank()) {
            Text(err, fontSize = 12.sp, color = palette.danger, modifier = Modifier.padding(bottom = 6.dp))
        }

        if (searching) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.primary)
                Spacer(Modifier.width(8.dp))
                Text("正在检索匹配结果…", fontSize = 12.sp, color = palette.text2)
            }
        } else if (hits.isEmpty()) {
            Text("暂无匹配结果，可修改关键词重试。", fontSize = 12.sp, color = palette.text2)
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 200.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                hits.forEachIndexed { idx, h ->
                    val active = idx == selectedIdx
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (active) palette.primarySoft else palette.bg2.copy(alpha = 0.55f))
                            .border(
                                width = if (active) 1.dp else 0.75.dp,
                                color = if (active) palette.primary.copy(alpha = 0.6f) else palette.divider,
                                shape = RoundedCornerShape(12.dp),
                            )
                            .clickable { selectedIdx = idx }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = h.title,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) palette.primary else palette.text0,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = listOfNotNull(
                                if (h.type.equals("Movie", true)) "电影" else "剧集",
                                h.releaseDate.take(4).takeIf { it.isNotBlank() },
                                if (h.numberOfSeasons > 0) "${h.numberOfSeasons} 季" else null,
                                h.sourceId,
                            ).joinToString(" / ")
                            Text(sub, fontSize = 11.sp, color = palette.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (active) {
                            Icon(Icons.Rounded.Check, null, tint = palette.primary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpGlassDialog(
    title: String,
    icon: ImageVector,
    dangerHeader: Boolean = false,
    onDismiss: () -> Unit,
    actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val cardMaxWidth = if (layout.isTablet) 480.dp else 440.dp
    val headerTint = if (dangerHeader) palette.danger else palette.primary
    val headerBg = if (dangerHeader) palette.danger.copy(alpha = 0.14f) else palette.primarySoft

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = cardMaxWidth)
                .fillMaxWidth()
                .liquidGlassSurface(
                    cornerRadius = 22.dp,
                    isDark = palette.isDark,
                    strong = true,
                )
                .background(if (palette.isDark) Color(0xF2171D2B) else Color(0xFAFFFFFF))
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(headerBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, tint = headerTint, modifier = Modifier.size(17.dp))
                }
                Text(
                    text = title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, "关闭", tint = palette.text2, modifier = Modifier.size(17.dp))
                }
            }
            Spacer(Modifier.height(14.dp))
            content()
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                actions()
            }
        }
    }
}

@Composable
private fun EpGlassActionBtn(
    label: String,
    primary: Boolean = false,
    dangerSolid: Boolean = false,
    dangerOutline: Boolean = false,
    busy: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val bg = when {
        dangerSolid -> palette.danger
        dangerOutline -> palette.danger.copy(alpha = 0.14f)
        primary -> palette.primary
        else -> palette.bg2.copy(alpha = 0.7f)
    }
    val fg = when {
        dangerSolid -> Color.White
        dangerOutline -> palette.danger
        primary -> palette.primaryOn
        else -> palette.text0
    }
    val borderColor = when {
        dangerOutline -> palette.danger.copy(alpha = 0.42f)
        !primary && !dangerSolid -> palette.divider
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (enabled) bg else bg.copy(alpha = 0.42f))
            .border(if (borderColor != Color.Transparent) 0.75.dp else 0.dp, borderColor, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.8.dp, color = fg)
        }
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (primary || dangerSolid) FontWeight.SemiBold else FontWeight.Medium,
            color = if (enabled) fg else fg.copy(alpha = 0.55f),
            maxLines = 1,
        )
    }
}

@Composable
private fun EpQuickPill(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(AniBoxRadius.md))
            .background(if (active) activeColor.copy(alpha = 0.16f) else palette.bg2)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = if (active) activeColor else palette.text1, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (active) activeColor else palette.text0,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EpSheetItem(
    icon: ImageVector,
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val tint = if (danger) palette.danger else palette.text1
    val textColor = if (danger) palette.danger else palette.text0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AniBoxRadius.md))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
        )
    }
}

@Composable
private fun EpRadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(if (selected) palette.primarySoft else palette.bg2.copy(alpha = 0.5f))
            .border(
                width = if (selected) 1.dp else 0.75.dp,
                color = if (selected) palette.primary.copy(alpha = 0.55f) else palette.divider,
                shape = RoundedCornerShape(13.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) palette.primary else palette.text0,
        )
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (selected) palette.primary else Color.Transparent)
                .border(
                    width = 1.5.dp,
                    color = if (selected) palette.primary else palette.text3,
                    shape = RoundedCornerShape(999.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(Icons.Rounded.Check, null, tint = palette.primaryOn, modifier = Modifier.size(12.dp))
            }
        }
    }
}
