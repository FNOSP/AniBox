package com.anibox.mobile.ui.components

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.AppContentMode
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.glasmioPressScale

enum class MainTab(
    val label: String,
    val icon: ImageVector,
) {
    HOME("首页", Icons.Rounded.Home),
    DISCOVER("发现", Icons.Rounded.Search),
    PROFILE("我的", Icons.Rounded.Person),
}

/**
 * 悬浮液态玻璃底部导航栏：
 * - 影视/小说模式为 3 格胶囊：前 2 格为页面 Tab，第 3 格（原「我的」按钮位）为「影视 / 音乐 / 小说」模式切换按钮；
 * - 音乐模式为 4 格胶囊：首页 / 搜索 / 曲库 + 最右侧模式切换按钮；
 * - 「我的页面」已迁移至左上角透明悬浮汉堡按钮对应的缩放抽屉；
 * - 播放音乐时，右侧无缝显现与飞牛音乐一致的「圆形封面 + 外圈实时播放进度弧」控制球，
 *   点击该圆圈即展开 YumaPlayer 全屏音乐播放详情页；未播音乐时自动隐藏。
 */
@Composable
fun BottomNavBar(
    currentTab: MainTab,
    onSelect: (MainTab) -> Unit,
    collapsed: Boolean = false,
    contentMode: AppContentMode = AppContentMode.VIDEO,
    modePickerOpen: Boolean = false,
    onToggleModePicker: (originInRoot: Offset) -> Unit = {},
    activeMusicTrack: MusicTrack? = null,
    musicRepository: MusicRepository? = null,
    musicIsPlaying: Boolean = false,
    musicProgressFraction: Float = 0f,
    musicAccentColor: Color = Color.White,
    onOpenMusicPlayer: (() -> Unit)? = null,
    backdropLayer: GraphicsLayer? = null,
    backdropOriginInRoot: Offset = Offset.Zero,
    onExpand: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val context = LocalContext.current
    val view = LocalView.current
    val isDark = palette.isDark
    val hasRealtimeBlur = backdropLayer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val visibleTabs = remember(contentMode) {
        listOf(MainTab.HOME, MainTab.DISCOVER)
    }
    val totalSlots = visibleTabs.size + 1
    val targetSlotWidth = if (totalSlots >= 4) 58.dp else 66.dp
    val slotWidth by animateDpAsState(
        targetValue = targetSlotWidth,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 420f),
        label = "coolapk_slot_width",
    )
    val innerPadding = 5.dp
    val barHeight = 54.dp
    val collapsedSize = 46.dp
    val expandedWidth = targetSlotWidth * totalSlots + innerPadding * 2

    val containerWidth by animateDpAsState(
        targetValue = if (collapsed) collapsedSize else expandedWidth,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = 420f,
        ),
        label = "coolapk_tab_width",
    )
    val containerHeight by animateDpAsState(
        targetValue = if (collapsed) collapsedSize else barHeight,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = 420f,
        ),
        label = "coolapk_tab_height",
    )

    val expandedAlpha by animateFloatAsState(
        targetValue = if (collapsed) 0f else 1f,
        animationSpec = tween(durationMillis = if (collapsed) 120 else 180),
        label = "coolapk_tab_expanded_alpha",
    )
    val collapsedAlpha by animateFloatAsState(
        targetValue = if (collapsed) 1f else 0f,
        animationSpec = tween(durationMillis = if (collapsed) 180 else 100),
        label = "coolapk_tab_collapsed_alpha",
    )

    val activeTabIndex = visibleTabs.indexOf(currentTab).coerceAtLeast(0)
    val indicatorIndex = if (modePickerOpen) visibleTabs.size else activeTabIndex
    val indicatorOffsetX by animateDpAsState(
        targetValue = targetSlotWidth * indicatorIndex,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = 420f,
        ),
        label = "coolapk_tab_ind",
    )

    val targetBarFill = if (isDark) {
        if (hasRealtimeBlur) {
            if (collapsed) Color(0x9E232730) else Color(0x5E181B22)
        } else {
            if (collapsed) Color(0xE0232730) else Color(0x8A1A1D24)
        }
    } else {
        if (hasRealtimeBlur) {
            if (collapsed) Color(0xA6F2F3F6) else Color(0x6EF7F8FA)
        } else {
            if (collapsed) Color(0xEDF2F3F6) else Color(0xA6F4F5F7)
        }
    }
    val barFill by animateColorAsState(targetBarFill, tween(180), label = "coolapk_bar_fill")
    val barTopHighlight = if (isDark) Color.White.copy(alpha = 0.48f) else Color.White.copy(alpha = 0.94f)
    val barInnerStroke = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.07f)

    val pillFill = if (isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.08f)
    val pillTopHighlight = if (isDark) Color.White.copy(alpha = 0.58f) else Color.White.copy(alpha = 0.92f)
    val pillInnerStroke = if (isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.06f)

    val activeIconTint = if (isDark) Color(0xFFB5BFCF) else Color(0xFF9EA5B2)
    var barOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var orbOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var modeSwitchCenterInRoot by remember { mutableStateOf(Offset.Zero) }

    // 仅在播放音乐（有活跃曲目）时显现飞牛音乐同款圆形音乐进度球；未播音乐时彻底隐藏（无右下角圆点）
    val showMusicOrb = activeMusicTrack != null && musicRepository != null && onOpenMusicPlayer != null
    val orbSlotWidth by animateDpAsState(
        targetValue = if (showMusicOrb) barHeight else 0.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "music_orb_width",
    )
    val orbGapWidth by animateDpAsState(
        targetValue = if (showMusicOrb) 10.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "music_orb_gap",
    )
    val orbAlpha by animateFloatAsState(
        targetValue = if (showMusicOrb) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "music_orb_alpha",
    )

    val discRotation = remember { Animatable(0f) }
    LaunchedEffect(musicIsPlaying, activeMusicTrack?.guid) {
        if (musicIsPlaying && activeMusicTrack != null) {
            while (true) {
                discRotation.animateTo(
                    targetValue = discRotation.value + 360f,
                    animationSpec = tween(durationMillis = 18_000, easing = LinearEasing),
                )
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(bottom = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(containerWidth)
                    .height(containerHeight)
                    .onGloballyPositioned { barOriginInRoot = it.positionInRoot() }
                    .clip(RoundedCornerShape(AniBoxRadius.pill)),
            ) {
                if (hasRealtimeBlur) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                clip = true
                                shape = RoundedCornerShape(AniBoxRadius.pill)
                                renderEffect = BlurEffect(
                                    radiusX = 28f,
                                    radiusY = 28f,
                                    edgeTreatment = TileMode.Clamp,
                                )
                            }
                            .drawBehind {
                                val dx = backdropOriginInRoot.x - barOriginInRoot.x
                                val dy = backdropOriginInRoot.y - barOriginInRoot.y
                                translate(left = dx, top = dy) {
                                    drawLayer(backdropLayer)
                                }
                            },
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(barFill)
                        .drawWithContent {
                            drawContent()
                            val r = size.height / 2f
                            drawRoundRect(
                                brush = Brush.verticalGradient(
                                    0f to barTopHighlight,
                                    0.40f to Color.Transparent,
                                    0.85f to Color.Transparent,
                                    1f to barTopHighlight.copy(alpha = if (isDark) 0.14f else 0.42f),
                                ),
                                topLeft = Offset(0.5f, 0.5f),
                                size = Size(size.width - 1f, size.height - 1f),
                                cornerRadius = CornerRadius(r, r),
                                style = Stroke(width = 1.dp.toPx()),
                            )
                            drawRoundRect(
                                color = barInnerStroke,
                                topLeft = Offset(0.5f, 0.5f),
                                size = Size(size.width - 1f, size.height - 1f),
                                cornerRadius = CornerRadius(r, r),
                                style = Stroke(width = 0.8.dp.toPx()),
                            )
                        },
                )

                if (!collapsed || expandedAlpha > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .alpha(expandedAlpha),
                    ) {
                        Box(
                            modifier = Modifier
                                .offset(x = indicatorOffsetX)
                                .width(slotWidth)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(AniBoxRadius.pill))
                                .background(pillFill)
                                .drawWithContent {
                                    drawContent()
                                    val r = size.height / 2f
                                    drawRoundRect(
                                        brush = Brush.verticalGradient(
                                            0f to pillTopHighlight,
                                            0.45f to Color.Transparent,
                                        ),
                                        topLeft = Offset(0.5f, 0.5f),
                                        size = Size(size.width - 1f, size.height - 1f),
                                        cornerRadius = CornerRadius(r, r),
                                        style = Stroke(width = 1.dp.toPx()),
                                    )
                                }
                                .border(0.8.dp, pillInnerStroke, RoundedCornerShape(AniBoxRadius.pill)),
                        )

                        Row(modifier = Modifier.fillMaxSize()) {
                            visibleTabs.forEach { tab ->
                                val selected = !modePickerOpen && tab == currentTab
                                val targetTint = if (isDark) {
                                    if (selected) Color.White else Color.White.copy(alpha = 0.82f)
                                } else {
                                    if (selected) Color.Black else Color.Black.copy(alpha = 0.68f)
                                }
                                val tint by animateColorAsState(targetTint, tween(160), label = "tab_tint")
                                val scale by animateFloatAsState(
                                    targetValue = if (selected) 1f else 0.92f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                    label = "tab_icon_pop",
                                )

                                Box(
                                    modifier = Modifier
                                        .width(slotWidth)
                                        .fillMaxHeight()
                                        .clickable(
                                            enabled = !collapsed,
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            onClick = { onSelect(tab) },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val resolvedIcon = when (contentMode) {
                                        AppContentMode.NOVEL -> when (tab) {
                                            MainTab.HOME -> Icons.Rounded.Explore
                                            MainTab.DISCOVER -> Icons.Rounded.AutoStories
                                            MainTab.PROFILE -> Icons.Rounded.Person
                                        }
                                        AppContentMode.MUSIC -> when (tab) {
                                            MainTab.HOME -> Icons.Rounded.Home
                                            MainTab.DISCOVER -> Icons.Rounded.LibraryMusic
                                            MainTab.PROFILE -> Icons.Rounded.LibraryMusic
                                        }
                                        AppContentMode.VIDEO -> tab.icon
                                    }
                                    val resolvedLabel = when (contentMode) {
                                        AppContentMode.NOVEL -> when (tab) {
                                            MainTab.HOME -> "发现"
                                            MainTab.DISCOVER -> "书架"
                                            MainTab.PROFILE -> "我的"
                                        }
                                        AppContentMode.MUSIC -> when (tab) {
                                            MainTab.HOME -> "首页"
                                            MainTab.DISCOVER -> "曲库"
                                            MainTab.PROFILE -> "曲库"
                                        }
                                        AppContentMode.VIDEO -> tab.label
                                    }
                                    AnimatedContent(
                                        targetState = resolvedIcon,
                                        transitionSpec = {
                                            (fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 3 }) togetherWith
                                                (fadeOut(tween(120)) + slideOutVertically(tween(140)) { -it / 3 })
                                        },
                                        label = "tab_mode_icon_${tab.name}",
                                    ) { iconVec ->
                                        AniBoxAnimatedIcon(
                                            imageVector = iconVec,
                                            contentDescription = resolvedLabel,
                                            tint = tint,
                                            triggerKey = if (selected) "${tab.name}_${contentMode.name}" else false,
                                            style = when {
                                                tab == MainTab.DISCOVER -> IconMotionStyle.WIGGLE
                                                else -> IconMotionStyle.BOUNCE
                                            },
                                            modifier = Modifier
                                                .size(25.dp)
                                                .graphicsLayer {
                                                    scaleX = scale
                                                    scaleY = scale
                                                },
                                        )
                                    }
                                }
                            }

                            // 最右侧切换按钮（原「我的」按钮位置）：点击在正上方弹出液态玻璃「影视 / 音乐 / 小说」三态切换器
                            val switchTargetTint = if (isDark) {
                                if (modePickerOpen) Color.White else Color.White.copy(alpha = 0.82f)
                            } else {
                                if (modePickerOpen) Color.Black else Color.Black.copy(alpha = 0.68f)
                            }
                            val switchTint by animateColorAsState(switchTargetTint, tween(160), label = "mode_switch_tint")
                            val switchScale by animateFloatAsState(
                                targetValue = if (modePickerOpen) 1.04f else 0.94f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                                label = "mode_switch_pop",
                            )
                            val modeIcon = when (contentMode) {
                                AppContentMode.VIDEO -> Icons.Rounded.Movie
                                AppContentMode.MUSIC -> Icons.Rounded.MusicNote
                                AppContentMode.NOVEL -> Icons.Rounded.AutoStories
                            }
                            Box(
                                modifier = Modifier
                                    .width(slotWidth)
                                    .fillMaxHeight()
                                    .onGloballyPositioned { coords ->
                                        val pos = coords.positionInRoot()
                                        modeSwitchCenterInRoot = Offset(
                                            x = pos.x + coords.size.width / 2f,
                                            y = pos.y + coords.size.height / 2f,
                                        )
                                    }
                                    .clickable(
                                        enabled = !collapsed,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {
                                            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                            onToggleModePicker(modeSwitchCenterInRoot)
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                AnimatedContent(
                                    targetState = modeIcon,
                                    transitionSpec = {
                                        (fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 3 }) togetherWith
                                            (fadeOut(tween(120)) + slideOutVertically(tween(140)) { -it / 3 })
                                    },
                                    label = "bottom_mode_switch_icon",
                                ) { iconVec ->
                                    AniBoxAnimatedIcon(
                                        imageVector = iconVec,
                                        contentDescription = "切换影视、音乐、小说",
                                        tint = switchTint,
                                        triggerKey = "${contentMode.name}_$modePickerOpen",
                                        style = IconMotionStyle.BOUNCE,
                                        modifier = Modifier
                                            .size(24.dp)
                                            .graphicsLayer {
                                                scaleX = switchScale
                                                scaleY = switchScale
                                            },
                                    )
                                }
                            }
                        }
                    }
                }

                if (collapsed || collapsedAlpha > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(collapsedAlpha)
                            .clickable(
                                enabled = collapsed,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onExpand,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.size(16.dp)) {
                            val sw = 1.8.dp.toPx()
                            drawLine(
                                color = activeIconTint,
                                start = Offset(size.width * 0.16f, size.height * 0.22f),
                                end = Offset(size.width * 0.84f, size.height * 0.22f),
                                strokeWidth = sw,
                                cap = StrokeCap.Round,
                            )
                            val chevron = Path().apply {
                                moveTo(size.width * 0.18f, size.height * 0.72f)
                                lineTo(size.width * 0.50f, size.height * 0.44f)
                                lineTo(size.width * 0.82f, size.height * 0.72f)
                            }
                            drawPath(
                                path = chevron,
                                color = activeIconTint,
                                style = Stroke(
                                    width = sw,
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round,
                                ),
                            )
                        }
                    }
                }
            }

            // 飞牛音乐同款圆形播放进度球（仅在播放音乐时出现，外圈显示实时播放进度弧，点击展开音乐播放详情页）
            if (showMusicOrb && (orbSlotWidth > 1.dp || orbAlpha > 0.01f)) {
                Spacer(modifier = Modifier.width(orbGapWidth))
                Box(
                    modifier = Modifier
                        .width(orbSlotWidth)
                        .height(barHeight)
                        .alpha(orbAlpha)
                        .glasmioPressScale(pressedScale = 0.90f)
                        .onGloballyPositioned { coords ->
                            orbOriginInRoot = coords.positionInRoot()
                        }
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                onOpenMusicPlayer?.invoke()
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (hasRealtimeBlur) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    clip = true
                                    shape = CircleShape
                                    renderEffect = BlurEffect(
                                        radiusX = 28f,
                                        radiusY = 28f,
                                        edgeTreatment = TileMode.Clamp,
                                    )
                                }
                                .drawBehind {
                                    val dx = backdropOriginInRoot.x - orbOriginInRoot.x
                                    val dy = backdropOriginInRoot.y - orbOriginInRoot.y
                                    translate(left = dx, top = dy) {
                                        drawLayer(backdropLayer)
                                    }
                                },
                        )
                    }

                    // 液态玻璃底壳 + 飞牛音乐同款圆形进度轨道与高亮进度弧
                    val trackBgColor = if (isDark) Color.White.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.14f)
                    val progressSweep = (musicProgressFraction.coerceIn(0f, 1f)) * 360f
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(barFill)
                            .drawWithContent {
                                drawContent()
                                val ringStroke = 2.6.dp.toPx()
                                val inset = ringStroke / 2f + 1.5.dp.toPx()
                                val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                                val topLeft = Offset(inset, inset)
                                drawArc(
                                    color = trackBgColor,
                                    startAngle = 0f,
                                    sweepAngle = 360f,
                                    useCenter = false,
                                    topLeft = topLeft,
                                    size = arcSize,
                                    style = Stroke(width = ringStroke),
                                )
                                if (progressSweep > 0.5f) {
                                    drawArc(
                                        color = musicAccentColor,
                                        startAngle = -90f,
                                        sweepAngle = progressSweep,
                                        useCenter = false,
                                        topLeft = topLeft,
                                        size = arcSize,
                                        style = Stroke(width = ringStroke, cap = StrokeCap.Round),
                                    )
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        val track = activeMusicTrack!!
                        YumaCoverImage(
                            repository = musicRepository!!,
                            coverIdOrUrl = if (track.source == com.anibox.core.model.MusicTrackSource.ONLINE_SERVER) {
                                track.coverUrl.ifBlank { track.coverId }
                            } else {
                                track.coverId.ifBlank { track.coverUrl }
                            },
                            sizePx = 180,
                            shape = CircleShape,
                            modifier = Modifier
                                .size(42.dp)
                                .graphicsLayer { rotationZ = discRotation.value },
                        )
                    }
                }
            }
        }
    }
}
