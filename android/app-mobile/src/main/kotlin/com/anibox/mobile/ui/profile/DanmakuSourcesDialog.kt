package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

/**
 * 弹弹play（默认内置自带 / 可选自定义）与自定义弹幕源管理弹窗。
 */
@Composable
fun DanmakuSourcesDialog(
    store: DanmakuSourceStore,
    settings: DanmakuSourceSettings,
    onSettingsChanged: (DanmakuSourceSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    var useCustomDandan by remember { mutableStateOf(settings.useCustomDandanplay) }
    var dandanUrl by remember { mutableStateOf(settings.customDandanBaseUrl) }
    var dandanAppId by remember { mutableStateOf(settings.customDandanAppId) }
    var dandanSecret by remember { mutableStateOf(settings.customDandanAppSecret) }

    var newName by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    var newToken by remember { mutableStateOf("") }
    var probeHint by remember { mutableStateOf("") }
    var probeIsErr by remember { mutableStateOf(false) }

    fun persist(next: DanmakuSourceSettings) {
        store.save(next)
        onSettingsChanged(next)
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(if (palette.isDark) Color(0xFF151926) else Color(0xFFF7F9FC))
                .border(1.dp, palette.border, RoundedCornerShape(22.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("弹幕源配置", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = palette.text0)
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

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 1. 弹弹play 引擎配置（默认内置自带）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .liquidGlassSurface(cornerRadius = 14.dp, isDark = palette.isDark)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("弹弹play 服务", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = palette.text0)
                            Text(
                                text = if (useCustomDandan) "已启用自定义弹弹play 接口/凭据" else "默认使用 AniBox 内置自带弹弹play",
                                fontSize = 11.5.sp,
                                color = palette.text2,
                            )
                        }
                        Switch(
                            checked = useCustomDandan,
                            onCheckedChange = { checked ->
                                useCustomDandan = checked
                                persist(settings.copy(useCustomDandanplay = checked))
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = palette.primaryOn,
                                checkedTrackColor = palette.primary,
                            ),
                        )
                    }

                    if (useCustomDandan) {
                        OutlinedTextField(
                            value = dandanUrl,
                            onValueChange = { dandanUrl = it },
                            placeholder = { Text("自定义接口地址（留空走官方 api.dandanplay.net）", fontSize = 11.5.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = dandanAppId,
                            onValueChange = { dandanAppId = it },
                            placeholder = { Text("自定义 AppId（留空用内置默认）", fontSize = 11.5.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = dandanSecret,
                            onValueChange = { dandanSecret = it },
                            placeholder = { Text("自定义 AppSecret（留空用内置默认）", fontSize = 11.5.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.primary)
                                    .clickable {
                                        persist(
                                            settings.copy(
                                                useCustomDandanplay = true,
                                                customDandanBaseUrl = DanmakuSourceStore.normalizeBaseUrl(dandanUrl),
                                                customDandanAppId = dandanAppId.trim(),
                                                customDandanAppSecret = dandanSecret.trim(),
                                            )
                                        )
                                        probeIsErr = false
                                        probeHint = "已保存自定义弹弹play 配置"
                                    }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                            ) {
                                Text("保存配置", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                    .clickable {
                                        useCustomDandan = false
                                        dandanUrl = ""
                                        dandanAppId = ""
                                        dandanSecret = ""
                                        persist(
                                            settings.copy(
                                                useCustomDandanplay = false,
                                                customDandanBaseUrl = "",
                                                customDandanAppId = "",
                                                customDandanAppSecret = "",
                                            )
                                        )
                                        probeIsErr = false
                                        probeHint = "已恢复内置默认弹弹play"
                                    }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                            ) {
                                Text("恢复默认", fontSize = 12.sp, color = palette.text1)
                            }
                        }
                    }
                }

                HorizontalDivider(color = palette.divider, thickness = 0.6.dp)

                // 2. 自定义弹幕源列表
                Text("自定义弹幕源", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = palette.text0)

                if (settings.customSources.isEmpty()) {
                    Text(
                        text = "尚未添加自定义弹幕源，可添加兼容弹弹play v2 接口的自建弹幕服务",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                } else {
                    settings.customSources.forEach { src ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .liquidGlassSurface(cornerRadius = 12.dp, isDark = palette.isDark)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(src.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.text0, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(src.baseUrl, fontSize = 11.sp, color = palette.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(
                                imageVector = Icons.Rounded.NetworkCheck,
                                contentDescription = "测试连通",
                                tint = palette.primary,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable {
                                        scope.launch {
                                            probeIsErr = false
                                            probeHint = "正在测试「${src.name}」…"
                                            store.probeCustomSource(src.baseUrl)
                                                .onSuccess { msg ->
                                                    probeIsErr = false
                                                    probeHint = "${src.name}：$msg"
                                                }
                                                .onFailure { e ->
                                                    probeIsErr = true
                                                    probeHint = "${src.name}：${e.message ?: "连接失败"}"
                                                }
                                        }
                                    },
                            )
                            Switch(
                                checked = src.enabled,
                                onCheckedChange = { checked ->
                                    val updated = settings.customSources.map {
                                        if (it.id == src.id) it.copy(enabled = checked) else it
                                    }
                                    persist(settings.copy(customSources = updated))
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = palette.primaryOn,
                                    checkedTrackColor = palette.primary,
                                ),
                            )
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "删除",
                                tint = palette.danger,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable {
                                        persist(settings.copy(customSources = settings.customSources.filterNot { it.id == src.id }))
                                    },
                            )
                        }
                    }
                }

                // 新增自定义弹幕源表单
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .liquidGlassSurface(cornerRadius = 14.dp, isDark = palette.isDark)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("添加弹幕源", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = palette.text1)
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = { Text("名称（如 自建弹幕站）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newUrl,
                        onValueChange = { newUrl = it },
                        placeholder = { Text("接口地址（如 https://danmu.example.com）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newToken,
                        onValueChange = { newToken = it },
                        placeholder = { Text("Token / Key（可选）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (newName.isNotBlank() && newUrl.isNotBlank()) palette.primary else palette.primary.copy(alpha = 0.4f))
                            .clickable(enabled = newName.isNotBlank() && newUrl.isNotBlank()) {
                                val normalized = DanmakuSourceStore.normalizeBaseUrl(newUrl)
                                val added = CustomDanmakuSource(
                                    name = newName.trim(),
                                    baseUrl = normalized,
                                    token = newToken.trim(),
                                    enabled = true,
                                )
                                persist(settings.copy(customSources = settings.customSources + added))
                                newName = ""
                                newUrl = ""
                                newToken = ""
                                probeIsErr = false
                                probeHint = "已添加自定义弹幕源「${added.name}」"
                            },
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Add, null, tint = palette.primaryOn, modifier = Modifier.size(16.dp))
                        Text(" 添加弹幕源", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
                    }
                }

                if (probeHint.isNotBlank()) {
                    Text(
                        text = probeHint,
                        fontSize = 12.sp,
                        color = if (probeIsErr) palette.danger else Color(0xFF30A46C),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.primary)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Text("完成", fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
            }
        }
    }
}
