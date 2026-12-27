package com.anibox.tv.ui.profile

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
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
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnLibrary
import com.anibox.core.model.FnSession
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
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
    NAS_IPTV("直播与媒体库", Icons.Rounded.LiveTv),
    ABOUT("系统与更新", Icons.Rounded.Info),
}

/**
 * 优化重构的 Apple TV 风格双栏「我的与设置」中心（移除书籍与碎片化弹窗，左侧目录 + 右侧大屏玻璃面板）。
 */
@OptIn(ExperimentalComposeUiApi::class)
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
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()
    var activeSection by remember(initialSection) { mutableStateOf(initialSection) }

    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(
                top = TvMetrics.TopBarClearance + 10.dp,
                start = TvMetrics.OverscanHorizontal,
                end = TvMetrics.OverscanHorizontal,
                bottom = 28.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        // 左侧 Apple TV 风格优雅设置侧栏
        Column(
            modifier = Modifier
                .width(276.dp)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 顶部极简个人名片卡
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(TvMetrics.RadiusLg))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF1A243E), palette.surface1),
                        ),
                    )
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(TvMetrics.RadiusLg))
                    .padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(palette.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.AccountCircle,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.weight(1f)) {
                    Text(
                        text = session?.username?.ifBlank { "飞牛用户" } ?: "游客模式",
                        color = palette.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = session?.server?.substringAfter("://") ?: "点击右侧连接飞牛",
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Column(
                modifier = Modifier
                    .focusRequester(contentFocusRequester)
                    .focusRestorer()
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TvProfileSection.entries.forEach { sec ->
                    val selected = sec == activeSection
                    TvFocusCard(
                        onClick = { activeSection = sec },
                        shape = RoundedCornerShape(TvMetrics.RadiusMd),
                        focusedScale = 1.035f,
                        unfocusedBg = if (selected) palette.accentSoft else Color.Transparent,
                        focusedBg = palette.primaryActionBg,
                        modifier = Modifier.fillMaxWidth(),
                    ) { focused ->
                        val fg = when {
                            focused -> palette.primaryActionOn
                            selected -> palette.accent
                            else -> palette.textSecondary
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TvAnimatedIcon(
                                imageVector = sec.icon,
                                contentDescription = sec.label,
                                tint = fg,
                                triggerKey = if (focused || selected) "${sec.name}_$focused" else null,
                                modifier = Modifier.size(19.dp),
                            )
                            Text(
                                text = sec.label,
                                color = fg,
                                fontSize = 15.sp,
                                fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }

        // 右侧精致内容舞台
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
        ) {
            AnimatedContent(
                targetState = activeSection,
                transitionSpec = { TvMotion.pageTransition(reduced) },
                label = "tv_profile_section",
            ) { sec ->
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
                    TvProfileSection.NAS_IPTV -> TvProfileNasIptvPane(libraries = libraries)
                    TvProfileSection.ABOUT -> TvProfileAboutPane()
                }
            }
        }
    }
}
