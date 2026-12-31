package com.anibox.mobile.ui.profile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.iptv.IptvRepository
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.tvlink.MobileQrScanBus
import kotlinx.coroutines.launch

/**
 * 手机端「NAS 增强服务」二级设置页：
 * 支持填写 AniBox FPK 地址与 ABK1_ 授权码、设备激活、共享内置多平台弹幕与智能跳过，
 * 并内置完整的逐跳 Debug 测试面板（弹幕匹配 + 片头片尾签名接口）。
 */
@Composable
fun NasServiceSettingsPage(
    onConfigChanged: (NasServiceConfig) -> Unit = {},
    onOpenSmartSkip: () -> Unit = {},
    onOpenMusicOnline: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val store = remember(context) { NasServiceStore(context) }

    var config by remember { mutableStateOf(store.load()) }
    var activating by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    var debugKeyword by remember { mutableStateOf("凡人修仙传") }
    var debugEpisode by remember { mutableStateOf("1") }
    var debugGuid by remember { mutableStateOf("") }
    var debugging by remember { mutableStateOf(false) }
    var debugReport by remember { mutableStateOf<NasDebugReport?>(null) }

    fun persist(next: NasServiceConfig) {
        config = next
        store.save(next)
        onConfigChanged(next)
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        AniBoxToast.show("已复制$label")
    }

    ProfileSubPageScaffold(
        title = "NAS 增强服务",
        onBack = onDismiss,
    ) {
        // 1. 连接与授权
        Column {
            SettingsSectionTitle("服务连接与授权码")
            SettingsGroupCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "启用 AniBox NAS 增强服务",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                        )
                        Text(
                            text = "设备标识：${config.instanceId}",
                            fontSize = 11.sp,
                            color = palette.text1,
                        )
                    }
                    Switch(
                        checked = config.enabled,
                        onCheckedChange = { persist(config.copy(enabled = it)) },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = palette.primary,
                            checkedThumbColor = Color.White,
                        ),
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = config.serverUrl,
                        onValueChange = { config = config.copy(serverUrl = it) },
                        label = { Text("NAS 服务地址（如 http://192.168.1.10:22350）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = config.authCode,
                        onValueChange = { config = config.copy(authCode = it) },
                        label = { Text("ABK1 授权码", fontSize = 12.sp) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF0A84FF).copy(alpha = 0.14f))
                                .clickable(enabled = !activating) {
                                    MobileQrScanBus.open(
                                        title = "扫码配对 NAS",
                                        hint = "支持扫描 Web 端 NAS 配对码或 AniBox 电视二维码",
                                        onCustomRawResult = { raw ->
                                            val (srv, auth) = NasServiceStore.parseMusicLinkOrPair(raw)
                                            if (srv.isNotBlank()) {
                                                config = config.copy(
                                                    serverUrl = srv,
                                                    authCode = auth.ifBlank { config.authCode },
                                                )
                                                statusError = false
                                                statusText = "已扫码识别 NAS 地址，请点击「测试并激活」"
                                                true
                                            } else {
                                                false
                                            }
                                        },
                                    )
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCodeScanner,
                                contentDescription = null,
                                tint = Color(0xFF0A84FF),
                                modifier = Modifier.size(16.dp),
                            )
                            Text("扫一扫", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF0A84FF))
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.bg2)
                                .clickable(enabled = !activating) {
                                    persist(config)
                                    statusError = false
                                    statusText = "配置已保存"
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("保存", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.primary)
                                .clickable(enabled = !activating) {
                                    activating = true
                                    statusText = null
                                    scope.launch {
                                        val res = store.activateAndProbe(config, BuildConfig.VERSION_NAME)
                                        activating = false
                                        res.onSuccess { r ->
                                            val syncedConfig = config.copy(
                                                enabled = true,
                                                instanceId = r.instanceId,
                                                useIptv = true,
                                                iptvPlaylistPath = r.iptvEndpoint,
                                                iptvEpgPath = r.iptvEpgEndpoint,
                                                iptvServerVersion = r.iptvVersion,
                                            )
                                            persist(syncedConfig)
                                            val iptvSummary = if (r.iptv) {
                                                val iptvSync = IptvRepository.syncFromNas(
                                                    context = context,
                                                    force = true,
                                                    overrideConfig = syncedConfig,
                                                )
                                                iptvSync.fold(
                                                    onSuccess = { snap -> "直播已自动接入(${snap.totalChannels}台)" },
                                                    onFailure = { "直播已配置(后台初始化中)" },
                                                )
                                            } else {
                                                "直播未启动"
                                            }
                                            val djSummary = if (r.duanju) {
                                                "短剧=运行中${r.duanjuVersion.takeIf { it.isNotBlank() }?.let { "(v$it)" }.orEmpty()}"
                                            } else {
                                                "短剧=未启动"
                                            }
                                            val musicSummary = if (r.musicOnline) {
                                                "音乐源=运行中"
                                            } else {
                                                "音乐源=未启用"
                                            }
                                            statusError = false
                                            statusText =
                                                "激活成功 / v${r.serverVersion.ifBlank { "2.0" }} / 弹幕=${if (r.danmuApi) "运行中" else "未启动"} / $iptvSummary / $djSummary / $musicSummary"
                                        }.onFailure { e ->
                                            statusError = true
                                            statusText = e.message ?: "连接失败"
                                        }
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (activating) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                            } else {
                                Text("测试并激活", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                        }
                    }

                    statusText?.let { msg ->
                        Text(
                            text = msg,
                            fontSize = 12.sp,
                            color = if (statusError) Color(0xFFFF453A) else Color(0xFF30D158),
                        )
                    }
                }
            }
        }

        // 2. 能力联动
        Column {
            SettingsSectionTitle("功能联动")
            SettingsGroupCard {
                NasToggleRow(
                    title = "自动接入 NAS IPTV",
                    subtitle = "配对后自动获取 NAS IPTV 源并接入发现页",
                    checked = config.useIptv,
                    onCheckedChange = { on ->
                        val next = config.copy(useIptv = on)
                        persist(next)
                        if (on && next.isPairedReady()) {
                            scope.launch {
                                IptvRepository.syncFromNas(context, force = true, overrideConfig = next)
                            }
                        }
                    },
                )
                NasToggleRow(
                    title = "自动接入 NAS 红果短剧",
                    subtitle = "通过 NAS 内置红果短剧引擎接入发现页「短剧」并支持连播",
                    checked = config.useDuanju,
                    onCheckedChange = { persist(config.copy(useDuanju = it)) },
                )
                NasToggleRow(
                    title = "自动接入 NAS 音乐源引擎",
                    subtitle = config.effectiveMusicOnlineEndpoint().ifBlank { "配对后共享 Web 端 LX/MusicFree 音源、网易云日推与导入歌单" },
                    checked = config.useMusicOnline,
                    onCheckedChange = { persist(config.copy(useMusicOnline = it)) },
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenMusicOnline() }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("音乐源引擎链接与状态", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                        Text(
                            text = config.effectiveMusicOnlineEndpoint().ifBlank { "查看链接、粘贴快捷配对或测试聚合搜歌" },
                            fontSize = 11.5.sp,
                            fontFamily = if (config.effectiveMusicOnlineEndpoint().isNotBlank()) FontFamily.Monospace else FontFamily.Default,
                            color = palette.text1,
                        )
                    }
                    Text("管理 ›", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primary)
                }
                NasToggleRow(
                    title = "共享 NAS 内置多平台弹幕源",
                    subtitle = "播放时自动合并 NAS 内置 danmu_api 弹幕",
                    checked = config.useDanmu,
                    onCheckedChange = { persist(config.copy(useDanmu = it)) },
                )
                NasToggleRow(
                    title = "使用 NAS 智能片头片尾",
                    subtitle = "播放飞牛剧集时自动拉取 NAS 本地分析分段",
                    checked = config.useSkip,
                    onCheckedChange = { persist(config.copy(useSkip = it)) },
                )
                NasToggleRow(
                    title = "新集起播自动跳过片头",
                    subtitle = "命中片头分段时自动开启片头跳过",
                    checked = config.autoSkipIntro,
                    enabled = config.useSkip,
                    onCheckedChange = { persist(config.copy(autoSkipIntro = it)) },
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenSmartSkip() }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("片头片尾分析管理", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                        Text("筛选 NAS 本地剧集、查看任务进度、手动微调分段", fontSize = 12.sp, color = palette.text1)
                    }
                    Text("进入 ›", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primary)
                }
            }
        }

        // 3. 详细 Debug 测试面板
        Column {
            SettingsSectionTitle("详细 Debug 测试")
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = debugKeyword,
                            onValueChange = { debugKeyword = it },
                            label = { Text("测试片名关键词", fontSize = 12.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = debugEpisode,
                            onValueChange = { debugEpisode = it.filter(Char::isDigit).take(4) },
                            label = { Text("集号", fontSize = 12.sp) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(84.dp),
                        )
                    }
                    OutlinedTextField(
                        value = debugGuid,
                        onValueChange = { debugGuid = it },
                        label = { Text("测试剧集 episodeGuid（可选，测片头片尾用）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.primary)
                                .clickable(enabled = !debugging) {
                                    debugging = true
                                    debugReport = null
                                    scope.launch {
                                        debugReport = store.debugDanmuPipeline(
                                            cfg = config,
                                            keyword = debugKeyword,
                                            episodeNumber = debugEpisode.toIntOrNull() ?: 1,
                                        )
                                        debugging = false
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (debugging) "测试中..." else "测试弹幕全链路",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.bg2)
                                .clickable(enabled = !debugging) {
                                    debugging = true
                                    debugReport = null
                                    scope.launch {
                                        debugReport = store.debugSmartSkipEndpoint(
                                            cfg = config,
                                            episodeGuid = debugGuid,
                                        )
                                        debugging = false
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "测试片头片尾接口",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text0,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.bg2)
                                .clickable(enabled = !debugging) {
                                    debugging = true
                                    debugReport = null
                                    scope.launch {
                                        debugReport = store.debugIptvEndpoint(config)
                                        debugging = false
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (debugging) "测试中..." else "测试直播源 (IPTV)",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text0,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.bg2)
                                .clickable(enabled = !debugging) {
                                    debugging = true
                                    debugReport = null
                                    scope.launch {
                                        debugReport = store.debugMusicOnlineEndpoint(config)
                                        debugging = false
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (debugging) "测试中..." else "测试音乐源引擎",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text0,
                            )
                        }
                    }

                    debugReport?.let { rep ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.bg2.copy(alpha = 0.65f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (rep.ok) "PASS · ${rep.title}" else "FAIL · ${rep.title}",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (rep.ok) Color(0xFF30D158) else Color(0xFFFF453A),
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "复制日志",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.primary,
                                    modifier = Modifier.clickable {
                                        copyToClipboard("Debug日志", rep.toPrettyJson())
                                    },
                                )
                            }
                            rep.steps.forEach { st ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = "${if (st.ok) "[OK]" else "[ERR]"} ${st.step}",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (st.ok) palette.text0 else Color(0xFFFF453A),
                                        )
                                        if (st.ms > 0) {
                                            Text(
                                                text = "${st.ms}ms",
                                                fontSize = 11.sp,
                                                color = palette.text1,
                                            )
                                        }
                                    }
                                    Text(
                                        text = st.summary,
                                        fontSize = 11.5.sp,
                                        color = palette.text0,
                                    )
                                    if (st.detail.isNotBlank()) {
                                        Text(
                                            text = st.detail,
                                            fontSize = 10.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = palette.text1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun NasToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) palette.text0 else palette.text1,
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = palette.text1,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = palette.primary,
                checkedThumbColor = Color.White,
            ),
        )
    }
}
