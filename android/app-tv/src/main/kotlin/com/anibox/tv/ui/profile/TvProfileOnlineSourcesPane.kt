package com.anibox.tv.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.network.TvPairPurpose
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvQrCodeImage
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalFocusChain
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class TvSourceProbeState(
    val ok: Boolean = false,
    val count: Int = 0,
    val error: String = "",
)

/**
 * TV 端「我的 → 在线源」大屏管理面板：
 * - 左侧二维码直连手机端「扫一扫」，一键跨网加密同步手机端自定义与启用的在线源清单；
 * - 支持直接开关在线源总开关、一键并发测速、全部启用/关闭、恢复内置预置源，以及遥控器逐条切换启用状态。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvProfileOnlineSourcesPane() {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val onlineState by container.onlineSourceStore.state.collectAsState()
    val pairState by container.lanPushServer.sessionState.collectAsState()

    var testing by remember { mutableStateOf(false) }
    var probeResults by remember { mutableStateOf<Map<String, TvSourceProbeState>>(emptyMap()) }

    val sessionOwner = remember { Any() }
    LaunchedEffect(sessionOwner) {
        // 防抖 450ms：遥控器快速切栏路过时不占用云端建码冷却额度
        kotlinx.coroutines.delay(450L)
        container.lanPushServer.createSession(TvPairPurpose.CONFIG, owner = sessionOwner)
    }
    DisposableEffect(sessionOwner) {
        onDispose {
            container.lanPushServer.clearSession(owner = sessionOwner)
        }
    }

    val syncedAtText = remember(onlineState.syncedFromMobileAt, onlineState.syncedFromDevice) {
        if (onlineState.syncedFromMobileAt <= 0L) {
            "内置预置源（可用手机扫码同步自定义源）"
        } else {
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            val dev = onlineState.syncedFromDevice.ifBlank { "AniBox 手机端" }
            "已由 $dev 同步于 ${fmt.format(Date(onlineState.syncedFromMobileAt))}"
        }
    }

    val focusRows = buildList {
        add("ops_primary" to 3)
        add("ops_secondary" to 2)
        onlineState.vodSources.forEachIndexed { idx, _ ->
            add("source_$idx" to 1)
        }
    }
    val focusChain = rememberTvVerticalFocusChain(focusRows)

    Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
        ProfileSectionCard(title = "手机扫码同步在线源") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvQrCodeImage(
                    content = pairState?.qrContent.orEmpty(),
                    modifier = Modifier.size(164.dp),
                    padding = 8.dp,
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    InfoLine(
                        "在线源状态",
                        if (onlineState.panelEnabled) "已开启（仅对未入库影片生效）" else "已关闭",
                    )
                    InfoLine(
                        "已启用点播源",
                        "${onlineState.enabledCount} / ${onlineState.vodSources.size} 个",
                    )
                    InfoLine("来源记录", syncedAtText)
                    if (onlineState.lastConfigUrl.isNotBlank()) {
                        InfoLine("最近导入配置", onlineState.lastConfigUrl)
                    }
                    Text(
                        text = "打开 AniBox 手机端「我的」扫一扫，即可把手机已开启和自定义的在线源完整同步到电视",
                        color = palette.textSecondary,
                        fontSize = 14.sp,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvActionPill(
                    onClick = {
                        val next = !onlineState.panelEnabled
                        container.onlineSourceStore.setPanelEnabled(next)
                        TvToastBus.show(if (next) "已开启在线源" else "已关闭在线源")
                    },
                    primary = !onlineState.panelEnabled,
                    selected = onlineState.panelEnabled,
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("ops_primary", 0),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Public, null, tint = fg, modifier = Modifier.size(18.dp))
                    Text(
                        text = if (onlineState.panelEnabled) "在线源：已开启" else "开启在线源",
                        color = fg,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                TvActionPill(
                    onClick = {
                        if (testing) return@TvActionPill
                        val targets = onlineState.vodSources.filter { it.enabled }
                        if (targets.isEmpty()) {
                            TvToastBus.show("请先至少启用 1 个在线源")
                            return@TvActionPill
                        }
                        testing = true
                        probeResults = emptyMap()
                        scope.launch {
                            val acc = LinkedHashMap<String, TvSourceProbeState>()
                            try {
                                container.tvboxEngine.searchStream(targets, "斗罗大陆").collect { g ->
                                    val st = if (g.items.isNotEmpty()) {
                                        TvSourceProbeState(ok = true, count = g.items.size)
                                    } else {
                                        TvSourceProbeState(
                                            ok = false,
                                            error = g.error.ifBlank { "无结果" },
                                        )
                                    }
                                    acc[g.source.id] = st
                                    probeResults = acc.toMap()
                                }
                                val okCount = acc.values.count { it.ok }
                                TvToastBus.show("测速完成，$okCount / ${targets.size} 个源可用")
                            } finally {
                                testing = false
                            }
                        }
                    },
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("ops_primary", 1),
                ) { _, fg ->
                    if (testing) {
                        CircularProgressIndicator(color = fg, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    } else {
                        TvAnimatedIcon(Icons.Rounded.FlashOn, null, tint = fg, modifier = Modifier.size(18.dp))
                    }
                    Text(if (testing) "测速中" else "一键测速", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }

                TvActionPill(
                    onClick = {
                        val next = onlineState.enabledCount < onlineState.vodSources.size
                        container.onlineSourceStore.setAllEnabled(next)
                        TvToastBus.show(if (next) "已启用全部在线源" else "已停用全部在线源")
                    },
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("ops_primary", 2),
                ) { _, fg ->
                    Text(
                        text = if (onlineState.enabledCount < onlineState.vodSources.size) "全部启用" else "全部停用",
                        color = fg,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvActionPill(
                    onClick = {
                        val added = container.onlineSourceStore.restoreBuiltins()
                        TvToastBus.show(if (added > 0) "已补齐 $added 个预置在线源" else "预置在线源已完整")
                    },
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("ops_secondary", 0),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(18.dp))
                    Text("恢复预置源", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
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
                    modifier = focusChain.itemModifier("ops_secondary", 1),
                ) { _, fg ->
                    Text("刷新二维码", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        ProfileSectionCard(title = "点播在线源列表（${onlineState.vodSources.size}）") {
            if (onlineState.vodSources.isEmpty()) {
                Text(
                    text = "暂无点播在线源，点击上方「恢复预置源」或用手机扫码同步",
                    color = palette.textSecondary,
                    fontSize = 16.sp,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    onlineState.vodSources.forEachIndexed { idx, src ->
                        val probe = probeResults[src.id]
                        TvFocusCard(
                            onClick = { container.onlineSourceStore.toggleSource(src.id) },
                            shape = RoundedCornerShape(14.dp),
                            focusedScale = 1.018f,
                            unfocusedBg = palette.surface1,
                            focusedBg = palette.surface2,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(focusChain.itemModifier("source_$idx", 0)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    TvAnimatedIcon(
                                        imageVector = if (src.enabled) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                        contentDescription = null,
                                        tint = if (src.enabled) palette.success else palette.textMuted,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Text(
                                        text = src.name,
                                        color = if (src.enabled) palette.textPrimary else palette.textMuted,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color.White.copy(alpha = 0.12f))
                                            .border(0.8.dp, palette.glassBorder, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = src.kind.badge,
                                            color = palette.textSecondary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    if (probe != null) {
                                        Text(
                                            text = if (probe.ok) "可用 ${probe.count} 条" else probe.error,
                                            color = if (probe.ok) palette.success else palette.danger,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                    Text(
                                        text = if (src.enabled) "已启用" else "已停用",
                                        color = if (src.enabled) palette.accent else palette.textMuted,
                                        fontSize = 14.sp,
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
