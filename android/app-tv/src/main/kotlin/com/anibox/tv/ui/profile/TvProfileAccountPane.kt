package com.anibox.tv.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnRouteMode
import com.anibox.core.model.FnSession
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalFocusChain
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvProfileAccountPane(
    session: FnSession?,
    onOpenLogin: () -> Unit,
    onUpdateSession: (FnSession) -> Unit,
    onSignOut: () -> Unit,
    onPlayWatchRecord: (guid: String, title: String) -> Unit,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val history by container.prefStore.watchHistory.collectAsState()
    val visibleHistory = history.take(6)

    val modes = listOf(
        FnRouteMode.AUTO to "自动优选",
        FnRouteMode.LAN to "优先内网",
        FnRouteMode.WAN to "优先外网",
    )

    val focusRows = buildList {
        if (session == null) {
            add("guest_login" to 1)
        } else {
            add("route" to modes.size)
            add("account_actions" to 2)
        }
        visibleHistory.forEachIndexed { idx, _ ->
            add("history_$idx" to 1)
        }
        if (visibleHistory.isNotEmpty()) {
            add("clear_history" to 1)
        }
    }
    val focusChain = rememberTvVerticalFocusChain(focusRows)

    Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
        ProfileSectionCard(title = "飞牛影视连接") {
            if (session == null) {
                Text("尚未连接飞牛服务器", color = palette.textSecondary, fontSize = 16.sp)
                TvActionPill(
                    onClick = onOpenLogin,
                    primary = true,
                    modifier = focusChain.itemModifier("guest_login", 0),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Login, null, tint = fg, modifier = Modifier.size(21.dp))
                    Text("扫码或直连登录", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                InfoLine("当前账号", session.username.ifBlank { "已登录用户" })
                InfoLine("活跃地址", session.server)
                if (session.lanServer.isNotBlank()) InfoLine("内网地址", session.lanServer)
                if (session.wanServer.isNotBlank()) InfoLine("外网地址", session.wanServer)

                Text("访问线路策略", color = palette.textSecondary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val curMode = FnRouteMode.fromWire(session.routeMode)
                    modes.forEachIndexed { idx, (mode, label) ->
                        TvActionPill(
                            onClick = {
                                val next = container.sessionStore.saveRoutes(session, session.lanServer, session.wanServer, mode)
                                onUpdateSession(next)
                                TvToastBus.show("线路策略已切至：$label")
                            },
                            selected = curMode == mode,
                            horizontalPadding = 18.dp,
                            verticalPadding = 10.dp,
                            modifier = focusChain.itemModifier("route", idx),
                        ) { _, fg ->
                            Text(label, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TvActionPill(
                        onClick = onOpenLogin,
                        horizontalPadding = 20.dp,
                        verticalPadding = 11.dp,
                        modifier = focusChain.itemModifier("account_actions", 0),
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Login, null, tint = fg, modifier = Modifier.size(20.dp))
                        Text("切换服务器", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                    TvActionPill(
                        onClick = onSignOut,
                        horizontalPadding = 20.dp,
                        verticalPadding = 11.dp,
                        modifier = focusChain.itemModifier("account_actions", 1),
                    ) { focused, _ ->
                        val dangerTint = if (focused) Color(0xFFD93830) else palette.danger
                        TvAnimatedIcon(Icons.Rounded.Logout, null, tint = dangerTint, modifier = Modifier.size(20.dp))
                        Text(
                            "退出登录",
                            color = dangerTint,
                            fontSize = 16.sp,
                            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }
        }

        if (visibleHistory.isNotEmpty()) {
            ProfileSectionCard(title = "最近观看") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    visibleHistory.forEachIndexed { idx, rec ->
                        TvFocusCard(
                            onClick = { onPlayWatchRecord(rec.guid, rec.title) },
                            shape = RoundedCornerShape(14.dp),
                            focusedScale = 1.02f,
                            unfocusedBg = palette.surface1,
                            focusedBg = palette.surface2,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(focusChain.itemModifier("history_$idx", 0)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    TvAnimatedIcon(Icons.Rounded.PlayArrow, null, tint = palette.accent, modifier = Modifier.size(21.dp))
                                    Text(
                                        text = rec.title,
                                        color = palette.textPrimary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (rec.subtitle.isNotBlank()) {
                                    Text(rec.subtitle, color = palette.textMuted, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                    TvActionPill(
                        onClick = {
                            container.prefStore.clearWatchHistory()
                            TvToastBus.show("已清空本地观看记录")
                        },
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                        modifier = focusChain.itemModifier("clear_history", 0),
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.DeleteOutline, null, tint = fg, modifier = Modifier.size(19.dp))
                        Text("清空本地记录", color = fg, fontSize = 16.sp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ProfileSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val palette = TvThemeTokens.palette
    val shape = RoundedCornerShape(TvMetrics.RadiusLg)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .tvFrostedGlass(shape = shape, level = TvGlassLevel.PANEL)
            .padding(26.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
        )
        content()
    }
}

@Composable
internal fun InfoLine(label: String, value: String) {
    val palette = TvThemeTokens.palette
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = palette.textSecondary, fontSize = 16.sp)
        Text(
            text = value,
            color = palette.textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
