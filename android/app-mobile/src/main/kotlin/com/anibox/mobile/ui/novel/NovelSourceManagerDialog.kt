package com.anibox.mobile.ui.novel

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import kotlinx.coroutines.launch

/**
 * 轻小说书源管理与 Legado JSON 导入弹窗：
 * - 切换内置直连源（轻小说文库主站 / 备用镜像）或自定义导入源
 * - 支持网络 URL 导入（兼容 GitHub / jsDelivr Legado 书源 JSON）与粘贴 JSON 导入
 */
@Composable
fun NovelSourceManagerDialog(
    onSourceChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val colors = rememberArchiveColors()
    val scope = rememberCoroutineScope()
    val sourceState by NovelSourceEngine.state.collectAsState()

    var importUrl by remember { mutableStateOf("") }
    var importJson by remember { mutableStateOf("") }
    var showJsonPaste by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surface)
                .border(0.8.dp, colors.outline, RoundedCornerShape(14.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ArchiveSection(
                title = "轻小说书源",
                code = "SOURCES / LEGADO & WENKU8",
            )

            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(sourceState.sources, key = { it.id }) { src ->
                    val active = src.id == sourceState.activeSource.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) colors.accent.copy(alpha = 0.14f) else colors.glassBg)
                            .border(
                                width = if (active) 1.dp else 0.7.dp,
                                color = if (active) colors.accent else colors.outline,
                                shape = RoundedCornerShape(8.dp),
                            )
                            .clickable {
                                AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                NovelSourceEngine.selectActiveSource(context, src.id)
                                onSourceChanged()
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = src.name,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (active) colors.accent else colors.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = src.group,
                                    fontSize = 10.5.sp,
                                    color = colors.muted,
                                )
                            }
                            Text(
                                text = src.baseUrl,
                                fontSize = 11.sp,
                                color = colors.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (active) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        } else if (!src.builtIn) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "删除书源",
                                tint = colors.muted,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable {
                                        NovelSourceEngine.removeCustomSource(context, src.id)
                                    },
                            )
                        }
                    }
                }
            }

            // 网络导入 Legado 书源 JSON
            OutlinedTextField(
                value = importUrl,
                onValueChange = { importUrl = it },
                singleLine = true,
                placeholder = { Text("输入 Legado 书源 JSON 链接", fontSize = 12.sp) },
                modifier = Modifier.fillMaxWidth(),
            )

            // 社区公开书源一键填入
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NovelSourceEngine.communityLegadoPresets.forEach { (label, url) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.glassBg)
                            .border(0.6.dp, colors.outline, RoundedCornerShape(6.dp))
                            .clickable { importUrl = url }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Rounded.Link, contentDescription = null, tint = colors.muted, modifier = Modifier.size(13.dp))
                            Text(label, fontSize = 11.sp, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            if (showJsonPaste) {
                OutlinedTextField(
                    value = importJson,
                    onValueChange = { importJson = it },
                    maxLines = 4,
                    placeholder = { Text("粘贴 Legado 书源 JSON 内容", fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (!statusText.isNullOrBlank()) {
                Text(statusText.orEmpty(), fontSize = 12.sp, color = colors.accent)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(colors.glassBg)
                        .border(0.8.dp, colors.outline, RoundedCornerShape(999.dp))
                        .clickable { showJsonPaste = !showJsonPaste },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (showJsonPaste) "收起粘贴框" else "粘贴 JSON",
                        fontSize = 12.5.sp,
                        color = colors.ink,
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1.2f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(colors.accent)
                        .clickable(enabled = !busy) {
                            scope.launch {
                                busy = true
                                statusText = null
                                val res = if (showJsonPaste && importJson.isNotBlank()) {
                                    NovelSourceEngine.importSourcesFromJson(context, importJson)
                                } else {
                                    NovelSourceEngine.importSourcesFromUrl(context, importUrl)
                                }
                                res.onSuccess { count ->
                                    statusText = "成功导入 $count 个书源"
                                    importUrl = ""
                                    importJson = ""
                                    onSourceChanged()
                                }.onFailure { err ->
                                    statusText = err.message ?: "导入失败"
                                }
                                busy = false
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                    } else {
                        Text("导入书源", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                }
            }
        }
    }
}
