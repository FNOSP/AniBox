package com.anibox.tv.ui.profile

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anibox.core.model.FnLibrary
import com.anibox.core.model.FnSession
import com.anibox.core.model.PlaybackRequest
import com.anibox.tv.diagnostics.TvCrashHistoryStore
import com.anibox.tv.ui.components.LocalTvLitePerformance
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvClickable
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvMotion
import com.anibox.tv.ui.theme.TvThemeTokens
import com.anibox.tv.ui.theme.rememberReducedMotion

enum class TvProfileSection(
    val label: String,
    val icon: ImageVector,
) {
    ACCOUNT("账号与连接", Icons.Rounded.AccountCircle),
    PLAYBACK("播放与画质", Icons.Rounded.Tune),
    DANMAKU("弹幕体验", Icons.Rounded.ChatBubbleOutline),
    ONLINE_SOURCES("在线源", Icons.Rounded.Public),
    NAS_IPTV("直播与媒体库", Icons.Rounded.LiveTv),
    DIAGNOSTICS("问题诊断", Icons.Rounded.BugReport),
    ABOUT("系统与更新", Icons.Rounded.Info),
}

/**
 * Apple TV 浅灰半透玻璃双栏「我的与设置」中心：
 * - 左侧标签栏遥控器上下移焦即刻直接切换右侧面板（无需再按确定键）；
 * - 从右侧设置面板按左键返回时精准落焦当前选中标签，绝不误切回其它项；
 * - 按确定键或右键顺滑进入右侧当前面板。
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun TvProfileScreen(
    session: FnSession?,
    libraries: List<FnLibrary>,
    initialSection: TvProfileSection = TvProfileSection.ACCOUNT,
    contentFocusRequester: FocusRequester,
    onOpenLogin: () -> Unit,
    onUpdateSession: (FnSession) -> Unit,
    onSignOut: () -> Unit,
    onPlayWatchRecord: (guid: String, title: String) -> Unit,
    onLaunchDirectTestPlay: (PlaybackRequest) -> Unit = {},
    onStartHomePerfSample: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()
    val focusManager = LocalFocusManager.current
    var activeSection by remember(initialSection) { mutableStateOf(initialSection) }
    val latestActiveSection by rememberUpdatedState(activeSection)
    val sectionRequesters = remember { TvProfileSection.entries.associateWith { FocusRequester() } }
    val unreadErrorCount by TvCrashHistoryStore.unreadCount.collectAsState()

    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = TvMetrics.OverscanHorizontal),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        // 左侧 Apple TV 浅灰半透玻璃设置侧栏（紧凑排布，确保 7 项在 540dp 一屏全显无裁切）
        Column(
            modifier = Modifier
                .width(308.dp)
                .fillMaxHeight()
                .padding(top = TvMetrics.TopBarClearance + 2.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 顶部极简个人名片卡（浅灰半透玻璃）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .tvFrostedGlass(
                        shape = RoundedCornerShape(TvMetrics.RadiusLg),
                        level = TvGlassLevel.PANEL,
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.AccountCircle,
                        contentDescription = null,
                        tint = palette.textPrimary,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                    Text(
                        text = session?.username?.ifBlank { "飞牛用户" } ?: "游客模式",
                        color = palette.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = session?.server?.substringAfter("://") ?: "点击右侧连接飞牛",
                        color = palette.textSecondary,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val entries = TvProfileSection.entries
            Column(
                modifier = Modifier
                    .focusProperties {
                        @Suppress("DEPRECATION")
                        enter = { sectionRequesters[latestActiveSection] ?: FocusRequester.Default }
                    }
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                entries.forEachIndexed { index, sec ->
                    val selected = sec == activeSection
                    TvProfileNavItem(
                        section = sec,
                        selected = selected,
                        isLast = index == entries.lastIndex,
                        badgeCount = if (sec == TvProfileSection.DIAGNOSTICS) unreadErrorCount else 0,
                        itemRequester = sectionRequesters.getValue(sec),
                        contentFocusRequester = if (selected) contentFocusRequester else null,
                        onFocusSelect = {
                            if (latestActiveSection != sec) {
                                activeSection = sec
                            }
                        },
                        onEnterRightPane = {
                            if (latestActiveSection != sec) {
                                activeSection = sec
                            }
                            focusManager.moveFocus(FocusDirection.Right)
                        },
                    )
                }
            }
        }

        // 右侧浅灰半透玻璃内容舞台（撑满全屏高度 + 顶部顶栏下柔化消融 + 底部渐隐羽化，彻底告别硬切截断）
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .focusGroup(),
        ) {
            AnimatedContent(
                targetState = activeSection,
                transitionSpec = { TvMotion.pageTransition(reduced) },
                label = "tv_profile_section",
            ) { sec ->
                val paneScrollState = rememberScrollState()
                val profileBringSpec = rememberTvVerticalBringIntoViewSpec(
                    topMargin = TvMetrics.TopBarClearance + 36.dp,
                    bottomMargin = 96.dp,
                )
                CompositionLocalProvider(LocalBringIntoViewSpec provides profileBringSpec) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .tvDpadEdgeScroll(paneScrollState)
                            .tvVerticalFadingEdge(
                                scrollState = paneScrollState,
                                topFadeHeight = 46.dp,
                                bottomFadeHeight = 60.dp,
                                topClearance = TvMetrics.TopBarClearance - 14.dp,
                            )
                            .verticalScroll(paneScrollState)
                            .padding(
                                top = TvMetrics.TopBarClearance + 10.dp,
                                bottom = 92.dp,
                            ),
                    ) {
                        when (sec) {
                            TvProfileSection.ACCOUNT -> TvProfileAccountPane(
                                session = session,
                                onOpenLogin = onOpenLogin,
                                onUpdateSession = onUpdateSession,
                                onSignOut = onSignOut,
                                onPlayWatchRecord = onPlayWatchRecord,
                            )

                            TvProfileSection.PLAYBACK -> TvProfilePlaybackPane()
                            TvProfileSection.DANMAKU -> TvProfileDanmakuPane()
                            TvProfileSection.ONLINE_SOURCES -> TvProfileOnlineSourcesPane()
                            TvProfileSection.NAS_IPTV -> TvProfileNasIptvPane(libraries = libraries)
                            TvProfileSection.DIAGNOSTICS -> TvProfileDiagnosticsPane(
                                session = session,
                                onLaunchDirectTestPlay = onLaunchDirectTestPlay,
                                onStartHomePerfSample = onStartHomePerfSample,
                            )
                            TvProfileSection.ABOUT -> TvProfileAboutPane()
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvProfileNavItem(
    section: TvProfileSection,
    selected: Boolean,
    isLast: Boolean,
    badgeCount: Int = 0,
    itemRequester: FocusRequester,
    contentFocusRequester: FocusRequester?,
    onFocusSelect: () -> Unit,
    onEnterRightPane: () -> Unit,
) {
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()
    val lite = LocalTvLitePerformance.current
    var focused by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (focused) (if (reduced || lite) 1.015f else 1.035f) else 1f,
        animationSpec = TvMotion.focusScaleSpec(reduced),
        label = "profile_nav_scale",
    )
    val bg by animateColorAsState(
        targetValue = when {
            focused -> palette.primaryActionBg
            selected -> Color(0x45EFF4FA)
            else -> Color(0x20E4EAF5)
        },
        animationSpec = TvMotion.colorSpec(reduced),
        label = "profile_nav_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            focused -> palette.focusRing
            selected -> Color.White.copy(alpha = 0.42f)
            else -> Color.White.copy(alpha = 0.22f)
        },
        animationSpec = TvMotion.colorSpec(reduced),
        label = "profile_nav_border",
    )
    val fg by animateColorAsState(
        targetValue = when {
            focused -> palette.primaryActionOn
            selected -> Color.White
            else -> palette.textSecondary
        },
        animationSpec = TvMotion.colorSpec(reduced),
        label = "profile_nav_fg",
    )
    val shape = RoundedCornerShape(TvMetrics.RadiusMd)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (focused) 6f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, borderColor, shape)
            .then(if (contentFocusRequester != null) Modifier.focusRequester(contentFocusRequester) else Modifier)
            .focusRequester(itemRequester)
            .focusProperties {
                left = FocusRequester.Cancel
                if (isLast) down = FocusRequester.Cancel
            }
            .onFocusChanged { state ->
                val now = state.isFocused
                focused = now
                if (now) {
                    onFocusSelect()
                }
            }
            .tvClickable(onClick = onEnterRightPane)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TvAnimatedIcon(
            imageVector = section.icon,
            contentDescription = section.label,
            tint = fg,
            triggerKey = if (focused || selected) "${section.name}_${focused}_$selected" else null,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = section.label,
            color = fg,
            fontSize = 17.sp,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        if (badgeCount > 0) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(palette.danger)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
