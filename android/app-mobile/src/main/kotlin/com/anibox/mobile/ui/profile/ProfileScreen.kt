package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.AniBoxAccountClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.GlassCard
import com.anibox.mobile.ui.components.ThemeToggleButton
import com.anibox.mobile.ui.player.DanmakuConfigStore
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「我的」个人中心（全面重排优化）：
 * 1. 顶部大标题 + 深浅主题切换钮
 * 2. 双层统一账号名片（AniBox 软件账号 + 飞牛影视连接）
 * 3. 观影记录模块（横向海报预览 + 完整记录与个人评分弹窗）
 * 4. 平台连接与同步（Trakt + Bangumi）
 * 5. 播放与画质
 * 6. 弹幕与源（B站登录 / 弹弹play默认与自定义源 / 弹幕微调与屏蔽）
 * 7. 赞赏支持专属卡片
 * 8. 存储与关于 + 底部品牌落款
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
    onOpenDetail: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    val danmakuStore = remember(context) { DanmakuConfigStore(context) }
    val accountStore = remember(context) { AniBoxAccountStore(context) }
    val accountClient = remember { AniBoxAccountClient(bgmSecret = BuildConfig.FNTV_BGM_SECRET) }
    val historyStore = remember(context) { WatchHistoryStore(context) }

    var aniboxAccount by remember { mutableStateOf(accountStore.load()) }
    var danmakuConfig by remember { mutableStateOf(danmakuStore.load()) }
    var watchHistory by remember { mutableStateOf<List<FnMediaItem>>(emptyList()) }
    var historyLoading by remember { mutableStateOf(false) }
    var watchRatings by remember { mutableStateOf(historyStore.loadAllRatings()) }

    var showAccountDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showSponsorDialog by remember { mutableStateOf(false) }
    var showShaderDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var cacheClearedHint by remember { mutableStateOf<String?>(null) }

    fun reloadWatchHistory() {
        val s = session ?: return
        val repo = repository ?: return
        historyLoading = true
        scope.launch {
            watchHistory = runCatching { repo.fetchContinueWatching(s) }.getOrDefault(emptyList())
            historyLoading = false
        }
    }

    LaunchedEffect(Unit) {
        cacheBytes = withContext(Dispatchers.IO) {
            computeDirSizeBytes(context.cacheDir)
        }
    }

    LaunchedEffect(session?.token, session?.server) {
        if (session != null && repository != null) {
            reloadWatchHistory()
        } else {
            watchHistory = emptyList()
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 116.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // 顶部标题栏
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "我的",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                ThemeToggleButton(isDark = isDark, onToggle = onToggleTheme)
            }
        }

        // 1. 双层统一账号名片（AniBox 软件账号 + 飞牛影视）
        item {
            ProfileAccountHeroCard(
                aniboxAccount = aniboxAccount,
                fnSession = session,
                onOpenAniBoxAccount = { showAccountDialog = true },
                onOpenFnLogin = onOpenLogin,
                onFnLogout = onLogout,
            )
        }

        // 2. 观影记录模块
        item {
            ProfileWatchHistoryCard(
                session = session,
                repository = repository,
                items = watchHistory,
                loading = historyLoading,
                onOpenAll = { showHistoryDialog = true },
                onOpenDetail = onOpenDetail,
                onOpenLogin = onOpenLogin,
            )
        }

        // 3. 平台连接与同步（Trakt + Bangumi）
        item {
            ProfilePlatformCard(
                session = session,
                repository = repository,
            )
        }

        // 4. 播放与画质
        item {
            Column {
                ProfileSectionHeader("播放与画质")
                ProfileSectionCard {
                    ProfileMenuItem(
                        icon = Icons.Rounded.AutoAwesome,
                        iconTint = Color(0xFF5B7FFF),
                        title = "默认超分档位",
                        trailingText = defaultShader.displayName,
                        onClick = { showShaderDialog = true },
                    )
                    ProfileSectionDivider()
                    ProfileSwitchItem(
                        icon = Icons.Rounded.Memory,
                        iconTint = Color(0xFF34B37E),
                        title = "硬件解码加速",
                        checked = hwdecEnabled,
                        onCheckedChange = onToggleHwdec,
                    )
                    ProfileSectionDivider()
                    ProfileMenuItem(
                        icon = Icons.Rounded.PlayCircleOutline,
                        iconTint = Color(0xFFE06388),
                        title = "播放器联调台",
                        onClick = onOpenPlayer,
                    )
                }
            }
        }

        // 5. 弹幕与源（B站登录 / 弹弹play默认与自定义源 / 弹幕微调与屏蔽）
        item {
            ProfileDanmakuSection(
                danmakuConfig = danmakuConfig,
                onUpdateDanmakuConfig = { nextCfg ->
                    danmakuConfig = nextCfg
                    danmakuStore.save(nextCfg)
                },
            )
        }

        // 6. 赞赏支持专属模块
        item {
            ProfileSponsorBanner(
                onClick = { showSponsorDialog = true },
            )
        }

        // 7. 存储与关于
        item {
            Column {
                ProfileSectionHeader("存储与关于")
                ProfileSectionCard {
                    ProfileMenuItem(
                        icon = Icons.Rounded.CleaningServices,
                        iconTint = Color(0xFF28A3C7),
                        title = "清理本地缓存",
                        subtitle = cacheClearedHint,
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
                        trailingText = "v${BuildConfig.VERSION_NAME}",
                        onClick = { showAboutDialog = true },
                    )
                }
            }
        }

        // 8. 底部品牌落款
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "AniBox v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text2,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Design by 彩奈",
                    fontSize = 11.sp,
                    color = palette.text3,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }

    if (showAccountDialog) {
        AniBoxAccountDialog(
            client = accountClient,
            store = accountStore,
            session = aniboxAccount,
            onSessionChanged = { aniboxAccount = it },
            onDismiss = { showAccountDialog = false },
        )
    }

    if (showHistoryDialog) {
        WatchHistoryDialog(
            items = watchHistory,
            loading = historyLoading,
            session = session,
            repository = repository,
            ratings = watchRatings,
            onRefresh = { reloadWatchHistory() },
            onSaveRating = { guid, entry ->
                historyStore.saveRating(guid, entry)
                watchRatings = historyStore.loadAllRatings()
            },
            onOpenDetail = onOpenDetail,
            onDismiss = { showHistoryDialog = false },
        )
    }

    if (showSponsorDialog) {
        SponsorDialog(onDismiss = { showSponsorDialog = false })
    }

    if (showShaderDialog) {
        ShaderSelectDialog(
            selected = defaultShader,
            onSelect = onSelectShader,
            onDismiss = { showShaderDialog = false },
        )
    }

    if (showAboutDialog) {
        AboutAniBoxDialog(onDismiss = { showAboutDialog = false })
    }
}

/**
 * 赞赏支持专属柔光玻璃入口卡片。
 */
@Composable
private fun ProfileSponsorBanner(
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val accentStart = Color(0xFFF58EB5)
    val accentEnd = Color(0xFF946CE6)

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        cornerRadius = 20.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            accentStart.copy(alpha = if (palette.isDark) 0.14f else 0.10f),
                            accentEnd.copy(alpha = if (palette.isDark) 0.14f else 0.10f),
                        )
                    )
                )
                .border(
                    width = 0.6.dp,
                    color = accentStart.copy(alpha = 0.28f),
                    shape = RoundedCornerShape(20.dp),
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Brush.linearGradient(listOf(accentStart, accentEnd))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(19.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "赞助支持",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                )
                Text(
                    text = "微信赞赏码与爱发电",
                    fontSize = 12.sp,
                    color = palette.text2,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = palette.text2,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
