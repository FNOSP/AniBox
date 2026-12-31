package com.anibox.mobile.ui.profile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.music.data.MusicOnlineClient
import com.anibox.mobile.music.data.MusicOnlineStatus
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.MusicOnlineDisclaimerDialog
import com.anibox.mobile.ui.music.theme.MusicHomeMode
import com.anibox.mobile.ui.music.theme.MusicPlayerStyle
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.tvlink.MobileQrScanBus
import kotlinx.coroutines.launch

/**
 * 手机端「音乐源引擎」独立二级设置页：
 * - 直观展示当前接入的 Web 端（NAS）音乐源引擎完整链接（`/api/v1/music-online`）与实时连通状态；
 * - 支持直接粘贴 Web 端复制的「手机端快捷配对链接（`anibox-music://pair?...`）」或「音乐源接口地址（`http://.../api/v1/music-online`）」，
 *   自动拆分服务地址与 ABK1 授权码并与「NAS 增强服务」双向共享；
 * - 实时展示服务端 LX/MusicFree 启用插件数、网易云账号昵称、已导入歌单数、边听边存曲目数，并内置全链路搜歌诊断。
 */
@Composable
fun MusicOnlineSettingsPage(
    onConfigChanged: (NasServiceConfig) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val store = remember(context) { NasServiceStore(context) }
    val onlineClient = remember(context) { MusicOnlineClient(context) }

    var config by remember { mutableStateOf(store.load()) }
    var linkDraft by remember {
        mutableStateOf(
            config.effectiveMusicOnlineEndpoint().ifBlank { config.serverUrl },
        )
    }
    var authDraft by remember { mutableStateOf(config.authCode) }

    var probing by remember { mutableStateOf(false) }
    var onlineStatus by remember { mutableStateOf<MusicOnlineStatus?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    var debugging by remember { mutableStateOf(false) }
    var debugReport by remember { mutableStateOf<NasDebugReport?>(null) }
    var showOnlineTermsDialog by remember { mutableStateOf(false) }

    fun persist(next: NasServiceConfig) {
        config = next
        store.save(next)
        onConfigChanged(next)
    }

    fun copyText(label: String, value: String) {
        if (value.isBlank()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        AniBoxToast.show("已复制$label")
    }

    fun probeNow() {
        if (probing) return
        probing = true
        scope.launch {
            onlineStatus = onlineClient.probeStatus()
            probing = false
        }
    }

    LaunchedEffect(Unit) {
        MusicUiPreferences.ensureLoaded(context)
        probeNow()
    }

    val musicUiSettings by MusicUiPreferences.settings.collectAsState()
    val effectiveEndpoint = config.effectiveMusicOnlineEndpoint()

    ProfileSubPageScaffold(
        title = "音乐源引擎",
        onBack = onDismiss,
    ) {
        // 0. 音乐播放器界面样式切换（Namida ↔ YumaPlayer 两套完整复刻随时互切）
        Column {
            SettingsSectionTitle("音乐播放器界面样式")
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MusicPlayerStyle.entries.forEach { style ->
                            val active = musicUiSettings.playerStyle == style
                            val shape = RoundedCornerShape(12.dp)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(shape)
                                    .background(if (active) palette.primary.copy(alpha = 0.14f) else palette.bg2.copy(alpha = 0.6f))
                                    .border(
                                        width = if (active) 1.4.dp else 0.8.dp,
                                        color = if (active) palette.primary else palette.text1.copy(alpha = 0.16f),
                                        shape = shape,
                                    )
                                    .clickable {
                                        MusicUiPreferences.setPlayerStyle(context, style)
                                        AniBoxToast.show("已切换至 ${style.displayName} 播放器")
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = style.displayName,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (active) palette.primary else palette.text0,
                                )
                                Text(
                                    text = style.subtitle,
                                    fontSize = 11.5.sp,
                                    color = palette.text1,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1. 接入状态总览与 Web 端链接展示
        Column {
            SettingsSectionTitle("Web 端音乐源接入状态")
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val st = onlineStatus
                            Text(
                                text = when {
                                    probing -> "正在探测 Web 端音乐源引擎..."
                                    st?.ready == true -> "已接入 Web 端音乐源引擎"
                                    !config.isPairedReady() -> "尚未接入 Web 端音乐源"
                                    !config.useMusicOnline -> "已暂停联动"
                                    else -> "连接异常"
                                },
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    onlineStatus?.ready == true -> Color(0xFF30D158)
                                    probing -> palette.text0
                                    else -> Color(0xFFFF9F0A)
                                },
                            )
                            Text(
                                text = onlineStatus?.message?.ifBlank { "等待探测" } ?: "等待探测",
                                fontSize = 12.sp,
                                color = palette.text1,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.bg2)
                                .clickable(enabled = !probing) { probeNow() }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = if (probing) "探测中" else "刷新状态",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text0,
                            )
                        }
                    }

                    // 完整展示当前已接入的音乐源接口地址（完整换行绝不截断）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.bg2.copy(alpha = 0.7f))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "当前音乐源引擎链接",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text1,
                            )
                            if (effectiveEndpoint.isNotBlank()) {
                                Text(
                                    text = "复制链接",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.primary,
                                    modifier = Modifier.clickable {
                                        copyText("音乐源引擎链接", effectiveEndpoint)
                                    },
                                )
                            }
                        }
                        Text(
                            text = effectiveEndpoint.ifBlank { "未配置（请粘贴下方 Web 端音乐源链接或快捷配对链接）" },
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = palette.text0,
                        )
                    }

                    // 服务端能力实时摘要（插件数 / 网易云 / 歌单 / 边听边存）
                    onlineStatus?.takeIf { it.ready }?.let { st ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MusicStatMiniCard(
                                label = "社区插件",
                                value = "${st.pluginCount} / ${st.totalPlugins}",
                                modifier = Modifier.weight(1f),
                            )
                            MusicStatMiniCard(
                                label = "网易云",
                                value = if (st.neteaseLoggedIn) st.neteaseNickname.ifBlank { "已登录" } else "热榜模式",
                                modifier = Modifier.weight(1f),
                            )
                            MusicStatMiniCard(
                                label = "导入歌单",
                                value = "${st.playlistCount} 个",
                                modifier = Modifier.weight(1f),
                            )
                            MusicStatMiniCard(
                                label = "NAS 曲库",
                                value = "${st.savedCount} 首",
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // 2. 配置 Web 端音乐源链接与授权
        Column {
            SettingsSectionTitle("接入配置（与 NAS 增强服务共享）")
            SettingsGroupCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "启用 Web 端音乐源引擎",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                        )
                        Text(
                            text = "在音乐首页与媒体库搜索中同步社区音源、网易云日推与导入歌单",
                            fontSize = 12.sp,
                            color = palette.text1,
                        )
                    }
                    Switch(
                        checked = config.useMusicOnline && musicUiSettings.onlineModeTermsAccepted,
                        onCheckedChange = { on ->
                            if (on && !musicUiSettings.onlineModeTermsAccepted) {
                                showOnlineTermsDialog = true
                            } else {
                                persist(config.copy(useMusicOnline = on))
                                if (!on) {
                                    MusicUiPreferences.setHomeMode(context, MusicHomeMode.FN_NATIVE)
                                }
                                probeNow()
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = palette.primary,
                            checkedThumbColor = Color.White,
                        ),
                    )
                }

                if (showOnlineTermsDialog) {
                    MusicOnlineDisclaimerDialog(
                        actionLabel = "确认并启用在线音乐源",
                        onConfirm = {
                            showOnlineTermsDialog = false
                            MusicUiPreferences.acceptOnlineModeTerms(context)
                            persist(config.copy(useMusicOnline = true))
                            probeNow()
                            AniBoxToast.show("已同意条款并启用在线音乐源")
                        },
                        onDismiss = { showOnlineTermsDialog = false },
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = linkDraft,
                        onValueChange = { raw ->
                            linkDraft = raw
                            val (parsedSrv, parsedAuth) = NasServiceStore.parseMusicLinkOrPair(raw)
                            if (parsedAuth.isNotBlank()) {
                                authDraft = parsedAuth
                                if (parsedSrv.isNotBlank()) {
                                    linkDraft = "$parsedSrv/api/v1/music-online"
                                }
                                statusError = false
                                statusText = "已自动识别快捷配对链接中的服务地址与 ABK1 授权码"
                            }
                        },
                        label = { Text("Web 端音乐源链接或快捷配对链接", fontSize = 12.sp) },
                        placeholder = {
                            Text("粘贴 http://IP:22350/api/v1/music-online 或 anibox-music://pair?...", fontSize = 11.5.sp)
                        },
                        singleLine = false,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = authDraft,
                        onValueChange = { authDraft = it },
                        label = { Text("ABK1 授权码（与 NAS 增强服务通用）", fontSize = 12.sp) },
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
                                .clickable(enabled = !probing) {
                                    MobileQrScanBus.open(
                                        title = "扫码配对音乐源",
                                        hint = "支持扫描 Web 端音乐源配对码或 AniBox 电视二维码",
                                        onCustomRawResult = { raw ->
                                            val (parsedSrv, parsedAuth) = NasServiceStore.parseMusicLinkOrPair(raw)
                                            if (parsedSrv.isNotBlank()) {
                                                linkDraft = "$parsedSrv/api/v1/music-online"
                                                if (parsedAuth.isNotBlank()) authDraft = parsedAuth
                                                statusError = false
                                                statusText = "已扫码识别音乐源链接与授权码，请点击「保存」或「测试并激活」"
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
                                .clickable(enabled = !probing) {
                                    val (srv, parsedAuth) = NasServiceStore.parseMusicLinkOrPair(linkDraft)
                                    val finalAuth = parsedAuth.ifBlank { authDraft.trim() }
                                    val next = config.copy(
                                        enabled = true,
                                        useMusicOnline = true,
                                        serverUrl = srv.ifBlank { config.serverUrl },
                                        authCode = finalAuth,
                                    )
                                    persist(next)
                                    linkDraft = next.effectiveMusicOnlineEndpoint()
                                    authDraft = finalAuth
                                    statusError = false
                                    statusText = "配置已保存"
                                    probeNow()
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
                                .clickable(enabled = !probing) {
                                    probing = true
                                    statusText = null
                                    scope.launch {
                                        val (srv, parsedAuth) = NasServiceStore.parseMusicLinkOrPair(linkDraft)
                                        val finalAuth = parsedAuth.ifBlank { authDraft.trim() }
                                        val draftCfg = config.copy(
                                            enabled = true,
                                            useMusicOnline = true,
                                            serverUrl = srv.ifBlank { config.serverUrl },
                                            authCode = finalAuth,
                                        )
                                        val res = store.activateAndProbe(draftCfg, BuildConfig.VERSION_NAME)
                                        res.onSuccess { r ->
                                            val synced = draftCfg.copy(instanceId = r.instanceId)
                                            persist(synced)
                                            linkDraft = synced.effectiveMusicOnlineEndpoint()
                                            authDraft = finalAuth
                                            val st = onlineClient.probeStatus()
                                            onlineStatus = st
                                            statusError = !st.ready
                                            statusText = if (st.ready) {
                                                "接入成功（服务端 v${r.serverVersion.ifBlank { "2.0" }} / ${st.message}）"
                                            } else {
                                                st.message
                                            }
                                        }.onFailure { e ->
                                            statusError = true
                                            statusText = e.message ?: "连接失败"
                                        }
                                        probing = false
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (probing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                            } else {
                                Text("保存并测试连通", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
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

        // 3. 音乐源全链路搜歌诊断
        Column {
            SettingsSectionTitle("全链路联通测试")
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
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
                            text = if (debugging) "正在测试聚合搜歌..." else "实测音乐源状态与聚合搜歌",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                        )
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
                                    text = if (rep.ok) "PASS ${rep.title}" else "FAIL ${rep.title}",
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
                                        copyText("音乐源诊断日志", rep.toPrettyJson())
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
                                        fontSize = 12.sp,
                                        color = palette.text0,
                                    )
                                    if (st.detail.isNotBlank()) {
                                        Text(
                                            text = st.detail,
                                            fontSize = 11.sp,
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
private fun MusicStatMiniCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(palette.bg2.copy(alpha = 0.7f))
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = palette.text1,
            maxLines = 1,
        )
        Text(
            text = value,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.text0,
            maxLines = 1,
        )
    }
}
