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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.BgmAccountState
import com.anibox.core.model.BgmCollectStats
import com.anibox.core.model.FnSession
import com.anibox.core.model.TraktSyncProgress
import com.anibox.core.model.TraktUserStats
import com.anibox.core.network.BgmAccountClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.TraktClient
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.LiquidConfirmDialog
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.library.BgmSessionPrefs
import com.anibox.mobile.ui.library.BgmSettingsDialog
import com.anibox.mobile.ui.library.TraktConnectDialog
import com.anibox.mobile.ui.library.TraktHistoryDialog
import com.anibox.mobile.ui.library.TraktSessionPrefs
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

/**
 * 个人页「平台连接与数据同步」分组卡片（1:1 对齐桌面端 PlatformConnectCard.tsx）：
 * - Trakt：设备码连接 / 统计展示 / 扫描飞牛媒体库实时进度同步 / 观看历史弹窗 / 退出
 * - Bangumi：Access Token 登录 / 在看·想看·看过统计 / 一键同步追番收藏 / 冲突策略设置 / 退出
 */
@Composable
fun ProfilePlatformCard(
    session: FnSession?,
    repository: FnMediaRepository?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    val traktClient = remember(context) {
        TraktClient(
            tmdbSecret = BuildConfig.FNTV_TMDB_SECRET,
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            sessionStore = TraktSessionPrefs(context),
            cacheDir = context.cacheDir,
        )
    }
    val bgmClient = remember(context) {
        BgmAccountClient(
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            sessionStore = BgmSessionPrefs(context),
            cacheDir = context.cacheDir,
        )
    }

    var traktStatus by remember { mutableStateOf(traktClient.getStatus()) }
    var traktStats by remember { mutableStateOf<TraktUserStats?>(null) }
    var traktSyncBusy by remember { mutableStateOf(false) }
    var traktProgress by remember { mutableStateOf<TraktSyncProgress?>(null) }

    var bgmAcct by remember { mutableStateOf(bgmClient.getAccountState()) }
    var bgmStats by remember { mutableStateOf(bgmClient.getCachedStats()) }
    var bgmSyncBusy by remember { mutableStateOf(false) }
    var bgmNote by remember { mutableStateOf("") }
    var bgmErr by remember { mutableStateOf("") }

    var traktConnectOpen by remember { mutableStateOf(false) }
    var traktHistoryOpen by remember { mutableStateOf(false) }
    var bgmSettingsOpen by remember { mutableStateOf(false) }
    var confirmTraktLogout by remember { mutableStateOf(false) }
    var confirmBgmLogout by remember { mutableStateOf(false) }

    LaunchedEffect(traktStatus.connected) {
        traktStats = if (traktStatus.connected) traktClient.fetchUserStats() else null
    }

    LaunchedEffect(bgmAcct.bound) {
        if (bgmAcct.bound) {
            bgmAcct = bgmClient.verifyStatus()
            if (bgmStats.total == 0) {
                bgmClient.syncCollections().onSuccess { (_, stats) -> bgmStats = stats }
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        ProfileSectionHeader("平台连接与同步")
        ProfileSectionCard {
            // ── Trakt 区块 ──────────────────────────────────────────
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (traktStatus.connected) Color(0xFF30A46C) else palette.text3),
                            )
                            Text("Trakt", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = palette.text0)
                            Text(
                                text = if (traktStatus.connected) traktStatus.username.ifBlank { "已授权" } else "未连接",
                                fontSize = 12.sp,
                                color = palette.text2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (traktStatus.connected && traktStats != null) {
                            val s = traktStats!!
                            Text(
                                text = "播放 ${s.totalPlays} 次 / 剧集 ${s.watchedShows} / 电影 ${s.watchedMovies}",
                                fontSize = 11.5.sp,
                                color = palette.text2,
                            )
                        }
                    }

                    if (!traktStatus.connected) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.primary)
                                .clickable { traktConnectOpen = true }
                                .padding(horizontal = 13.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Rounded.Link, null, tint = palette.primaryOn, modifier = Modifier.size(14.dp))
                            Text("连接", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PlatformGhostPill(
                                icon = Icons.Rounded.Refresh,
                                label = if (traktSyncBusy) "同步中" else "同步",
                                enabled = !traktSyncBusy,
                            ) {
                                if (session == null || repository == null) {
                                    traktProgress = TraktSyncProgress("error", "请先连接飞牛影视媒体库", 0)
                                    return@PlatformGhostPill
                                }
                                scope.launch {
                                    traktSyncBusy = true
                                    traktProgress = TraktSyncProgress("scanning", "准备扫描飞牛媒体库…", 2)
                                    val libItems = runCatching {
                                        repository.fetchAllLibraryItems(session, force = false)
                                    }.getOrDefault(emptyList())
                                    traktClient.syncLibraryHistory(libItems) { prog ->
                                        traktProgress = prog
                                    }
                                    traktStats = traktClient.fetchUserStats()
                                    traktSyncBusy = false
                                }
                            }
                            PlatformGhostPill(
                                icon = Icons.Rounded.History,
                                label = "历史",
                            ) { traktHistoryOpen = true }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                    .clickable {
                                        confirmTraktLogout = true
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = "退出 Trakt", tint = palette.text1, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }

                // Trakt 实时同步进度条
                traktProgress?.let { prog ->
                    if (prog.stage == "error") {
                        Text(prog.message, fontSize = 11.5.sp, color = palette.danger)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            LinearProgressIndicator(
                                progress = { (prog.percent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                                color = if (prog.stage == "done") Color(0xFF30A46C) else palette.primary,
                                trackColor = palette.border,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(prog.message, fontSize = 11.sp, color = palette.text2, modifier = Modifier.weight(1f))
                                Text("${prog.percent}%", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = palette.text1)
                            }
                        }
                    }
                }
            }

            ProfileSectionDivider()

            // ── Bangumi 区块 ─────────────────────────────────────────
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            !bgmAcct.bound -> palette.text3
                                            !bgmAcct.verified -> Color(0xFFE5A000)
                                            else -> Color(0xFF30A46C)
                                        }
                                    ),
                            )
                            Text("Bangumi", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = palette.text0)
                            Text(
                                text = if (bgmAcct.bound) bgmAcct.nickname.ifBlank { bgmAcct.username.ifBlank { "已连接" } } else "未连接",
                                fontSize = 12.sp,
                                color = palette.text2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (bgmAcct.bound) {
                            Text(
                                text = if (!bgmAcct.verified) {
                                    "授权校验异常，请点设置检查令牌"
                                } else {
                                    "在看 ${bgmStats.doing} / 想看 ${bgmStats.wish} / 看过 ${bgmStats.collect}（共 ${bgmStats.total} 部）"
                                },
                                fontSize = 11.5.sp,
                                color = if (!bgmAcct.verified) Color(0xFFE5A000) else palette.text2,
                            )
                        }
                    }

                    if (!bgmAcct.bound) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.primary)
                                .clickable { bgmSettingsOpen = true }
                                .padding(horizontal = 13.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Rounded.Link, null, tint = palette.primaryOn, modifier = Modifier.size(14.dp))
                            Text("连接", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PlatformGhostPill(
                                icon = Icons.Rounded.Refresh,
                                label = if (bgmSyncBusy) "同步中" else "同步",
                                enabled = !bgmSyncBusy,
                            ) {
                                scope.launch {
                                    bgmSyncBusy = true
                                    bgmErr = ""
                                    bgmNote = ""
                                    bgmClient.syncCollections()
                                        .onSuccess { (res, stats) ->
                                            bgmStats = stats
                                            bgmNote = res.message
                                        }
                                        .onFailure { e ->
                                            bgmErr = e.message ?: "同步 Bangumi 失败"
                                        }
                                    bgmSyncBusy = false
                                }
                            }
                            PlatformGhostPill(
                                icon = Icons.Rounded.Settings,
                                label = "设置",
                            ) { bgmSettingsOpen = true }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                    .clickable {
                                        confirmBgmLogout = true
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = "退出 Bangumi", tint = palette.text1, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }

                if (bgmErr.isNotBlank()) {
                    Text(bgmErr, fontSize = 11.5.sp, color = palette.danger)
                } else if (bgmNote.isNotBlank()) {
                    Text(bgmNote, fontSize = 11.5.sp, color = Color(0xFF30A46C))
                }
            }
        }
    }

    if (traktConnectOpen) {
        TraktConnectDialog(
            traktClient = traktClient,
            status = traktStatus,
            onConnected = { next ->
                traktStatus = next
            },
            onStatusChanged = { next -> traktStatus = next },
            onDismiss = { traktConnectOpen = false },
        )
    }

    if (traktHistoryOpen) {
        TraktHistoryDialog(
            traktClient = traktClient,
            onDismiss = { traktHistoryOpen = false },
        )
    }

    if (bgmSettingsOpen) {
        BgmSettingsDialog(
            bgmClient = bgmClient,
            acct = bgmAcct,
            stats = bgmStats,
            onAccountChanged = { nextAcct, nextStats ->
                bgmAcct = nextAcct
                bgmStats = nextStats
            },
            onDismiss = { bgmSettingsOpen = false },
        )
    }

    if (confirmTraktLogout) {
        LiquidConfirmDialog(
            title = "退出 Trakt",
            message = "退出后将断开当前 Trakt 授权，确定要退出吗？",
            confirmText = "退出",
            cancelText = "取消",
            destructive = true,
            onConfirm = {
                confirmTraktLogout = false
                scope.launch {
                    traktStatus = traktClient.disconnect()
                    traktStats = null
                    traktProgress = null
                }
            },
            onDismiss = { confirmTraktLogout = false },
        )
    }

    if (confirmBgmLogout) {
        LiquidConfirmDialog(
            title = "退出 Bangumi",
            message = "退出后将解绑当前 Bangumi 令牌，确定要退出吗？",
            confirmText = "退出",
            cancelText = "取消",
            destructive = true,
            onConfirm = {
                confirmBgmLogout = false
                bgmAcct = bgmClient.unbind()
                bgmStats = BgmCollectStats()
                bgmNote = ""
                bgmErr = ""
            },
            onDismiss = { confirmBgmLogout = false },
        )
    }
}

@Composable
private fun PlatformGhostPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(icon, null, tint = palette.text0, modifier = Modifier.size(13.dp))
        Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = palette.text0)
    }
}
