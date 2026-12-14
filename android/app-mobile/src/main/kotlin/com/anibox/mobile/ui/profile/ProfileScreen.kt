package com.anibox.mobile.ui.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.R
import com.anibox.mobile.ui.components.GlassCard
import com.anibox.mobile.ui.components.ThemeToggleButton
import com.anibox.mobile.ui.player.DanmakuConfig
import com.anibox.mobile.ui.player.DanmakuConfigStore
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 「我的与设置」页：
 * 采用 FlClash 分组卡片信息架构 + AniBox 液态玻璃材质与深浅氛围配色。
 */
@Composable
fun ProfileScreen(
    session: FnSession?,
    repository: FnMediaRepository? = null,
    isDark: Boolean,
    defaultShader: ShaderPreset,
    hwdecEnabled: Boolean,
    onToggleTheme: () -> Unit,
    onSelectShader: (ShaderPreset) -> Unit,
    onToggleHwdec: (Boolean) -> Unit,
    onOpenLogin: () -> Unit,
    onLogout: () -> Unit,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val danmakuStore = remember(context) { DanmakuConfigStore(context) }

    var danmakuConfig by remember { mutableStateOf(danmakuStore.load()) }
    var showShaderDialog by remember { mutableStateOf(false) }
    var showDanmakuDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var cacheClearedHint by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        cacheBytes = withContext(Dispatchers.IO) {
            computeDirSizeBytes(context.cacheDir)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 顶部标题栏
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "我的",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                ThemeToggleButton(isDark = isDark, onToggle = onToggleTheme)
            }
        }

        // 账户卡片
        item {
            GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp, strong = true) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.anibox_logo),
                        contentDescription = "AniBox",
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp)),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = session?.username ?: "未连接飞牛影视",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.text0,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (session != null) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(palette.success.copy(alpha = 0.16f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = "已连接",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.success,
                                    )
                                }
                            }
                        }
                        Text(
                            text = session?.server ?: "登录后同步媒体库、历史进度与外挂字幕",
                            fontSize = 12.sp,
                            color = palette.text2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (session != null) palette.danger.copy(alpha = 0.14f) else palette.primarySoft
                            )
                            .clickable(onClick = if (session != null) onLogout else onOpenLogin)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = if (session != null) "退出" else "登录",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (session != null) palette.danger else palette.primary,
                        )
                    }
                }
            }
        }

        // 平台连接与同步（Trakt + Bangumi，对齐桌面端 PlatformConnectCard）
        item {
            ProfilePlatformCard(
                session = session,
                repository = repository,
            )
        }

        // 分组一：播放与画质
        item {
            Column {
                ProfileSectionHeader("播放与画质")
                ProfileSectionCard {
                    ProfileMenuItem(
                        icon = Icons.Rounded.AutoAwesome,
                        iconTint = Color(0xFF5B7FFF),
                        title = "默认超分档位",
                        subtitle = "起播自动应用画质增强",
                        trailingText = defaultShader.displayName,
                        onClick = { showShaderDialog = true },
                    )
                    ProfileSectionDivider()
                    ProfileSwitchItem(
                        icon = Icons.Rounded.Memory,
                        iconTint = Color(0xFF34B37E),
                        title = "硬件解码加速",
                        subtitle = "兼容全部超分着色器",
                        checked = hwdecEnabled,
                        onCheckedChange = onToggleHwdec,
                    )
                    ProfileSectionDivider()
                    ProfileMenuItem(
                        icon = Icons.Rounded.ChatBubbleOutline,
                        iconTint = Color(0xFFF09837),
                        title = "弹幕默认设置",
                        subtitle = "字号 ${danmakuConfig.fontSizeSp.roundToInt()}sp / 不透明度 ${(danmakuConfig.opacity * 100).roundToInt()}%",
                        trailingText = if (danmakuConfig.enabled) "已开启" else "已关闭",
                        onClick = { showDanmakuDialog = true },
                    )
                    ProfileSectionDivider()
                    ProfileMenuItem(
                        icon = Icons.Rounded.PlayCircleOutline,
                        iconTint = Color(0xFFE06388),
                        title = "播放器与超分联调台",
                        subtitle = "测试播放器与着色器",
                        onClick = onOpenPlayer,
                    )
                }
            }
        }

        // 分组二：外观
        item {
            Column {
                ProfileSectionHeader("外观与显示")
                ProfileSectionCard {
                    ProfileSwitchItem(
                        icon = Icons.Rounded.DarkMode,
                        iconTint = Color(0xFF8C72EE),
                        title = "深色主题",
                        subtitle = if (isDark) "当前为暗夜深蓝玻璃主题" else "当前为清透冰川浅色主题",
                        checked = isDark,
                        onCheckedChange = { wantDark ->
                            if (wantDark != isDark) onToggleTheme()
                        },
                    )
                }
            }
        }

        // 分组三：存储与关于
        item {
            Column {
                ProfileSectionHeader("存储与关于")
                ProfileSectionCard {
                    ProfileMenuItem(
                        icon = Icons.Rounded.CleaningServices,
                        iconTint = Color(0xFF28A3C7),
                        title = "清理本地缓存",
                        subtitle = cacheClearedHint ?: "海报与临时外挂字幕",
                        trailingText = formatCacheSize(cacheBytes),
                        onClick = {
                            scope.launch {
                                val freed = withContext(Dispatchers.IO) {
                                    val before = computeDirSizeBytes(context.cacheDir)
                                    context.cacheDir?.listFiles()?.forEach { it.deleteRecursively() }
                                    val after = computeDirSizeBytes(context.cacheDir)
                                    (before - after).coerceAtLeast(0L)
                                }
                                cacheBytes = withContext(Dispatchers.IO) {
                                    computeDirSizeBytes(context.cacheDir)
                                }
                                cacheClearedHint = "已释放 ${formatCacheSize(freed)}"
                            }
                        },
                    )
                    ProfileSectionDivider()
                    ProfileMenuItem(
                        icon = Icons.Rounded.Info,
                        iconTint = palette.text1,
                        title = "关于 AniBox",
                        subtitle = "libmpv 1.0.0 / Anime4K / 飞牛影视",
                        trailingText = "v${BuildConfig.VERSION_NAME}",
                        onClick = { showAboutDialog = true },
                    )
                }
            }
        }
    }

    if (showShaderDialog) {
        ShaderSelectDialog(
            selected = defaultShader,
            onSelect = onSelectShader,
            onDismiss = { showShaderDialog = false },
        )
    }

    if (showDanmakuDialog) {
        DanmakuDefaultDialog(
            config = danmakuConfig,
            onUpdate = { nextCfg: DanmakuConfig ->
                danmakuConfig = nextCfg
                danmakuStore.save(nextCfg)
            },
            onDismiss = { showDanmakuDialog = false },
        )
    }

    if (showAboutDialog) {
        AboutAniBoxDialog(onDismiss = { showAboutDialog = false })
    }
}
