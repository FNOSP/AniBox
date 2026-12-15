package com.anibox.mobile.ui.profile

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.collectAsState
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
import com.anibox.core.model.PlaybackRequest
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

private data class ProfileGridTileSpec(
    val title: String,
    val statusText: String,
    val icon: ImageVector,
    val tint: Color,
    val configured: Boolean = false,
    val hasAlert: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * 「我的」个人中心（严格一屏固定展示，不滚动）：
 * - 顶部：标题栏 + 精简飞牛影视连接卡
 * - 主体：3×3 无边框动态方格矩阵（去掉右上角绿点，仅保留新版本红点；已配置以语义高亮呈现）
 * - 底部：GitHub 星标与 AniBox 官网无边框双入口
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
    onOpenDirectPlayer: (PlaybackRequest) -> Unit = {},
    reopenDiagnosticsLab: Boolean = false,
    onConsumeReopenDiagnosticsLab: () -> Unit = {},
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

    var showAccountDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showRatingDisplayDialog by remember { mutableStateOf(false) }
    val ratingDisplayConfig by RatingDisplayPrefStore.observe(context).collectAsState()
    var showPlatformDialog by remember { mutableStateOf(false) }
    var showDanmakuDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showDiagnosticsLab by remember { mutableStateOf(false) }
    LaunchedEffect(reopenDiagnosticsLab) {
        if (reopenDiagnosticsLab) {
            showDiagnosticsLab = true
            onConsumeReopenDiagnosticsLab()
        }
    }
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
        MobileUpdateChecker.check(context, force = false).onSuccess { updateResult = it }
    }

    LaunchedEffect(session?.token, session?.server) {
        if (session != null && repository != null) {
            reloadWatchHistory()
        } else {
            watchHistory = emptyList()
        }
    }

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
            configured = accountConfigured,
            onClick = { showAccountDialog = true },
        ),
        ProfileGridTileSpec(
            title = "观影记录",
            statusText = historyStatus,
            icon = Icons.Rounded.History,
            tint = Color(0xFF3E8BFF),
            configured = historyConfigured,
            onClick = { if (session == null) onOpenLogin() else showHistoryDialog = true },
        ),
        ProfileGridTileSpec(
            title = "平台同步",
            statusText = platformStatus,
            icon = Icons.Rounded.Sync,
            tint = Color(0xFF30A46C),
            configured = platformConfigured,
            onClick = { showPlatformDialog = true },
        ),
        ProfileGridTileSpec(
            title = "弹幕与源",
            statusText = danmakuStatus,
            icon = Icons.Rounded.ChatBubbleOutline,
            tint = Color(0xFFF09436),
            configured = danmakuConfigured,
            onClick = { showDanmakuDialog = true },
        ),
        ProfileGridTileSpec(
            title = "应用设置",
            statusText = settingsStatus,
            icon = Icons.Rounded.Settings,
            tint = Color(0xFF8C72EE),
            configured = shaderConfigured,
            onClick = { showSettingsDialog = true },
        ),
        ProfileGridTileSpec(
            title = "问题反馈",
            statusText = if (feedbackCount > 0) "$feedbackCount 条工单" else "提交建议",
            icon = Icons.Rounded.Feedback,
            tint = Color(0xFF1F9D9A),
            configured = feedbackCount > 0,
            onClick = { showFeedbackDialog = true },
        ),
        ProfileGridTileSpec(
            title = "赞赏支持",
            statusText = "发电支持",
            icon = Icons.Rounded.Favorite,
            tint = Color(0xFFE55B8D),
            onClick = { showSponsorDialog = true },
        ),
        ProfileGridTileSpec(
            title = "检查更新",
            statusText = updateStatus,
            icon = Icons.Rounded.SystemUpdate,
            tint = Color(0xFF28A3C7),
            hasAlert = hasMobileUpdate,
            onClick = { showUpdateDialog = true },
        ),
        ProfileGridTileSpec(
            title = "隐私说明",
            statusText = "仅存本机",
            icon = Icons.Rounded.VerifiedUser,
            tint = Color(0xFF2FA772),
            configured = true,
            onClick = { showPrivacyDialog = true },
        ),
    )

    // 严格一屏固定布局（无滚动，留出底部悬浮导航胶囊空间）
    Column(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 84.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 顶部标题栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "我的",
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
            )
            ThemeToggleButton(isDark = isDark, onToggle = onToggleTheme)
        }

        // 精简无边框飞牛影视状态卡
        ProfileAccountHeroCard(
            fnSession = session,
            onOpenFnLogin = onOpenLogin,
            onFnLogout = onLogout,
        )

        // 3×3 无边框动态方格矩阵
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

        // GitHub 星标与 AniBox 官网双入口
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ExternalLinkTile(
                icon = Icons.Rounded.Star,
                tint = Color(0xFFF5A623),
                title = "GitHub 星标",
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
            ratingSummaryText = ratingDisplayConfig.summaryText(),
            onToggleTheme = onToggleTheme,
            onOpenRatingDisplay = { showRatingDisplayDialog = true },
            onOpenShaderPicker = { showShaderDialog = true },
            onToggleHwdec = onToggleHwdec,
            onOpenDiagnosticsLab = { showDiagnosticsLab = true },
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
            onOpenAbout = { showAboutDialog = true },
            onDismiss = { showSettingsDialog = false },
        )
    }

    if (showRatingDisplayDialog) {
        RatingDisplayDialog(
            config = ratingDisplayConfig,
            onToggleHomeBanner = { enabled ->
                RatingDisplayPrefStore.update(context) { it.copy(showOnHomeBanner = enabled) }
            },
            onToggleSource = { source, enabled ->
                RatingDisplayPrefStore.update(context) { cur ->
                    val next = if (enabled) cur.enabledSources + source else cur.enabledSources - source
                    cur.copy(enabledSources = next)
                }
            },
            onDismiss = { showRatingDisplayDialog = false },
        )
    }

    if (showDiagnosticsLab) {
        DiagnosticsLabDialog(
            session = session,
            defaultShader = defaultShader,
            hwdecEnabled = hwdecEnabled,
            onSelectShader = onSelectShader,
            onToggleHwdec = onToggleHwdec,
            onLaunchTestPlayer = onOpenPlayer,
            onLaunchDirectRequest = onOpenDirectPlayer,
            onOpenFeedback = { showFeedbackDialog = true },
            onDismiss = { showDiagnosticsLab = false },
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
            session = session,
            defaultShader = defaultShader,
            hwdecEnabled = hwdecEnabled,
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
 * 无边框 3 列圆角方格（去掉已设置绿点，仅保留新版本红点；通过图标饱和度与文字语义色动态区分配置状态）。
 */
@Composable
private fun BorderlessModuleTile(
    spec: ProfileGridTileSpec,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val baseSurface = if (palette.isDark) Color.White.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.54f)
    val iconBgAlpha = when {
        spec.hasAlert -> 0.24f
        spec.configured -> if (palette.isDark) 0.24f else 0.16f
        else -> if (palette.isDark) 0.14f else 0.10f
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(baseSurface)
            .clickable(onClick = spec.onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        if (spec.hasAlert) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(palette.danger),
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(spec.tint.copy(alpha = iconBgAlpha)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = spec.icon,
                    contentDescription = spec.title,
                    tint = if (spec.configured || spec.hasAlert) spec.tint else spec.tint.copy(alpha = 0.72f),
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = spec.title,
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = spec.statusText,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = if (spec.configured || spec.hasAlert) FontWeight.Medium else FontWeight.Normal,
                    color = when {
                        spec.hasAlert -> palette.danger
                        spec.configured -> spec.tint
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
            .clip(RoundedCornerShape(16.dp))
            .background(if (palette.isDark) Color.White.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.54f))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(tint.copy(alpha = if (palette.isDark) 0.22f else 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                fontSize = 12.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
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
