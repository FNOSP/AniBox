package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NetworkCheck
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
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.launch

/**
 * 全屏「自建与弹幕源」管理页（对齐桌面端 danmu_api 自建弹幕接口 + 弹弹play 配置）：
 * 1. 自建弹幕接口（danmu_api / 兼容弹弹play v2 协议，支持局域网 NAS 或公网地址，播放时自动叠加合并）
 * 2. 弹弹play 服务（默认内置自带 / 可选自定义接口与凭据）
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

    ProfileSubPageScaffold(
        title = "自建与弹幕源",
        onBack = onDismiss,
        scrollable = true,
    ) {
        // 1. 自建弹幕接口（danmu_api）
        SettingsGroupCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "自建弹幕接口（danmu_api）",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Text(
                        text = "支持局域网 NAS 或公网自建 danmu_api 端点，播放时与弹弹play 并行合并弹幕",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }

                if (settings.customSources.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        settings.customSources.forEach { src ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = src.name,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.text0,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = src.baseUrl,
                                        fontSize = 11.sp,
                                        color = palette.text2,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.NetworkCheck,
                                    contentDescription = "测试连通",
                                    tint = palette.text1,
                                    modifier = Modifier
                                        .size(20.dp)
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
                                    tint = palette.text2,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clickable {
                                            persist(settings.copy(customSources = settings.customSources.filterNot { it.id == src.id }))
                                        },
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text("名称（如 自建 danmu_api）", fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                    value = newUrl,
                    onValueChange = { newUrl = it },
                    placeholder = { Text("接口地址（如 http://192.168.1.2:9321 或 https://danmu.xxx.com）", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                    value = newToken,
                    onValueChange = { newToken = it },
                    placeholder = { Text("Token / Key（可选）", fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .glasmioPressScale(0.97f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (newUrl.isNotBlank()) palette.primary else palette.text2.copy(alpha = 0.25f))
                        .clickable(enabled = newUrl.isNotBlank()) {
                            val normalized = DanmakuSourceStore.normalizeBaseUrl(newUrl)
                            val added = CustomDanmakuSource(
                                name = newName.trim().ifBlank { "自建弹幕源" },
                                baseUrl = normalized,
                                token = newToken.trim(),
                                enabled = true,
                            )
                            persist(settings.copy(customSources = settings.customSources + added))
                            newName = ""
                            newUrl = ""
                            newToken = ""
                            probeIsErr = false
                            probeHint = "已添加自建弹幕源「${added.name}」"
                        },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Add, null, tint = palette.primaryOn, modifier = Modifier.size(16.dp))
                    Text(" 添加自建弹幕源", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                }

                if (probeHint.isNotBlank()) {
                    Text(
                        text = probeHint,
                        fontSize = 12.sp,
                        color = if (probeIsErr) palette.danger else Color(0xFF30A46C),
                    )
                }
            }
        }

        // 2. 弹弹play 服务配置（默认内置自带）
        SettingsGroupCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("弹弹play 服务", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = palette.text0)
                        Text(
                            text = if (useCustomDandan) "已启用自定义弹弹play 接口/凭据" else "默认使用 AniBox 内置自带弹弹play",
                            fontSize = 12.sp,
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
                        placeholder = { Text("自定义接口地址（留空走官方 api.dandanplay.net）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                    OutlinedTextField(
                        value = dandanAppId,
                        onValueChange = { dandanAppId = it },
                        placeholder = { Text("自定义 AppId（留空用内置默认）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                    OutlinedTextField(
                        value = dandanSecret,
                        onValueChange = { dandanSecret = it },
                        placeholder = { Text("自定义 AppSecret（留空用内置默认）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .glasmioPressScale(0.97f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.primary)
                                .clickable {
                                    persist(
                                        settings.copy(
                                            useCustomDandanplay = true,
                                            customDandanBaseUrl = DanmakuSourceStore.normalizeBaseUrl(dandanUrl),
                                            customDandanAppId = dandanAppId.trim(),
                                            customDandanAppSecret = dandanSecret.trim(),
                                        ),
                                    )
                                    probeIsErr = false
                                    probeHint = "已保存自定义弹弹play 配置"
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("保存配置", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                        }
                        Box(
                            modifier = Modifier
                                .height(40.dp)
                                .glasmioPressScale(0.97f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f))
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
                                        ),
                                    )
                                    probeIsErr = false
                                    probeHint = "已恢复内置默认弹弹play"
                                }
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("恢复默认", fontSize = 13.sp, color = palette.text1)
                        }
                    }
                }
            }
        }
    }
}
