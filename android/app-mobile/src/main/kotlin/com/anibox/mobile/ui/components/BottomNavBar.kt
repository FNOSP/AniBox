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
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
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

private val FnDockActivePinkBgLight = Color(0xFFFAE5EA)
private val FnDockActivePinkBgDark = Color(0x42F62C55)
private val FnDockBrandRed = Color(0xFFF62C55)
private val FnDockIconInactiveLight = Color(0xFF3F3F3F)
private val FnDockIconInactiveDark = Color(0xFFD6D8DE)
private val FnDockDividerLight = Color(0xFFCACACA)
private val FnDockDividerDark = Color(0x38FFFFFF)
private val FnDockRingTrackLight = Color(0xFFC8CDD5)
private val FnDockRingTrackDark = Color(0x47FFFFFF)

/**
 * 1:1 复刻飞牛音乐（`FN_Music_1.1.3` `tr-capsule-nav-indicator` / `tabBarExtended`）一体化悬浮液态玻璃底部导航栏：
 * - 单一完整大胶囊（无右侧分离孤岛）：左侧 3 格导航图标（首页 / 曲库或发现 / 影视-音乐-小说三态切换器）；
 * - 选中指示器采用与大胶囊同心圆的柔和正圆底（音乐模式还原飞牛原图柔粉圆底 `#FAE5EA` + 玫红高亮 `#F62C55`）；
 * - 当有音乐播放时，同一个大胶囊右侧弹簧平滑延展：居中垂直细灰分隔线 `|` + 外圈实时进度环（带同心细白缝隙）+ 圆形旋转专辑封面；
 *   点击封面即展开全屏音乐播放器，未播音乐时自动收合回标准三格导航胶囊。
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
    val isMusicMode = contentMode == AppContentMode.MUSIC
    val hasRealtimeBlur = backdropLayer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val visibleTabs = remember(contentMode) {
        listOf(MainTab.HOME, MainTab.DISCOVER)
    }
    val totalSlots = visibleTabs.size + 1
    val showMusicOrb = activeMusicTrack != null && musicRepository != null && onOpenMusicPlayer != null

    // 精确对齐飞牛原图比例：高 56dp，内衬 4dp，单槽宽 56dp，选中正圆 48dp，右侧分隔线区 13dp + 进度封面 46dp
    val innerPadding = 4.dp
    val barHeight = 56.dp
    val collapsedHeight = 48.dp
    val slotWidth = 56.dp
    val indicatorDiameter = 48.dp
    val musicExtensionWidth = 60.dp // 4dp 左隙 + 1dp 竖线 + 8dp 右隙 + 46dp 进度圈 + 1dp 呼吸边

    val navOnlyExpandedWidth = slotWidth * totalSlots + innerPadding * 2
    val targetExpandedWidth = if (showMusicOrb) {
        navOnlyExpandedWidth + musicExtensionWidth
    } else {
        navOnlyExpandedWidth
    }
    val targetCollapsedWidth = if (showMusicOrb) 104.dp else collapsedHeight

    val containerWidth by animateDpAsState(
        targetValue = if (collapsed) targetCollapsedWidth else targetExpandedWidth,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 400f),
        label = "fn_dock_width",
    )
    val containerHeight by animateDpAsState(
        targetValue = if (collapsed) collapsedHeight else barHeight,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 400f),
        label = "fn_dock_height",
    )

    val expandedAlpha by animateFloatAsState(
        targetValue = if (collapsed) 0f else 1f,
        animationSpec = tween(durationMillis = if (collapsed) 110 else 180),
        label = "fn_dock_expanded_alpha",
    )
    val collapsedAlpha by animateFloatAsState(
        targetValue = if (collapsed) 1f else 0f,
        animationSpec = tween(durationMillis = if (collapsed) 180 else 100),
        label = "fn_dock_collapsed_alpha",
    )

    val musicExtAlpha by animateFloatAsState(
        targetValue = if (showMusicOrb) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "fn_dock_music_ext_alpha",
    )

    val activeTabIndex = visibleTabs.indexOf(currentTab).coerceAtLeast(0)
    val indicatorIndex = if (modePickerOpen) visibleTabs.size else activeTabIndex
    val indicatorOffsetX by animateDpAsState(
        targetValue = slotWidth * indicatorIndex + (slotWidth - indicatorDiameter) / 2f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "fn_dock_indicator_x",
    )

    val targetBarFill = if (isDark) {
        if (isMusicMode) {
            if (hasRealtimeBlur) Color(0xA61D1F25) else Color(0xE0202227)
        } else {
            if (hasRealtimeBlur) {
                if (collapsed) Color(0x9E232730) else Color(0x66181B22)
            } else {
                if (collapsed) Color(0xE0232730) else Color(0x901A1D24)
            }
        }
    } else {
        if (isMusicMode) {
            if (hasRealtimeBlur) Color(0xCCFCFCFC) else Color(0xF2FCFCFC)
        } else {
            if (hasRealtimeBlur) {
                if (collapsed) Color(0xB4F5F6F9) else Color(0x88FAFAFC)
            } else {
                if (collapsed) Color(0xEFF5F6F9) else Color(0xD8FAFAFC)
            }
        }
    }
    val barFill by animateColorAsState(targetBarFill, tween(180), label = "fn_dock_bar_fill")
    val barTopHighlight = if (isDark) Color.White.copy(alpha = 0.34f) else Color.White.copy(alpha = 0.96f)
    val barInnerStroke = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.06f)

    val targetPillFill = when {
        isMusicMode && isDark -> FnDockActivePinkBgDark
        isMusicMode -> FnDockActivePinkBgLight
        isDark -> Color.White.copy(alpha = 0.18f)
        else -> Color.Black.copy(alpha = 0.075f)
    }
    val pillFill by animateColorAsState(targetPillFill, tween(180), label = "fn_dock_pill_fill")
    val pillStroke = if (isMusicMode) {
        Color.Transparent
    } else if (isDark) {
        Color.White.copy(alpha = 0.16f)
    } else {
        Color.Black.copy(alpha = 0.05f)
    }

    val dividerColor = if (isDark) FnDockDividerDark else FnDockDividerLight
    val ringTrackColor = if (isDark) FnDockRingTrackDark else FnDockRingTrackLight
    val resolvedProgressColor = remember(musicAccentColor, isMusicMode, isDark) {
        when {
            isMusicMode -> FnDockBrandRed
            !isDark && musicAccentColor.luminance() > 0.72f -> FnDockBrandRed
            isDark && musicAccentColor.luminance() < 0.18f -> FnDockBrandRed
            else -> musicAccentColor
        }
    }

    val collapseChevronTint = if (isDark) FnDockIconInactiveDark else FnDockIconInactiveLight
    var barOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var modeSwitchCenterInRoot by remember { mutableStateOf(Offset.Zero) }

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

    val pillShape = RoundedCornerShape(AniBoxRadius.pill)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(bottom = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(containerWidth)
                .height(containerHeight)
                .shadow(
                    elevation = if (isDark) 14.dp else 10.dp,
                    shape = pillShape,
                    ambientColor = Color.Black.copy(alpha = if (isDark) 0.42f else 0.12f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.48f else 0.14f),
                )
                .onGloballyPositioned { barOriginInRoot = it.positionInRoot() }
                .clip(pillShape),
        ) {
            if (hasRealtimeBlur) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            clip = true
                            shape = pillShape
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

            // 一体化液态玻璃大胶囊主体表面与顶部高光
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
                                0.42f to Color.Transparent,
                                0.85f to Color.Transparent,
                                1f to barTopHighlight.copy(alpha = if (isDark) 0.12f else 0.36f),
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

            // 展开态内容：3 格导航图标 +（播歌时同一胶囊内延伸的竖细分隔线 + 圆形进度环封面）
            if (!collapsed || expandedAlpha > 0.01f) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .alpha(expandedAlpha),
                ) {
                    Box(
                        modifier = Modifier
                            .width(slotWidth * totalSlots)
                            .fillMaxHeight(),
                    ) {
                        // 同心圆选中底（飞牛原版正圆柔粉/中性玻璃底）
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .offset(x = indicatorOffsetX)
                                .size(indicatorDiameter)
                                .clip(CircleShape)
                                .background(pillFill)
                                .then(
                                    if (pillStroke != Color.Transparent) {
                                        Modifier.border(0.8.dp, pillStroke, CircleShape)
                                    } else {
                                        Modifier
                                    },
                                ),
                        )

                        Row(modifier = Modifier.fillMaxSize()) {
                            visibleTabs.forEach { tab ->
                                val selected = !modePickerOpen && tab == currentTab
                                val targetTint = when {
                                    isMusicMode && selected -> FnDockBrandRed
                                    isMusicMode && isDark -> FnDockIconInactiveDark
                                    isMusicMode -> FnDockIconInactiveLight
                                    isDark && selected -> Color.White
                                    isDark -> Color.White.copy(alpha = 0.80f)
                                    selected -> Color.Black
                                    else -> FnDockIconInactiveLight
                                }
                                val tint by animateColorAsState(targetTint, tween(160), label = "fn_tab_tint")
                                val scale by animateFloatAsState(
                                    targetValue = if (selected) 1.02f else 0.94f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                    label = "fn_tab_pop",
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
                                        label = "fn_tab_mode_icon_${tab.name}",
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
                                                .size(24.dp)
                                                .graphicsLayer {
                                                    scaleX = scale
                                                    scaleY = scale
                                                },
                                        )
                                    }
                                }
                            }

                            // 第 3 槽：影视 / 音乐 / 小说三态模式切换按钮
                            val switchTargetTint = when {
                                isMusicMode && modePickerOpen -> FnDockBrandRed
                                isMusicMode && isDark -> FnDockIconInactiveDark
                                isMusicMode -> FnDockIconInactiveLight
                                isDark && modePickerOpen -> Color.White
                                isDark -> Color.White.copy(alpha = 0.80f)
                                modePickerOpen -> Color.Black
                                else -> FnDockIconInactiveLight
                            }
                            val switchTint by animateColorAsState(switchTargetTint, tween(160), label = "fn_mode_tint")
                            val switchScale by animateFloatAsState(
                                targetValue = if (modePickerOpen) 1.04f else 0.94f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                                label = "fn_mode_pop",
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
                                    label = "fn_mode_switch_icon",
                                ) { iconVec ->
                                    AniBoxAnimatedIcon(
                                        imageVector = iconVec,
                                        contentDescription = "切换影视、音乐、小说",
                                        tint = switchTint,
                                        triggerKey = "${contentMode.name}_$modePickerOpen",
                                        style = IconMotionStyle.BOUNCE,
                                        modifier = Modifier
                                            .size(23.dp)
                                            .graphicsLayer {
                                                scaleX = switchScale
                                                scaleY = switchScale
                                            },
                                    )
                                }
                            }
                        }
                    }

                    // 同一大胶囊内部右侧延伸区：垂直细灰分隔线 | + 圆形外环进度条 + 留白缝隙 + 旋转封面
                    if (showMusicOrb && musicExtAlpha > 0.01f) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .width(musicExtensionWidth)
                                .fillMaxHeight()
                                .alpha(musicExtAlpha),
                        ) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(16.dp)
                                    .background(dividerColor),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            FnDockIntegratedCoverRing(
                                track = activeMusicTrack!!,
                                repository = musicRepository!!,
                                progressFraction = musicProgressFraction,
                                trackBgColor = ringTrackColor,
                                progressColor = resolvedProgressColor,
                                discRotationDeg = discRotation.value,
                                outerSize = 46.dp,
                                coverSize = 37.dp,
                                strokeWidth = 2.2.dp,
                                onClick = {
                                    AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                    onOpenMusicPlayer?.invoke()
                                },
                            )
                        }
                    }
                }
            }

            // 折叠态内容：未播歌时单圆展开钮；播歌时同胶囊双格（左展开钮 | 右紧凑封面进度圈）
            if (collapsed || collapsedAlpha > 0.01f) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = if (showMusicOrb) 4.dp else 0.dp)
                        .alpha(collapsedAlpha),
                ) {
                    Box(
                        modifier = Modifier
                            .size(if (showMusicOrb) 42.dp else collapsedHeight)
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
                                color = collapseChevronTint,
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
                                color = collapseChevronTint,
                                style = Stroke(
                                    width = sw,
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round,
                                ),
                            )
                        }
                    }
                    if (showMusicOrb) {
                        Spacer(modifier = Modifier.width(3.dp))
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(14.dp)
                                .background(dividerColor),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        FnDockIntegratedCoverRing(
                            track = activeMusicTrack!!,
                            repository = musicRepository!!,
                            progressFraction = musicProgressFraction,
                            trackBgColor = ringTrackColor,
                            progressColor = resolvedProgressColor,
                            discRotationDeg = discRotation.value,
                            outerSize = 38.dp,
                            coverSize = 30.dp,
                            strokeWidth = 2.dp,
                            onClick = {
                                AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                onOpenMusicPlayer?.invoke()
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 1:1 复刻飞牛音乐底栏右侧内嵌圆形进度环封面（外圈灰轨 + 实时高亮进度弧 + 同心细白缝隙 + 旋转圆形专辑封面）。
 */
@Composable
private fun FnDockIntegratedCoverRing(
    track: MusicTrack,
    repository: MusicRepository,
    progressFraction: Float,
    trackBgColor: Color,
    progressColor: Color,
    discRotationDeg: Float,
    outerSize: Dp,
    coverSize: Dp,
    strokeWidth: Dp,
    onClick: () -> Unit,
) {
    val progressSweep = progressFraction.coerceIn(0f, 1f) * 360f
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(outerSize)
            .glasmioPressScale(pressedScale = 0.90f)
            .clip(CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .drawWithContent {
                drawContent()
                val ringPx = strokeWidth.toPx()
                val inset = ringPx / 2f + 0.6.dp.toPx()
                val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                val topLeft = Offset(inset, inset)
                drawArc(
                    color = trackBgColor,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = ringPx),
                )
                if (progressSweep > 0.5f) {
                    drawArc(
                        color = progressColor,
                        startAngle = -90f,
                        sweepAngle = progressSweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = ringPx, cap = StrokeCap.Round),
                    )
                }
            },
    ) {
        YumaCoverImage(
            repository = repository,
            coverIdOrUrl = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                track.coverUrl.ifBlank { track.coverId }
            } else {
                track.coverId.ifBlank { track.coverUrl }
            },
            sizePx = 180,
            shape = CircleShape,
            modifier = Modifier
                .size(coverSize)
                .graphicsLayer { rotationZ = discRotationDeg },
        )
    }
}
