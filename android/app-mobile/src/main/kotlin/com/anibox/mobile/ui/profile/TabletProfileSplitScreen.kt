package com.anibox.mobile.ui.profile

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.anibox.core.model.FnSession
import com.anibox.mobile.auth.FnConnectionState
import com.anibox.mobile.auth.LocalFnConnectionManager
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

internal enum class TabletProfilePane {
    FN_ACCOUNT,
    TV_LINK,
    HISTORY,
    COMMUNITY_ACCOUNT,
    NAS_SERVICE,
    MUSIC_ONLINE,
    OFFLINE_CACHE,
    TVBOX,
    PLATFORM_SYNC,
    DANMAKU,
    DEVICE_SHELL,
    SETTINGS,
    DIAGNOSTICS,
    FEEDBACK,
    SPONSOR,
    UPDATE,
    PRIVACY,
}

private data class SplitNavItem(
    val pane: TabletProfilePane,
    val title: String,
    val badge: String? = null,
    val icon: ImageVector,
    val iconBg: Color,
    val showAlertDot: Boolean = false,
)

/**
 * iPadOS 系统设置风格双栏「我的」页面：
 * - 顶部干净避让居中悬浮胶囊，不再重复堆砌大标题与拉长搜索框；
 * - 左侧 268dp 精选导航栏（账号卡 + 分组菜单 + Design by 彩奈 落款）；
 * - 右侧 1fr 直接无缝渲染各设置子页，彻底告别单列横向拉扁感。
 */
@Composable
internal fun TabletProfileSplitScreen(
    session: FnSession?,
    isDark: Boolean,
    accountStatus: String,
    historyStatus: String,
    nasStatus: String = "未连接",
    musicOnlineStatus: String = "未连接",
    offlineStatus: String? = null,
    tvboxStatus: String,
    platformStatus: String,
    danmakuStatus: String,
    settingsStatus: String,
    feedbackCount: Int,
    updateStatus: String,
    hasMobileUpdate: Boolean,
    onToggleTheme: () -> Unit,
    onOpenLogin: () -> Unit,
    renderPane: @Composable (TabletProfilePane) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val connectionManager = LocalFnConnectionManager.current
    val connState = connectionManager?.state?.collectAsState()?.value ?: FnConnectionState.Idle
    val pageBg = Color.Transparent
    val cardSurface = if (palette.isDark) Color.White.copy(alpha = 0.085f) else Color.White.copy(alpha = 0.48f)
    val dividerColor = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)
    val effectiveW = (layout.widthDp - if (layout.useNavigationRail) 76 else 0).coerceAtLeast(480)
    val sidebarWidth = when {
        effectiveW >= 1120 -> 304.dp
        effectiveW >= 880 -> 272.dp
        effectiveW >= 720 -> 238.dp
        else -> 212.dp
    }

    var selectedPane by remember(session != null) {
        mutableStateOf(if (session != null) TabletProfilePane.HISTORY else TabletProfilePane.SETTINGS)
    }

    val mediaItems = listOf(
        SplitNavItem(
            pane = TabletProfilePane.TV_LINK,
            title = "扫一扫",
            badge = "TV / NAS",
            icon = Icons.Rounded.QrCodeScanner,
            iconBg = Color(0xFF0A84FF),
        ),
        SplitNavItem(
            pane = TabletProfilePane.HISTORY,
            title = "观影记录",
            badge = historyStatus,
            icon = Icons.Rounded.History,
            iconBg = Color(0xFF0090FF),
        ),
        SplitNavItem(
            pane = TabletProfilePane.COMMUNITY_ACCOUNT,
            title = "社区账号",
            badge = accountStatus,
            icon = Icons.Rounded.PersonOutline,
            iconBg = Color(0xFF3E63DD),
        ),
        SplitNavItem(
            pane = TabletProfilePane.NAS_SERVICE,
            title = "NAS 服务",
            badge = nasStatus,
            icon = Icons.Rounded.Dns,
            iconBg = Color(0xFF0A84FF),
        ),
        SplitNavItem(
            pane = TabletProfilePane.MUSIC_ONLINE,
            title = "音乐源引擎",
            badge = musicOnlineStatus,
            icon = Icons.Rounded.LibraryMusic,
            iconBg = Color(0xFFE93D82),
        ),
        SplitNavItem(
            pane = TabletProfilePane.OFFLINE_CACHE,
            title = "离线缓存",
            badge = offlineStatus,
            icon = Icons.Rounded.Downloading,
            iconBg = Color(0xFF00A2C7),
        ),
        SplitNavItem(
            pane = TabletProfilePane.TVBOX,
            title = "在线源",
            badge = tvboxStatus,
            icon = Icons.Rounded.Public,
            iconBg = Color(0xFF0090FF),
        ),
        SplitNavItem(
            pane = TabletProfilePane.DANMAKU,
            title = "弹幕与源",
            badge = danmakuStatus,
            icon = Icons.Rounded.ChatBubbleOutline,
            iconBg = Color(0xFFF76B15),
        ),
        SplitNavItem(
            pane = TabletProfilePane.DEVICE_SHELL,
            title = "设备与交互",
            icon = Icons.Rounded.Smartphone,
            iconBg = Color(0xFF30D158),
        ),
        SplitNavItem(
            pane = TabletProfilePane.SETTINGS,
            title = "应用设置",
            badge = settingsStatus,
            icon = Icons.Rounded.Settings,
            iconBg = Color(0xFF6E56CF),
        ),
    )

    val supportItems = listOf(
        SplitNavItem(
            pane = TabletProfilePane.DIAGNOSTICS,
            title = "问题诊断",
            icon = Icons.Rounded.BugReport,
            iconBg = Color(0xFFE06388),
        ),
        SplitNavItem(
            pane = TabletProfilePane.FEEDBACK,
            title = "问题反馈",
            badge = if (feedbackCount > 0) "$feedbackCount 条" else null,
            icon = Icons.Rounded.Feedback,
            iconBg = Color(0xFF12A594),
        ),
        SplitNavItem(
            pane = TabletProfilePane.SPONSOR,
            title = "赞赏支持",
            icon = Icons.Rounded.Favorite,
            iconBg = Color(0xFFE93D82),
        ),
        SplitNavItem(
            pane = TabletProfilePane.UPDATE,
            title = "检查更新",
            badge = updateStatus,
            icon = Icons.Rounded.SystemUpdate,
            iconBg = Color(0xFF0090FF),
            showAlertDot = hasMobileUpdate,
        ),
        SplitNavItem(
            pane = TabletProfilePane.PRIVACY,
            title = "隐私说明",
            icon = Icons.Rounded.VerifiedUser,
            iconBg = Color(0xFF687076),
        ),
    )

    // 统一整页通透底色 + 对称外边距（按导航栏位置动态调整顶部避让，使用左侧边栏时不再空出 62dp）
    val topPad = if (layout.useTabletTopCapsule) 62.dp else 12.dp
    val sideEdgePad = if (layout.useNavigationRail) 16.dp else 24.dp
    Row(
        modifier = modifier
            .fillMaxSize()
            .background(pageBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(start = sideEdgePad, end = sideEdgePad, top = topPad, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(if (effectiveW < 760) 14.dp else 20.dp),
    ) {
        // 左侧对称卡片导航栏（随平板宽度按黄金比例收放，无割裂劈色背景）
        LazyColumn(
            modifier = Modifier
                .width(sidebarWidth)
                .fillMaxHeight(),
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 顶部显眼品牌署名 + GitHub & 官网快捷入口（首屏无需滚动即可一眼看见）
            item(key = "brand_signature_top") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(cardSurface)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = Color(0xFFE59400),
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "Design by 彩奈",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFF2F4F8))
                                .clickable {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/FNOSP/AniBox")))
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = "GitHub",
                                tint = Color(0xFFE59400),
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "GitHub",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                                maxLines = 1,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFF2F4F8))
                                .clickable {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://690075.xyz")))
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Language,
                                contentDescription = "官网",
                                tint = Color(0xFF3E63DD),
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "690075.xyz",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            // 飞牛账号卡
            item(key = "fn_account_card") {
                val selected = selectedPane == TabletProfilePane.FN_ACCOUNT
                val cardBg = when {
                    selected && palette.isDark -> Color.White.copy(alpha = 0.14f)
                    selected -> Color.White
                    palette.isDark -> Color.White.copy(alpha = 0.05f)
                    else -> Color.White.copy(alpha = 0.72f)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(cardBg)
                        .clickable {
                            if (session != null) {
                                selectedPane = TabletProfilePane.FN_ACCOUNT
                            } else {
                                onOpenLogin()
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF151820).copy(alpha = 0.08f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = session?.username?.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = session?.username?.ifBlank { "飞牛影音" } ?: "连接飞牛服务器",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (session != null) {
                                val dotColor = when (connState) {
                                    is FnConnectionState.Connected -> Color(0xFF30A46C)
                                    is FnConnectionState.Checking -> Color(0xFF3E63DD)
                                    is FnConnectionState.Unreachable -> Color(0xFFE59500)
                                    is FnConnectionState.AuthExpired -> palette.danger
                                    FnConnectionState.Idle -> palette.text2
                                }
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                                )
                            }
                        }
                        val routeSubtitle = when {
                            session == null -> "点击登录 NAS"
                            connState is FnConnectionState.Connected && connState.routeLabel.isNotBlank() ->
                                "${connState.routeLabel}  ${session.server.removePrefix("http://").removePrefix("https://")}"
                            connState is FnConnectionState.Unreachable -> "当前线路无法连接  点击切换"
                            connState is FnConnectionState.AuthExpired -> "登录已过期  点击重新登录"
                            connState is FnConnectionState.Checking -> "检测连接中…"
                            else -> session.server.removePrefix("http://").removePrefix("https://")
                        }
                        Text(
                            text = routeSubtitle,
                            fontSize = 11.5.sp,
                            color = palette.text2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // 媒体与偏好分组卡片
            item(key = "media_group_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(cardSurface)
                        .padding(vertical = 6.dp, horizontal = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    mediaItems.forEach { item ->
                        SplitSidebarRow(
                            item = item,
                            selected = selectedPane == item.pane,
                            onClick = {
                                if (item.pane == TabletProfilePane.HISTORY && session == null) {
                                    onOpenLogin()
                                } else {
                                    selectedPane = item.pane
                                }
                            },
                        )
                        if (item.pane == TabletProfilePane.HISTORY) {
                            SplitSidebarActionRow(
                                title = "外观主题",
                                trailing = if (isDark) "深色" else "浅色",
                                icon = if (isDark) Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
                                iconBg = Color(0xFF00A2C7),
                                onClick = onToggleTheme,
                            )
                        }
                    }
                }
            }

            // 支持与关于分组卡片
            item(key = "support_group_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(cardSurface)
                        .padding(vertical = 6.dp, horizontal = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    supportItems.forEach { item ->
                        SplitSidebarRow(
                            item = item,
                            selected = selectedPane == item.pane,
                            onClick = { selectedPane = item.pane },
                        )
                    }
                }
            }
        }

        // 右侧主详情面板（与左栏顶部精确齐平、对称圆角呼吸感，内嵌完整设置子页）
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            CompositionLocalProvider(LocalEmbeddedInSplitPane provides true) {
                AnimatedContent(
                    targetState = selectedPane,
                    transitionSpec = {
                        (fadeIn(tween(240)) +
                            slideInVertically(
                                animationSpec = spring(dampingRatio = 0.86f, stiffness = 400f),
                                initialOffsetY = { it / 16 },
                            ) +
                            scaleIn(tween(240), initialScale = 0.985f)) togetherWith
                            (fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.99f))
                    },
                    label = "tabletProfilePane",
                ) { pane ->
                    renderPane(pane)
                }
            }
        }
    }
}

@Composable
private fun SplitSidebarRow(
    item: SplitNavItem,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val rowBg by animateColorAsState(
        targetValue = when {
            selected && palette.isDark -> Color.White.copy(alpha = 0.13f)
            selected -> Color(0xFF151820).copy(alpha = 0.07f)
            else -> Color.Transparent
        },
        animationSpec = tween(180),
        label = "splitSidebarRowBg_${item.pane.name}",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(rowBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(item.iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = item.title,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = item.title,
            fontSize = 13.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = palette.text0,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (item.showAlertDot) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFE5484D)),
            )
        }
        if (!item.badge.isNullOrBlank()) {
            Text(
                text = item.badge,
                fontSize = 11.5.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 78.dp),
            )
        }
    }
}

@Composable
private fun SplitSidebarActionRow(
    title: String,
    trailing: String,
    icon: ImageVector,
    iconBg: Color,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = title,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text0,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = trailing,
            fontSize = 11.5.sp,
            color = palette.text2,
            maxLines = 1,
        )
    }
}
