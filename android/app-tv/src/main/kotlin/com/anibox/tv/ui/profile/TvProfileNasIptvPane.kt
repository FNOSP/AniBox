package com.anibox.tv.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnLibrary
import com.anibox.core.network.TvPairPurpose
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvDuanjuAccessState
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvQrCodeImage
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalFocusChain
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvProfileNasIptvPane(
    libraries: List<FnLibrary>,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val nasPrefs by container.prefStore.nasIptvPrefs.collectAsState()
    val danmakuPrefs by container.prefStore.danmakuPrefs.collectAsState()
    val onlineState by container.onlineSourceStore.state.collectAsState()
    val iptvState by container.iptvRepository.state.collectAsState()
    val duanjuStatus by container.duanjuRepository.status.collectAsState()
    val pairState by container.lanPushServer.sessionState.collectAsState()

    val sessionOwner = remember { Any() }
    LaunchedEffect(sessionOwner) {
        // 防抖 450ms：遥控器在侧栏快速向下路过本页去往「问题诊断」时不抢发云端建码请求
        delay(450L)
        container.lanPushServer.createSession(TvPairPurpose.CONFIG, owner = sessionOwner)
    }
    DisposableEffect(sessionOwner) {
        onDispose {
            container.lanPushServer.clearSession(owner = sessionOwner)
        }
    }

    val libRows = remember(libraries) { libraries.chunked(3) }
    val focusRows = buildList {
        add("iptv_ops" to 2)
        libRows.forEachIndexed { idx, row ->
            add("lib_row_$idx" to row.size)
        }
    }
    val focusChain = rememberTvVerticalFocusChain(focusRows)

    Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
        ProfileSectionCard(title = "AniBox 手机扫码同步直播 / 短剧 / 在线源 / NAS") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvQrCodeImage(
                    content = pairState?.qrContent.orEmpty(),
                    modifier = Modifier.size(164.dp),
                    padding = 8.dp,
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                    InfoLine("AniBox NAS", nasPrefs.nasBaseUrl.ifBlank { "未配对" })
                    InfoLine("自定义 M3U", nasPrefs.customM3uUrl.ifBlank { "未配置" })
                    InfoLine("自建弹幕", danmakuPrefs.customApiUrl.ifBlank { "未配置" })
                    InfoLine(
                        "在线源",
                        if (onlineState.panelEnabled) {
                            "已开启（启用 ${onlineState.enabledCount} / ${onlineState.vodSources.size} 个）"
                        } else {
                            "已关闭（共 ${onlineState.vodSources.size} 个）"
                        },
                    )
                    InfoLine(
                        "已同步频道",
                        when {
                            iptvState.loading -> "同步中"
                            else -> "${iptvState.channels.size} 个"
                        },
                    )
                    InfoLine(
                        "短剧服务端",
                        when (duanjuStatus?.state) {
                            TvDuanjuAccessState.READY -> {
                                val v = duanjuStatus?.version.orEmpty()
                                if (v.isNotBlank()) "已连接（v$v）" else "已连接"
                            }
                            TvDuanjuAccessState.INITIALIZING -> "启动中"
                            TvDuanjuAccessState.DISABLED -> "Web 端未开启"
                            TvDuanjuAccessState.ERROR -> "连接异常"
                            else -> if (nasPrefs.nasBaseUrl.isNotBlank() && nasPrefs.nasAuthCode.isNotBlank()) "已配置，进入短剧页自动连接" else "未同步"
                        },
                    )
                    if (!iptvState.error.isNullOrBlank()) {
                        Text(
                            text = iptvState.error.orEmpty(),
                            color = palette.danger,
                            fontSize = 14.sp,
                        )
                    } else {
                        Text(
                            text = "打开 AniBox 手机端「我的」扫一扫同步配置",
                            color = palette.textSecondary,
                            fontSize = 14.sp,
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvActionPill(
                    onClick = {
                        scope.launch {
                            TvToastBus.show("正在同步直播频道")
                            container.iptvRepository.sync(nasPrefs, force = true)
                                .onSuccess { count ->
                                    TvToastBus.show(if (count > 0) "已同步 $count 个直播频道" else "未拉取到可用频道")
                                }
                                .onFailure { err ->
                                    TvToastBus.show(err.message.orEmpty().ifBlank { "同步失败" })
                                }
                        }
                    },
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("iptv_ops", 0),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(18.dp))
                    Text("立即同步直播源", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }
                TvActionPill(
                    onClick = {
                        val wait = container.lanPushServer.createSession(
                            TvPairPurpose.CONFIG,
                            manual = true,
                            owner = sessionOwner,
                        )
                        if (wait > 0) {
                            TvToastBus.show("刷新太频繁，请 $wait 秒后再试")
                        } else {
                            TvToastBus.show("已刷新动态配对码")
                        }
                    },
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("iptv_ops", 1),
                ) { _, fg ->
                    Text("刷新二维码", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (libRows.isNotEmpty()) {
            ProfileSectionCard(title = "首页显示的媒体库") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    libRows.forEachIndexed { rowIdx, rowLibs ->
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            rowLibs.forEachIndexed { colIdx, lib ->
                                val visible = lib.guid !in nasPrefs.hiddenLibraryGuids
                                TvActionPill(
                                    onClick = { container.prefStore.toggleHiddenLibrary(lib.guid) },
                                    selected = visible,
                                    horizontalPadding = 18.dp,
                                    verticalPadding = 10.dp,
                                    modifier = focusChain.itemModifier("lib_row_$rowIdx", colIdx),
                                ) { _, fg ->
                                    Text(
                                        text = if (visible) "${lib.name} 显示" else "${lib.name} 隐藏",
                                        color = fg,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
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
