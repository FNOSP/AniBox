package com.anibox.mobile.ui.profile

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VerifiedUser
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.AniBoxAccountClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.auth.PrivacyNoticeDialog
import com.anibox.mobile.ui.components.ThemeToggleButton
import com.anibox.mobile.ui.library.BgmSessionPrefs
import com.anibox.mobile.ui.library.TraktSessionPrefs
import com.anibox.mobile.ui.player.DanmakuConfigStore
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ProfileGridTileSpec(
    val title: String,
    val statusText: String,
    val icon: ImageVector,
    val tint: Color,
    val onClick: () -> Unit,
)

/**
 * 「我的」个人中心（无边框方格矩阵布局）：
 * - 顶部：标题栏 + 双层无边框账号名片（AniBox 账号 + 飞牛影视）
 * - 主体：全部功能模块收起为 2 列无边框圆角方格，点击展开对应功能页面
 * - 底部：AniBox Design by 彩奈 版本与编译时间落款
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
    val danmakuSourceStore = remember(context) { DanmakuSourceStore(context) }
    val accountStore = remember(context) { AniBoxAccountStore(context) }
    val accountClient = remember { AniBoxAccountClient(bgmSecret = BuildConfig.FNTV_BGM_SECRET) }
    val historyStore = remember(context) { WatchHistoryStore(context) }
    val traktPrefs = remember(context) { TraktSessionPrefs(context) }
    val bgmPrefs = remember(context) { BgmSessionPrefs(context) }

    var aniboxAccount by remember { mutableStateOf(accountStore.load()) }
    var danmakuConfig by remember { mutableStateOf(danmakuStore.load()) }
    var danmakuSources by remember { mutableStateOf(danmakuSourceStore.load()) }
    var watchHistory by remember { mutableStateOf<List<FnMediaItem>>(emptyList()) }
    var historyLoading by remember { mutableStateOf(false) }
    var watchRatings by remember { mutableStateOf(historyStore.loadAllRatings()) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var cacheClearedHint by remember { mutableStateOf<String?>(null) }

    // 独立模块弹窗状态
    var showAccountDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showPlatformDialog by remember { mutableStateOf(false) }
    var showDanmakuDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showShaderDialog by remember { mutableStateOf(false) }
    var showSponsorDialog by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showPrivacyDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }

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

    // 实时摘要文本
    val traktConnected = !traktPrefs.load()?.accessToken.isNullOrBlank()
    val bgmBound = bgmPrefs.load().token.isNotBlank()
    val platformStatus = when {
        traktConnected && bgmBound -> "Trakt 与 Bangumi"
        traktConnected -> "已连 Trakt"
        bgmBound -> "已连 Bangumi"
        else -> "Trakt 与 Bangumi"
    }
    val historyStatus = when {
        session == null -> "未连接飞牛"
        historyLoading -> "同步中"
        watchHistory.isNotEmpty() -> "共 ${watchHistory.size} 部"
        else -> "暂无记录"
    }
    val danmakuStatus = when {
        !danmakuConfig.enabled -> "已关闭"
        danmakuSources.biliLoggedIn -> "B站已登录"
        danmakuSources.useCustomDandanplay -> "自定义源"
        else -> "默认内置源"
    }

    val tiles = listOf(
        ProfileGridTileSpec(
            title = "观影记录",
            statusText = historyStatus,
            icon = Icons.Rounded.History,
            tint = Color(0xFF4C7EFF),
            onClick = {
                if (session == null) onOpenLogin() else showHistoryDialog = true
            },
        ),
        ProfileGridTileSpec(
            title = "平台同步",
            statusText = platformStatus,
            icon = Icons.Rounded.Sync,
            tint = Color(0xFF30A46C),
            onClick = { showPlatformDialog = true },
        ),
        ProfileGridTileSpec(
            title = "弹幕与源",
            statusText = danmakuStatus,
            icon = Icons.Rounded.ChatBubbleOutline,
            tint = Color(0xFFF09436),
            onClick = { showDanmakuDialog = true },
        ),
        ProfileGridTileSpec(
            title = "应用设置",
            statusText = defaultShader.displayName,
            icon = Icons.Rounded.Settings,
            tint = Color(0xFF8C72EE),
            onClick = { showSettingsDialog = true },
        ),
        ProfileGridTileSpec(
            title = "赞赏支持",
            statusText = "微信与爱发电",
            icon = Icons.Rounded.Favorite,
            tint = Color(0xFFE55B8D),
            onClick = { showSponsorDialog = true },
        ),
        ProfileGridTileSpec(
            title = "检查更新",
            statusText = "v${BuildConfig.VERSION_NAME}",
            icon = Icons.Rounded.SystemUpdate,
            tint = Color(0xFF28A3C7),
            onClick = { showUpdateDialog = true },
        ),
        ProfileGridTileSpec(
            title = "隐私说明",
            statusText = "仅存本机",
            icon = Icons.Rounded.VerifiedUser,
            tint = Color(0xFF2FA772),
            onClick = { showPrivacyDialog = true },
        ),
        ProfileGridTileSpec(
            title = "关于 AniBox",
            statusText = "Build ${BuildConfig.VERSION_CODE}",
            icon = Icons.Rounded.Info,
            tint = Color(0xFF6E7787),
            onClick = { showAboutDialog = true },
        ),
    )

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 116.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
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

        // 双层无边框账号名片（AniBox 软件账号 + 飞牛影视）
        item {
            ProfileAccountHeroCard(
                aniboxAccount = aniboxAccount,
                fnSession = session,
                onOpenAniBoxAccount = { showAccountDialog = true },
                onOpenFnLogin = onOpenLogin,
                onFnLogout = onLogout,
            )
        }

        // 2 列无边框方格矩阵
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                tiles.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        pair.forEach { spec ->
                            BorderlessModuleTile(
                                spec = spec,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // 底部署名与版本编译信息
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "AniBox Design by 彩奈  v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text2,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "编译时间 ${BuildConfig.BUILD_TIME}  ${BuildConfig.BUILD_TYPE}",
                    fontSize = 10.5.sp,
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

    if (showPlatformDialog) {
        PlatformSyncHubDialog(
            session = session,
            repository = repository,
            onDismiss = { showPlatformDialog = false },
        )
    }

    if (showDanmakuDialog) {
        DanmakuHubDialog(
            danmakuConfig = danmakuConfig,
            onUpdateDanmakuConfig = { nextCfg ->
                danmakuConfig = nextCfg
                danmakuStore.save(nextCfg)
                danmakuSources = danmakuSourceStore.load()
            },
            onDismiss = {
                danmakuSources = danmakuSourceStore.load()
                showDanmakuDialog = false
            },
        )
    }

    if (showSettingsDialog) {
        ProfileSettingsDialog(
            isDark = isDark,
            defaultShader = defaultShader,
            hwdecEnabled = hwdecEnabled,
            cacheSizeText = formatCacheSize(cacheBytes),
            cacheHint = cacheClearedHint,
            onToggleTheme = onToggleTheme,
            onOpenShaderPicker = { showShaderDialog = true },
            onToggleHwdec = onToggleHwdec,
            onOpenPlayer = onOpenPlayer,
            onClearCache = {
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
            onDismiss = { showSettingsDialog = false },
        )
    }

    if (showShaderDialog) {
        ShaderSelectDialog(
            selected = defaultShader,
            onSelect = onSelectShader,
            onDismiss = { showShaderDialog = false },
        )
    }

    if (showSponsorDialog) {
        SponsorDialog(onDismiss = { showSponsorDialog = false })
    }

    if (showUpdateDialog) {
        CheckUpdateDialog(onDismiss = { showUpdateDialog = false })
    }

    if (showPrivacyDialog) {
        PrivacyNoticeDialog(onDismiss = { showPrivacyDialog = false })
    }

    if (showAboutDialog) {
        AboutAniBoxDialog(onDismiss = { showAboutDialog = false })
    }
}

/**
 * 无边框圆角模块方格（Apple 控制中心风格：柔和半透明底色，无任何描边）。
 */
@Composable
private fun BorderlessModuleTile(
    spec: ProfileGridTileSpec,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val surfaceColor = palette.bg1.copy(alpha = if (palette.isDark) 0.58f else 0.78f)

    Column(
        modifier = modifier
            .height(104.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(surfaceColor)
            .clickable(onClick = spec.onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(spec.tint.copy(alpha = if (palette.isDark) 0.20f else 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = spec.icon,
                contentDescription = spec.title,
                tint = spec.tint,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = spec.title,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = spec.statusText,
                fontSize = 11.5.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
