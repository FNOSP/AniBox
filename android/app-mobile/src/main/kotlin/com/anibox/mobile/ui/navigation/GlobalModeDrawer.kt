package com.anibox.mobile.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.AppContentMode
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.theme.YumaDimens
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.rememberYumaMusicColors
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.music.theme.yumaGlassCard
import com.anibox.mobile.ui.music.theme.yumaSegmentPosition
import com.anibox.mobile.ui.music.theme.yumaSegmentShape
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 全局左上角液态玻璃汉堡按钮：
 * - 位于软件左上角安全区（避让状态栏与异形屏），用于唤起「影视 / 音乐 / 小说」模式切换抽屉。
 */
@Composable
fun GlobalHamburgerButton(
    isDark: Boolean,
    onDarkBackdrop: Boolean,
    onClick: (originInRoot: Offset) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    var centerInRoot by remember { mutableStateOf(Offset.Zero) }
    val useLightIcon = isDark || onDarkBackdrop
    val bg = if (useLightIcon) Color(0xFF14161D).copy(alpha = 0.56f) else Color.White.copy(alpha = 0.84f)
    val border = if (useLightIcon) Color.White.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.08f)
    val tint = if (useLightIcon) Color.White else Color(0xFF14161D)

    Box(
        modifier = modifier
            .statusBarsPadding()
            .displayCutoutPadding()
            .padding(top = 10.dp, start = 14.dp)
            .size(40.dp)
            .glasmioPressScale(pressedScale = 0.90f)
            .onGloballyPositioned { coords ->
                val p = coords.positionInRoot()
                centerInRoot = Offset(p.x + coords.size.width / 2f, p.y + coords.size.height / 2f)
            }
            .clip(CircleShape)
            .background(bg)
            .border(0.8.dp, border, CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                    onClick(centerInRoot)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Menu,
            contentDescription = "切换影视、音乐、小说",
            tint = tint,
            modifier = Modifier.size(21.dp),
        )
    }
}

private data class DrawerModeEntry(
    val mode: AppContentMode,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val accent: Color,
)

/**
 * 全局左上角汉堡栏抽屉（YumaPlayer 分段玻璃美学）：
 * - 一键切换「影视 / 音乐 / 小说」三大内容空间；
 * - 若当前有活跃音乐曲目，支持一键展开播放详情页；
 * - 底部提供直达设置与 NAS 服务入口。
 */
@Composable
fun GlobalModeDrawerOverlay(
    visible: Boolean,
    currentMode: AppContentMode,
    isDark: Boolean,
    activeMusicTrack: MusicTrack?,
    musicRepository: MusicRepository,
    anchorOrigin: Offset,
    onSelectMode: (AppContentMode, Offset) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenMusicPlayer: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val yumaColors = rememberYumaMusicColors(isDark = isDark)

    BackHandler(enabled = visible, onBack = onDismiss)

    val entries = remember {
        listOf(
            DrawerModeEntry(
                mode = AppContentMode.VIDEO,
                title = "影视",
                subtitle = "飞牛媒体库与发现",
                icon = Icons.Rounded.Movie,
                accent = Color(0xFF6EA8FE),
            ),
            DrawerModeEntry(
                mode = AppContentMode.MUSIC,
                title = "音乐",
                subtitle = "飞牛音乐与在线源",
                icon = Icons.Rounded.MusicNote,
                accent = Color(0xFFF4A8B8),
            ),
            DrawerModeEntry(
                mode = AppContentMode.NOVEL,
                title = "小说",
                subtitle = "书城发现与书架",
                icon = Icons.Rounded.AutoStories,
                accent = Color(0xFF8CD790),
            ),
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 半透明遮罩
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(180)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.52f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }

        // 左侧滑出抽屉主体
        AnimatedVisibility(
            visible = visible,
            enter = slideInHorizontally(tween(260)) { -it } + fadeIn(tween(200)),
            exit = slideOutHorizontally(tween(200)) { -it } + fadeOut(tween(160)),
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            val drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp)
            Column(
                modifier = Modifier
                    .width(282.dp)
                    .fillMaxHeight()
                    .clip(drawerShape)
                    .background(yumaColors.sheetBackground)
                    .border(0.7.dp, yumaColors.glassBorder, drawerShape)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                // 抽屉头
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "AniBox",
                            fontFamily = YumaDotMatrixFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 24.sp,
                            color = yumaColors.textPrimary,
                        )
                        Text(
                            text = "当前：${currentMode.displayName}",
                            fontFamily = YumaPoppinsFont,
                            fontSize = 12.sp,
                            color = yumaColors.textSecondary,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .yumaClickable(onClick = onDismiss)
                            .clip(CircleShape)
                            .background(yumaColors.sheetSurfaceElevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭菜单",
                            tint = yumaColors.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // 三大模式分段玻璃行（YDS 2.3：22dp 外圆角 + 6dp 内接角 + 3dp 间距）
                Column(verticalArrangement = Arrangement.spacedBy(YumaDimens.SegmentGap)) {
                    entries.forEachIndexed { idx, entry ->
                        val selected = entry.mode == currentMode
                        val pos = yumaSegmentPosition(idx, entries.size)
                        val shape = yumaSegmentShape(pos)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .yumaClickable(pressedScale = 0.96f) {
                                    AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                    onDismiss()
                                    if (entry.mode != currentMode) {
                                        onSelectMode(entry.mode, anchorOrigin)
                                    }
                                }
                                .yumaGlassCard(
                                    colors = yumaColors,
                                    shape = shape,
                                    position = pos,
                                    backgroundColor = if (selected) {
                                        entry.accent.copy(alpha = if (isDark) 0.22f else 0.16f)
                                    } else {
                                        yumaColors.sheetSurfaceElevated
                                    },
                                )
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(entry.accent.copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = entry.icon,
                                    contentDescription = entry.title,
                                    tint = entry.accent,
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.title,
                                    fontFamily = YumaPoppinsFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = yumaColors.textPrimary,
                                )
                                Text(
                                    text = entry.subtitle,
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = 11.sp,
                                    color = yumaColors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = entry.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                // 正在播放音乐快捷卡
                if (activeMusicTrack != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .yumaClickable {
                                onDismiss()
                                onOpenMusicPlayer()
                            }
                            .yumaGlassCard(
                                colors = yumaColors,
                                shape = RoundedCornerShape(18.dp),
                                backgroundColor = yumaColors.sheetSurfaceElevated,
                            )
                            .padding(10.dp),
                    ) {
                        YumaCoverImage(
                            repository = musicRepository,
                            coverIdOrUrl = activeMusicTrack.coverId.ifBlank { activeMusicTrack.coverUrl },
                            sizePx = 160,
                            shape = CircleShape,
                            modifier = Modifier.size(40.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeMusicTrack.title,
                                fontFamily = YumaPoppinsFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = yumaColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = activeMusicTrack.displayArtist,
                                fontFamily = YumaPoppinsFont,
                                fontSize = 11.sp,
                                color = yumaColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                // 底部设置入口
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .yumaClickable {
                            onDismiss()
                            onOpenSettings()
                        }
                        .yumaGlassCard(
                            colors = yumaColors,
                            shape = RoundedCornerShape(18.dp),
                            backgroundColor = yumaColors.sheetSurfaceElevated,
                        )
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = yumaColors.textSecondary,
                        modifier = Modifier.size(19.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "设置与 NAS 增强服务",
                        fontFamily = YumaPoppinsFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp,
                        color = yumaColors.textPrimary,
                    )
                }
            }
        }
    }
}
