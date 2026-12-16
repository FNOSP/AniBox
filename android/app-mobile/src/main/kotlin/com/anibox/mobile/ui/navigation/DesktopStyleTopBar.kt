package com.anibox.mobile.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.R
import com.anibox.mobile.ui.components.MainTab
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 平板模式 1:1 复刻 AniBox 桌面端顶部悬浮栏（TitleBar.tsx + NavCapsule.tsx）：
 * - 左上角：极简侧栏开关钮 + 40dp 液态玻璃胶囊 NavCapsule（「首页 | 发现 | 我的」，带滑动指示器）
 * - 右上角：无边框极简刷新与深浅主题切换按钮
 * - 色调自适应：在首页深色 Hero 上自动纯白，在浅色页面自动纯黑。
 */
@Composable
fun DesktopStyleTopBar(
    activeTab: MainTab,
    isDark: Boolean,
    onLightHeroBackdrop: Boolean,
    onSelectTab: (MainTab) -> Unit,
    onToggleDrawer: () -> Unit,
    onRefresh: () -> Unit,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val useWhiteTone = onLightHeroBackdrop || isDark
    val iconTint = if (useWhiteTone) Color.White else Color(0xFF141821)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // 左上角：菜单钮 + 桌面端同款 40dp 液态玻璃 NavCapsule
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .glasmioPressScale(0.93f)
                    .clip(CircleShape)
                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = useWhiteTone, strong = true)
                    .clickable(onClick = onToggleDrawer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Menu,
                    contentDescription = "菜单",
                    tint = iconTint,
                    modifier = Modifier.size(20.dp),
                )
            }

            DesktopNavCapsule(
                activeTab = activeTab,
                useDarkGlass = useWhiteTone,
                onSelect = onSelectTab,
            )
        }

        // 右上角：桌面端 TitleBar 同款刷新 + 深浅切换图标钮
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .glasmioPressScale(0.93f)
                    .clip(CircleShape)
                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = useWhiteTone, strong = true)
                    .clickable(onClick = onRefresh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "刷新",
                    tint = iconTint,
                    modifier = Modifier.size(19.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(38.dp)
                    .glasmioPressScale(0.93f)
                    .clip(CircleShape)
                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = useWhiteTone, strong = true)
                    .clickable(onClick = onToggleTheme),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    contentDescription = "切换主题",
                    tint = iconTint,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

/**
 * 复刻 src/components/shell/NavCapsule.tsx：
 * - 高度 40dp，三槽等宽（72dp × 3），内部滑动指示器 285ms 平滑位移
 */
@Composable
private fun DesktopNavCapsule(
    activeTab: MainTab,
    useDarkGlass: Boolean,
    onSelect: (MainTab) -> Unit,
) {
    val slotWidth = 76.dp
    val tabs = listOf(
        Triple(MainTab.HOME, "首页", Icons.Rounded.Home),
        Triple(MainTab.DISCOVER, "发现", Icons.Rounded.Search),
        Triple(MainTab.PROFILE, "我的", Icons.Rounded.Person),
    )
    val activeIdx = tabs.indexOfFirst { it.first == activeTab }.coerceAtLeast(0)
    val indOffset by animateDpAsState(
        targetValue = slotWidth * activeIdx,
        animationSpec = tween(durationMillis = 260),
        label = "desktopNavCapInd",
    )
    val indColor = if (useDarkGlass) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.88f)
    val activeFg = if (useDarkGlass) Color.White else Color(0xFF141821)
    val idleFg = if (useDarkGlass) Color.White.copy(alpha = 0.72f) else Color(0xFF141821).copy(alpha = 0.62f)

    Box(
        modifier = Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(999.dp))
            .liquidGlassSurface(cornerRadius = 999.dp, isDark = useDarkGlass, strong = true)
            .padding(3.dp),
    ) {
        Box(
            modifier = Modifier
                .offset(x = indOffset)
                .width(slotWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(999.dp))
                .background(indColor),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            tabs.forEach { (tab, label, icon) ->
                val selected = tab == activeTab
                Row(
                    modifier = Modifier
                        .width(slotWidth)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onSelect(tab) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = if (selected) activeFg else idleFg,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) activeFg else idleFg,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 复刻桌面端可折叠悬浮侧栏（Sidebar.tsx）：点击左上角菜单滑出，点击外部自动收起，不常驻占用主画面。
 */
@Composable
fun DesktopStyleSidebarDrawer(
    visible: Boolean,
    activeTab: MainTab,
    serverUrl: String,
    username: String,
    onSelectTab: (MainTab) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(160)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.28f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(tween(240)) { -it } + fadeIn(tween(200)),
        exit = slideOutHorizontally(tween(200)) { -it } + fadeOut(tween(160)),
    ) {
        val drawerBg = if (palette.isDark) Color(0xEE161B24) else Color(0xF2F7F8FB)
        Column(
            modifier = Modifier
                .width(248.dp)
                .fillMaxHeight()
                .padding(12.dp)
                .statusBarsPadding()
                .navigationBarsPadding()
                .clip(RoundedCornerShape(22.dp))
                .background(drawerBg)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.anibox_logo),
                        contentDescription = "AniBox",
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Column {
                        Text(
                            text = "AniBox",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Text(
                            text = "Design by 彩奈",
                            fontSize = 11.sp,
                            color = palette.text2,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                DrawerRow(Icons.Rounded.Home, "首页", activeTab == MainTab.HOME) {
                    onSelectTab(MainTab.HOME)
                    onDismiss()
                }
                DrawerRow(Icons.Rounded.Search, "发现", activeTab == MainTab.DISCOVER) {
                    onSelectTab(MainTab.DISCOVER)
                    onDismiss()
                }
                DrawerRow(Icons.Rounded.Person, "我的与设置", activeTab == MainTab.PROFILE) {
                    onSelectTab(MainTab.PROFILE)
                    onDismiss()
                }
            }

            if (username.isNotBlank() || serverUrl.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = username.ifBlank { "飞牛影视" },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                        maxLines = 1,
                    )
                    if (serverUrl.isNotBlank()) {
                        Text(
                            text = serverUrl,
                            fontSize = 11.sp,
                            color = palette.text2,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerRow(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val bg = if (active) {
        if (palette.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.07f)
    } else {
        Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) palette.text0 else palette.text2,
            modifier = Modifier.size(19.dp),
        )
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = if (active) palette.text0 else palette.text1,
        )
    }
}
