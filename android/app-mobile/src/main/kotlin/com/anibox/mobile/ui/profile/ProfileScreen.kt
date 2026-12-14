package com.anibox.mobile.ui.profile

import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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

private const val GITHUB_REPO_URL = "https://github.com/FNOSP/AniBox"
private const val OFFICIAL_SITE_URL = "https://690075.xyz"

private enum class TileBadgeState { NONE, CONFIGURED, ALERT }

private data class ProfileGridTileSpec(
    val title: String,
    val statusText: String,
    val icon: ImageVector,
    val tint: Color,
    val badgeState: TileBadgeState = TileBadgeState.NONE,
    val onClick: () -> Unit,
)

/**
 * 「我的」个人中心（3 列无边框动态方格矩阵 + GitHub 星标与官网展示）：
 * - 顶部：标题栏 + 精简飞牛影视连接卡
 * - 主体：3×3 无边框圆角方格矩阵，已配置/未配置/有更新动态区分展示，自适应高度绝不裁剪字体
 * - 下方：GitHub 仓库（引导点 Star 星标）与 AniBox 官网无边框双入口
 * - 底部：AniBox Design by 彩奈 版本与编译时间（点击可看关于弹窗）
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
    val feedbackStore = remember(context) { FeedbackLocalStore(context) }
    val traktPrefs = remember(context) { TraktSessionPrefs(context) }
    val bgmPrefs = remember(context) { BgmSessionPrefs(context) }

    var aniboxAccount by remember { mutableStateOf(accountStore.load()) }
    var danmakuConfig by remember { mutableStateOf(danmakuStore.load()) }
    var danmakuSources by remember { mutableStateOf(danmakuSourceStore.load()) }
    var watchHistory by remember { mutableStateOf<List<FnMediaItem>>(emptyList()) }
    var historyLoading by remember { mutableStateOf(false) }
    var watchRatings by remember { mutableStateOf(historyStore.loadAllRatings()) }
    var feedbackCount by remember { mutableIntStateOf(feedbackStore.loadTickets().size) }
    var updateResult by remember { mutableStateOf(MobileUpdateChecker.loadCached(context)) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var cacheClearedHint by remember { mutableStateOf<String?>(null) }

    // 独立模块弹窗
    var showAccountDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showPlatformDialog by remember { mutableStateOf(false) }
    var showDanmakuDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showShaderDialog by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }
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
        // 静默检查手机端专属 GitHub 更新（带 6 小时本地缓存）
        MobileUpdateChecker.check(context, force = false).onSuccess { updateResult = it }
    }

    LaunchedEffect(session?.token, session?.server) {
        if (session != null && repository != null) {
            reloadWatchHistory()
        } else {
            watchHistory = emptyList()
        }
    }

    // 动态状态判定
    val traktConnected = !traktPrefs.load()?.accessToken.isNullOrBlank()
    val bgmBound = bgmPrefs.load().token.isNotBlank()
    val platformConfigured = traktConnected || bgmBound
    val platformStatus = when {
        traktConnected && bgmBound -> "双平台已连"
        traktConnected -> "已连 Trakt"
        bgmBound -> "已连 BGM"
        else -> "未配置"
    }

    val accountConfigured = aniboxAccount != null
    val accountStatus = aniboxAccount?.nick?.takeIf { it.isNotBlank() } ?: "未登录"

    val historyConfigured = session != null && watchHistory.isNotEmpty()
    val historyStatus = when {
        session == null -> "未连接"
        historyLoading -> "同步中"
        watchHistory.isNotEmpty() -> "${watchHistory.size} 部"
        else -> "暂无"
    }

    val danmakuConfigured = danmakuConfig.enabled
    val danmakuStatus = when {
        !danmakuConfig.enabled -> "已关闭"
        danmakuSources.biliLoggedIn -> "B站已连"
        danmakuSources.useCustomDandanplay -> "自定义源"
        else -> "已开启"
    }

    val shaderConfigured = defaultShader != ShaderPreset.OFF
    val settingsStatus = if (shaderConfigured) defaultShader.displayName else "默认"

    val hasMobileUpdate = updateResult?.hasUpdate == true
    val updateStatus = if (hasMobileUpdate) "有新版本" else "v${BuildConfig.VERSION_NAME}"

    val tiles = listOf(
        ProfileGridTileSpec(
            title = "社区账号",
            statusText = accountStatus,
            icon = Icons.Rounded.PersonOutline,
            tint = Color(0xFF5B7FFF),
            badgeState = if (accountConfigured) TileBadgeState.CONFIGURED else TileBadgeState.NONE,
            onClick = { showAccountDialog = true },
        ),
        ProfileGridTileSpec(
            title = "观影记录",
            statusText = historyStatus,
            icon = Icons.Rounded.History,
            tint = Color(0xFF3E8BFF),
            badgeState = if (historyConfigured) TileBadgeState.CONFIGURED else TileBadgeState.NONE,
            onClick = { if (session == null) onOpenLogin() else showHistoryDialog = true },
        ),
        ProfileGridTileSpec(
            title = "平台同步",
            statusText = platformStatus,
            icon = Icons.Rounded.Sync,
            tint = Color(0xFF30A46C),
            badgeState = if (platformConfigured) TileBadgeState.CONFIGURED else TileBadgeState.NONE,
            onClick = { showPlatformDialog = true },
        ),
        ProfileGridTileSpec(
            title = "弹幕与源",
            statusText = danmakuStatus,
            icon = Icons.Rounded.ChatBubbleOutline,
            tint = Color(0xFFF09436),
            badgeState = if (danmakuConfigured) TileBadgeState.CONFIGURED else TileBadgeState.NONE,
            onClick = { showDanmakuDialog = true },
        ),
        ProfileGridTileSpec(
            title = "应用设置",
            statusText = settingsStatus,
            icon = Icons.Rounded.Settings,
            tint = Color(0xFF8C72EE),
            badgeState = if (shaderConfigured) TileBadgeState.CONFIGURED else TileBadgeState.NONE,
            onClick = { showSettingsDialog = true },
        ),
        ProfileGridTileSpec(
            title = "问题反馈",
            statusText = if (feedbackCount > 0) "$feedbackCount 条工单" else "提交建议",
            icon = Icons.Rounded.Feedback,
            tint = Color(0xFF1F9D9A),
            badgeState = if (feedbackCount > 0) TileBadgeState.CONFIGURED else TileBadgeState.NONE,
            onClick = { showFeedbackDialog = true },
        ),
        ProfileGridTileSpec(
            title = "赞赏支持",
            statusText = "发电支持",
            icon = Icons.Rounded.Favorite,
            tint = Color(0xFFE55B8D),
            badgeState = TileBadgeState.NONE,
            onClick = { showSponsorDialog = true },
        ),
        ProfileGridTileSpec(
            title = "检查更新",
            statusText = updateStatus,
            icon = Icons.Rounded.SystemUpdate,
            tint = Color(0xFF28A3C7),
            badgeState = if (hasMobileUpdate) TileBadgeState.ALERT else TileBadgeState.NONE,
            onClick = { showUpdateDialog = true },
        ),
        ProfileGridTileSpec(
            title = "隐私说明",
            statusText = "仅存本机",
            icon = Icons.Rounded.VerifiedUser,
            tint = Color(0xFF2FA772),
            badgeState = TileBadgeState.CONFIGURED,
            onClick = { showPrivacyDialog = true },
        ),
    )

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 116.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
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

        // 精简无边框飞牛影视状态卡
        item {
            ProfileAccountHeroCard(
                fnSession = session,
                onOpenFnLogin = onOpenLogin,
                onFnLogout = onLogout,
            )
        }

        // 3 列 × 3 行无边框动态方格矩阵
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                tiles.chunked(3).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowItems.forEach { spec ->
                            BorderlessModuleTile(
                                spec = spec,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(3 - rowItems.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // GitHub 星标与 AniBox 官网双入口
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ExternalLinkTile(
                    icon = Icons.Rounded.Star,
                    tint = Color(0xFFF5A623),
                    title = "GitHub 点星标",
                    subtitle = "FNOSP/AniBox",
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_REPO_URL)))
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                ExternalLinkTile(
                    icon = Icons.Rounded.Language,
                    tint = Color(0xFF4C7EFF),
                    title = "AniBox 官网",
                    subtitle = "690075.xyz",
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(OFFICIAL_SITE_URL)))
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 底部署名与版本编译时间（点击打开关于弹窗）
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { showAboutDialog = true }
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "AniBox Design by 彩奈  v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text2,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "编译时间 ${BuildConfig.BUILD_TIME}  ${BuildConfig.BUILD_TYPE}",
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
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

    if (showFeedbackDialog) {
        FeedbackDialog(
            onTicketsChanged = { feedbackCount = it },
            onDismiss = { showFeedbackDialog = false },
        )
    }

    if (showSponsorDialog) {
        SponsorDialog(onDismiss = { showSponsorDialog = false })
    }

    if (showUpdateDialog) {
        CheckUpdateDialog(
            onResult = { updateResult = it },
            onDismiss = { showUpdateDialog = false },
        )
    }

    if (showPrivacyDialog) {
        PrivacyNoticeDialog(onDismiss = { showPrivacyDialog = false })
    }

    if (showAboutDialog) {
        AboutAniBoxDialog(onDismiss = { showAboutDialog = false })
    }
}

/**
 * 无边框 3 列圆角方格（自适应内容高度彻底消除字体裁剪，按配置状态动态呈现指示点与配色）。
 */
@Composable
private fun BorderlessModuleTile(
    spec: ProfileGridTileSpec,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val isConfigured = spec.badgeState == TileBadgeState.CONFIGURED
    val isAlert = spec.badgeState == TileBadgeState.ALERT
    val baseSurface = palette.bg1.copy(alpha = if (palette.isDark) 0.58f else 0.80f)
    val iconBgAlpha = when {
        isAlert -> 0.24f
        isConfigured -> if (palette.isDark) 0.24f else 0.16f
        else -> if (palette.isDark) 0.14f else 0.10f
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(baseSurface)
            .clickable(onClick = spec.onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp),
    ) {
        // 右上角动态状态指示点（已配置=绿点，有更新=红点，未配置=不显示）
        if (isConfigured || isAlert) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (isAlert) palette.danger else palette.success),
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(spec.tint.copy(alpha = iconBgAlpha)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = spec.icon,
                    contentDescription = spec.title,
                    tint = if (isConfigured || isAlert) spec.tint else spec.tint.copy(alpha = 0.72f),
                    modifier = Modifier.size(19.dp),
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = spec.title,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = spec.statusText,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontWeight = if (isConfigured || isAlert) FontWeight.Medium else FontWeight.Normal,
                    color = when {
                        isAlert -> palette.danger
                        isConfigured -> spec.tint
                        else -> palette.text2
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * 无边框外链卡片（GitHub 点星标 / AniBox 官网）。
 */
@Composable
private fun ExternalLinkTile(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(palette.bg1.copy(alpha = if (palette.isDark) 0.58f else 0.80f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tint.copy(alpha = if (palette.isDark) 0.22f else 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = tint,
                modifier = Modifier.size(17.dp),
            )
        }
        Spacer(modifier = Modifier.width(9.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
            contentDescription = null,
            tint = palette.text3,
            modifier = Modifier.size(13.dp),
        )
    }
}
