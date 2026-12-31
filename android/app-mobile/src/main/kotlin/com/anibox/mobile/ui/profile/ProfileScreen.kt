package com.anibox.mobile.ui.profile

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speed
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.library.rememberDiscoverHeaderNestedScroll
import com.anibox.mobile.ui.theme.GlasmioMotion
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.AniBoxAccountClient
import com.anibox.core.network.AniBoxAccountSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.app.LocalAppContainer
import com.anibox.mobile.auth.PrivacyNoticeDialog
import com.anibox.mobile.ui.library.BgmSessionPrefs
import com.anibox.mobile.ui.library.TraktSessionPrefs
import com.anibox.mobile.ui.player.DanmakuConfig
import com.anibox.mobile.ui.player.DanmakuConfigStore
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.ThemeMode
import com.anibox.mobile.ui.tvlink.MobileQrScanBus
import com.anibox.mobile.ui.tvlink.TvLinkPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val GITHUB_REPO_URL = "https://github.com/FNOSP/AniBox"
private const val OFFICIAL_SITE_URL = "https://690075.xyz"

private data class SettingsRowSpec(
    val title: String,
    val keywords: String = "",
    val subtitle: String? = null,
    val trailingText: String? = null,
    val icon: ImageVector,
    val iconBgColor: Color,
    val showAlertDot: Boolean = false,
    val onClick: () -> Unit,
)

private object ProfileSignalConsumption {
    var lastNasSignal: Int = 0
    var lastMusicOnlineSignal: Int = 0
}

/**
 * 「我的」个人中心与设置页（系统设置分组大圆角卡片风格）：
 * - 浅灰/深灰柔和底面 + 纯白/深灰大圆角分组卡 + 实心彩底圆角图标
 * - 顶部大标题 + 实时搜索设置项胶囊栏
 * - 分组依次为：版本提醒（有更新时）、账号与记录、媒体与体验、反馈与支持、开源与官网
 */
@Composable
fun ProfileScreen(
    session: FnSession?,
    repository: FnMediaRepository? = null,
    isDark: Boolean,
    themeMode: ThemeMode = if (isDark) ThemeMode.DARK else ThemeMode.LIGHT,
    playerPrefs: PlayerPrefConfig = PlayerPrefConfig(),
    defaultShader: ShaderPreset,
    autoAnimeShaderEnabled: Boolean = true,
    hwdecEnabled: Boolean,
    onToggleTheme: () -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit = { onToggleTheme() },
    onUpdatePlayerPrefs: (PlayerPrefConfig) -> Unit = {},
    onSelectShader: (ShaderPreset) -> Unit,
    onToggleAutoAnimeShader: (Boolean) -> Unit = {},
    onToggleHwdec: (Boolean) -> Unit,
    onStartHomePerfSample: () -> Unit = {},
    onOpenLogin: () -> Unit,
    onLogout: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenDirectPlayer: (PlaybackRequest) -> Unit = {},
    reopenDiagnosticsLab: Boolean = false,
    onConsumeReopenDiagnosticsLab: () -> Unit = {},
    openNasSettingsSignal: Int = 0,
    openMusicOnlineSettingsSignal: Int = 0,
    onOpenDetail: (String) -> Unit = {},
    onPlayDuanju: (com.anibox.mobile.ui.duanju.DuanjuPlaySession) -> Unit = {},
    onSubPageOpenChange: (Boolean) -> Unit = {},
    drawerMode: Boolean = false,
    drawerContentWidth: Dp? = null,
    onCloseDrawer: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val appContainer = LocalAppContainer.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    val danmakuStore = remember(context) { DanmakuConfigStore(context) }
    val danmakuSourceStore = remember(context) { DanmakuSourceStore(context) }
    val accountStore = remember(context) { AniBoxAccountStore(context) }
    val accountClient = remember(appContainer) {
        appContainer?.aniBoxAccountClient ?: AniBoxAccountClient(bgmSecret = BuildConfig.FNTV_BGM_SECRET)
    }
    val historyStore = remember(context) { WatchHistoryStore(context) }
    val feedbackStore = remember(context) { FeedbackLocalStore(context) }
    val traktPrefs = remember(context) { TraktSessionPrefs(context) }
    val bgmPrefs = remember(context) { BgmSessionPrefs(context) }
    val subtitleApiStore = remember(context) { SubtitleApiStore(context) }
    val nasServiceStore = remember(context) { NasServiceStore(context) }
    val uiPerfConfig by UiPerformancePrefStore.observe(context).collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var aniboxAccount by remember { mutableStateOf<AniBoxAccountSession?>(null) }
    var danmakuConfig by remember { mutableStateOf(DanmakuConfig()) }
    var danmakuSources by remember { mutableStateOf(DanmakuSourceSettings()) }
    var subtitleApiConfig by remember { mutableStateOf(SubtitleApiConfig()) }
    var nasServiceConfig by remember { mutableStateOf(NasServiceConfig()) }
    var watchHistory by remember { mutableStateOf<List<FnMediaItem>>(emptyList()) }
    var historyLoading by remember { mutableStateOf(false) }
    var watchRatings by remember { mutableStateOf<Map<String, WatchRatingEntry>>(emptyMap()) }
    var feedbackCount by remember { mutableIntStateOf(0) }
    var updateResult by remember { mutableStateOf<MobileReleaseResult?>(null) }
    var posterCacheBytes by remember { mutableLongStateOf(0L) }
    var posterCacheClearedHint by remember { mutableStateOf<String?>(null) }

    var showFnAccountPage by remember { mutableStateOf(false) }
    var showTvLinkPage by remember { mutableStateOf(false) }
    var showAccountDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showRatingDisplayDialog by remember { mutableStateOf(false) }
    val ratingDisplayConfig by RatingDisplayPrefStore.observe(context).collectAsState()
    var showPlatformDialog by remember { mutableStateOf(false) }
    var showTvboxDialog by remember { mutableStateOf(false) }
    val tvboxState by TvboxSourceStore.observe(context).collectAsState()
    var showDanmakuDialog by remember { mutableStateOf(false) }
    var showOfflineDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showPlaybackSettingsPage by remember { mutableStateOf(false) }
    var showSubtitleApiPage by remember { mutableStateOf(false) }
    var showNasServicePage by remember { mutableStateOf(false) }
    var showMusicOnlinePage by remember { mutableStateOf(false) }
    var showNasSmartSkipPage by remember { mutableStateOf(false) }
    var showDeviceShellPage by remember { mutableStateOf(false) }
    var showBackupDialog by remember { mutableStateOf(false) }
    var crashUnreadCount by remember { mutableIntStateOf(0) }
    // 仅订阅离线摘要字符串并 distinctUntilChanged，杜绝下载期间每 280ms 进度字节刷新触发 1303 行 ProfileScreen 整页重组
    val offlineSummaryFlow = remember {
        com.anibox.mobile.offline.OfflineCacheManager.tasks
            .map { tasks ->
                val done = tasks.count { it.status == com.anibox.mobile.offline.OfflineDownloadStatus.COMPLETED }
                val active = tasks.count {
                    it.status == com.anibox.mobile.offline.OfflineDownloadStatus.DOWNLOADING ||
                        it.status == com.anibox.mobile.offline.OfflineDownloadStatus.QUEUED
                }
                when {
                    active > 0 -> "下载中 $active"
                    done > 0 -> "$done 集"
                    else -> null
                }
            }
            .distinctUntilChanged()
    }
    val offlineSummary by offlineSummaryFlow.collectAsState(initial = null)
    // 统一在 IO 线程批量初始化全部本地配置 Store 与缓存统计，消除切换「我的」Tab 首帧主线程 IO 掉帧
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val loadedAccount = accountStore.load()
            val loadedDanmaku = danmakuStore.load()
            val loadedDanmakuSrc = danmakuSourceStore.load()
            val loadedSubApi = subtitleApiStore.load()
            val loadedNas = nasServiceStore.load()
            val loadedRatings = historyStore.loadAllRatings()
            val loadedFbCount = feedbackStore.loadTickets().size
            val loadedCachedUpdate = MobileUpdateChecker.loadCached(context)
            val loadedCrashUnread = CrashHistoryStore.unreadCount(context)
            com.anibox.mobile.offline.OfflineCacheManager.ensureInitialized(context)
            val loadedCacheBytes = PosterCacheManager.computePosterCacheBytes(context)
            withContext(Dispatchers.Main) {
                aniboxAccount = loadedAccount
                danmakuConfig = loadedDanmaku
                danmakuSources = loadedDanmakuSrc
                subtitleApiConfig = loadedSubApi
                nasServiceConfig = loadedNas
                watchRatings = loadedRatings
                feedbackCount = loadedFbCount
                updateResult = loadedCachedUpdate
                crashUnreadCount = loadedCrashUnread
                posterCacheBytes = loadedCacheBytes
            }
        }
        MobileUpdateChecker.check(context, force = false).onSuccess { updateResult = it }
    }
    var showDiagnosticsLab by remember { mutableStateOf(false) }
    LaunchedEffect(reopenDiagnosticsLab) {
        if (reopenDiagnosticsLab) {
            showDiagnosticsLab = true
            onConsumeReopenDiagnosticsLab()
        }
    }
    LaunchedEffect(openNasSettingsSignal) {
        if (openNasSettingsSignal > ProfileSignalConsumption.lastNasSignal) {
            ProfileSignalConsumption.lastNasSignal = openNasSettingsSignal
            showNasServicePage = true
        }
    }
    LaunchedEffect(openMusicOnlineSettingsSignal) {
        if (openMusicOnlineSettingsSignal > ProfileSignalConsumption.lastMusicOnlineSignal) {
            ProfileSignalConsumption.lastMusicOnlineSignal = openMusicOnlineSettingsSignal
            showMusicOnlinePage = true
        }
    }
    var showShaderDialog by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }
    var showSponsorDialog by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showPrivacyDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }

    val hasAnySubPageOpen = showFnAccountPage || showTvLinkPage || showAccountDialog || showHistoryDialog || showRatingDisplayDialog ||
        showPlatformDialog || showTvboxDialog || showDanmakuDialog || showOfflineDialog || showSettingsDialog ||
        showPlaybackSettingsPage || showSubtitleApiPage || showNasServicePage || showMusicOnlinePage || showNasSmartSkipPage ||
        showDeviceShellPage || showBackupDialog ||
        showDiagnosticsLab || showShaderDialog || showFeedbackDialog ||
        showSponsorDialog || showUpdateDialog || showPrivacyDialog || showAboutDialog
    LaunchedEffect(hasAnySubPageOpen) {
        onSubPageOpenChange(hasAnySubPageOpen)
    }

    fun reloadWatchHistory() {
        val s = session ?: return
        val repo = repository ?: return
        historyLoading = true
        scope.launch {
            watchHistory = runCatching { repo.fetchWatchHistory(s) }.getOrDefault(emptyList())
            historyLoading = false
        }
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
    val platformStatus = when {
        traktConnected && bgmBound -> "双平台"
        traktConnected -> "Trakt"
        bgmBound -> "Bangumi"
        else -> "未配置"
    }

    val accountStatus = aniboxAccount?.nick?.takeIf { it.isNotBlank() } ?: "未登录"
    val historyStatus = when {
        session == null -> "未连接"
        historyLoading -> "同步中"
        watchHistory.isNotEmpty() -> "${watchHistory.size} 部"
        else -> "暂无"
    }
    val tvboxEnabledCount = tvboxState.vodSources.count { it.enabled }
    val tvboxStatus = when {
        !tvboxState.panelEnabled -> "已关闭"
        tvboxEnabledCount > 0 -> "$tvboxEnabledCount 个源"
        tvboxState.vodSources.isNotEmpty() -> "未勾选"
        else -> "未配置"
    }
    val enabledCustomDanmakuCount = danmakuSources.customSources.count { it.enabled && it.baseUrl.isNotBlank() }
    val danmakuStatus = if (!danmakuConfig.enabled) {
        "已关闭"
    } else {
        buildList {
            if (danmakuSources.biliLoggedIn) add("B站")
            if (enabledCustomDanmakuCount > 0) add("自建 $enabledCustomDanmakuCount")
            add(if (danmakuSources.useCustomDandanplay) "自定义弹弹" else "内置弹弹")
        }.joinToString(" / ")
    }
    val settingsStatus = if (defaultShader != ShaderPreset.OFF) defaultShader.displayName else "默认"
    val hasMobileUpdate = updateResult?.hasUpdate == true
    val updateStatus = if (hasMobileUpdate) "有新版本" else "v${BuildConfig.VERSION_NAME}"

    val accountGroupRows = listOf(
        SettingsRowSpec(
            title = "扫一扫",
            keywords = "tv scan qr qrcode nas log 扫码 扫一扫 电视 联动 投屏 授权 日志 配对",
            trailingText = "电视 / 日志 / NAS",
            icon = Icons.Rounded.QrCodeScanner,
            iconBgColor = Color(0xFF0A84FF),
            onClick = {
                MobileQrScanBus.open(
                    onTicketSubmitted = {
                        feedbackCount = feedbackStore.loadTickets().size
                    },
                )
            },
        ),
        SettingsRowSpec(
            title = "社区账号",
            keywords = "account login 社区 登录",
            trailingText = accountStatus,
            icon = Icons.Rounded.PersonOutline,
            iconBgColor = Color(0xFF3E63DD),
            onClick = { showAccountDialog = true },
        ),
        SettingsRowSpec(
            title = "观影记录",
            keywords = "history watch trakt bgm bangumi 历史 观看 进度 平台 同步 追番",
            trailingText = historyStatus,
            icon = Icons.Rounded.History,
            iconBgColor = Color(0xFF0090FF),
            onClick = { showHistoryDialog = true },
        ),
    )

    val playbackSummary = buildString {
        append(playerPrefs.hwdecMode.displayName)
        if (playerPrefs.defaultShader != ShaderPreset.OFF) {
            append(" / ")
            append(playerPrefs.defaultShader.displayName)
        }
    }
    fun clearPosterCacheNow() {
        scope.launch {
            val freed = withContext(Dispatchers.IO) {
                PosterCacheManager.clearPosterCache(context)
            }
            posterCacheBytes = withContext(Dispatchers.IO) {
                PosterCacheManager.computePosterCacheBytes(context)
            }
            posterCacheClearedHint = "已释放 ${formatCacheSize(freed)}"
        }
    }

    val mediaGroupRows = listOf(
        SettingsRowSpec(
            title = "播放设置",
            keywords = "play player shader hwdec subtitle speed gesture 播放 解码 硬解 超分 字幕 倍速 手势 连播",
            trailingText = playbackSummary,
            icon = Icons.Rounded.PlayArrow,
            iconBgColor = Color(0xFFFF7A1A),
            onClick = { showPlaybackSettingsPage = true },
        ),
        SettingsRowSpec(
            title = "弹幕设置",
            keywords = "danmaku bilibili dandanplay 弹幕 弹弹 预览 屏蔽",
            trailingText = if (danmakuConfig.enabled) "开" else "关",
            icon = Icons.Rounded.ChatBubbleOutline,
            iconBgColor = Color(0xFF5E5CE6),
            onClick = { showDanmakuDialog = true },
        ),
        SettingsRowSpec(
            title = "NAS 增强服务",
            keywords = "nas abk1 auth skip danmu 飞牛 授权码 片头片尾 内置弹幕 debug",
            trailingText = nasServiceConfig.summaryText(),
            icon = Icons.Rounded.Dns,
            iconBgColor = Color(0xFF0A84FF),
            onClick = { showNasServicePage = true },
        ),
        SettingsRowSpec(
            title = "音乐源引擎",
            keywords = "music online nas lx musicfree 网易云 歌单 音乐源 链接 配对 边听边存",
            trailingText = when {
                nasServiceConfig.isMusicOnlineReady() -> "已接入"
                nasServiceConfig.isPairedReady() && !nasServiceConfig.useMusicOnline -> "已暂停"
                else -> "未接入"
            },
            icon = Icons.Rounded.LibraryMusic,
            iconBgColor = Color(0xFFE93D82),
            onClick = { showMusicOnlinePage = true },
        ),
        SettingsRowSpec(
            title = "NAS 片头片尾分析",
            keywords = "skip intro outro 片头片尾 本地分析 微调 nas",
            trailingText = if (nasServiceConfig.enabled) "管理" else "未连接",
            icon = Icons.Rounded.Animation,
            iconBgColor = Color(0xFF30D158),
            onClick = { showNasSmartSkipPage = true },
        ),
        SettingsRowSpec(
            title = "在线字幕 / 字幕 API",
            keywords = "subtitle opensubtitles subdl api 在线字幕 字幕 密钥",
            trailingText = subtitleApiConfig.summaryText(),
            icon = Icons.Rounded.ClosedCaption,
            iconBgColor = Color(0xFF30D158),
            onClick = { showSubtitleApiPage = true },
        ),
        SettingsRowSpec(
            title = "离线缓存",
            keywords = "offline download cache 离线 缓存 下载 本地",
            trailingText = offlineSummary,
            icon = Icons.Rounded.Downloading,
            iconBgColor = Color(0xFF00A2C7),
            onClick = { showOfflineDialog = true },
        ),
        SettingsRowSpec(
            title = "在线源",
            keywords = "tvbox webrs maccms t4 xml 在线源 采集 订阅 爬虫",
            trailingText = tvboxStatus,
            icon = Icons.Rounded.Public,
            iconBgColor = Color(0xFF0090FF),
            onClick = { showTvboxDialog = true },
        ),
    )

    val displaySearchRows = listOf(
        SettingsRowSpec(
            title = "外观主题",
            keywords = "theme dark light system 主题 深色 浅色 跟随系统",
            trailingText = themeMode.displayName,
            icon = Icons.Rounded.Palette,
            iconBgColor = Color(0xFF636366),
            onClick = { showSettingsDialog = true },
        ),
        SettingsRowSpec(
            title = "界面性能",
            keywords = "performance smooth quality 性能 流畅 效果 模糊",
            trailingText = uiPerfConfig.mode.displayName,
            icon = Icons.Rounded.Speed,
            iconBgColor = Color(0xFF0A84FF),
            onClick = { showSettingsDialog = true },
        ),
        SettingsRowSpec(
            title = "多平台评分显示",
            keywords = "rating tmdb imdb trakt letterboxd 评分 豆瓣 烂番茄",
            trailingText = ratingDisplayConfig.summaryText(),
            icon = Icons.Rounded.Star,
            iconBgColor = Color(0xFFF5B724),
            onClick = { showRatingDisplayDialog = true },
        ),
    )

    val cacheDataRows = listOf(
        SettingsRowSpec(
            title = "清理海报缓存",
            keywords = "poster cache clear 海报 缓存 清理 图片",
            subtitle = posterCacheClearedHint,
            trailingText = formatCacheSize(posterCacheBytes),
            icon = Icons.Rounded.DeleteOutline,
            iconBgColor = Color(0xFFFF9F0A),
            onClick = { clearPosterCacheNow() },
        ),
        SettingsRowSpec(
            title = "配置备份与恢复",
            keywords = "backup restore export import 备份 恢复 迁移 导出",
            icon = Icons.Rounded.Backup,
            iconBgColor = Color(0xFF12A594),
            onClick = { showBackupDialog = true },
        ),
    )

    val supportGroupRows = listOf(
        SettingsRowSpec(
            title = "问题诊断",
            keywords = "diagnostics crash logcat network strm 诊断 崩溃 闪退 日志 探活 性能",
            trailingText = if (crashUnreadCount > 0) "$crashUnreadCount 条异常" else null,
            icon = Icons.Rounded.BugReport,
            iconBgColor = Color(0xFFE06388),
            showAlertDot = crashUnreadCount > 0,
            onClick = {
                crashUnreadCount = 0
                showDiagnosticsLab = true
            },
        ),
        SettingsRowSpec(
            title = "问题反馈",
            keywords = "feedback bug 反馈 建议 工单",
            trailingText = if (feedbackCount > 0) "$feedbackCount 条" else null,
            icon = Icons.Rounded.Feedback,
            iconBgColor = Color(0xFF12A594),
            onClick = { showFeedbackDialog = true },
        ),
        SettingsRowSpec(
            title = "检查更新",
            keywords = "update version 更新 版本",
            trailingText = updateStatus,
            icon = Icons.Rounded.SystemUpdate,
            iconBgColor = Color(0xFF0090FF),
            showAlertDot = hasMobileUpdate,
            onClick = { showUpdateDialog = true },
        ),
        SettingsRowSpec(
            title = "赞赏支持",
            keywords = "sponsor donate 赞赏 发电 捐赠",
            icon = Icons.Rounded.Favorite,
            iconBgColor = Color(0xFFE93D82),
            onClick = { showSponsorDialog = true },
        ),
        SettingsRowSpec(
            title = "隐私说明",
            keywords = "privacy 隐私 权限 本地",
            icon = Icons.Rounded.VerifiedUser,
            iconBgColor = Color(0xFF687076),
            onClick = { showPrivacyDialog = true },
        ),
        SettingsRowSpec(
            title = "关于 AniBox",
            keywords = "about version 关于 版本",
            trailingText = "v${BuildConfig.VERSION_NAME}",
            icon = Icons.Rounded.Info,
            iconBgColor = Color(0xFF8E8E93),
            onClick = { showAboutDialog = true },
        ),
    )

    val linkGroupRows = listOf(
        SettingsRowSpec(
            title = "GitHub 星标",
            keywords = "github repo 开源 源码",
            trailingText = "FNOSP/AniBox",
            icon = Icons.Rounded.Star,
            iconBgColor = Color(0xFFE59400),
            onClick = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_REPO_URL)))
                }
            },
        ),
        SettingsRowSpec(
            title = "AniBox 官网",
            keywords = "website 官网 主页",
            trailingText = "690075.xyz",
            icon = Icons.Rounded.Language,
            iconBgColor = Color(0xFF3E63DD),
            onClick = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(OFFICIAL_SITE_URL)))
                }
            },
        ),
    )

    val trimmedQuery = searchQuery.trim().lowercase()
    val isSearching = trimmedQuery.isNotEmpty()
    val filteredRows = remember(
        trimmedQuery,
        accountGroupRows,
        mediaGroupRows,
        displaySearchRows,
        cacheDataRows,
        supportGroupRows,
        linkGroupRows,
    ) {
        if (trimmedQuery.isEmpty()) {
            emptyList()
        } else {
            (accountGroupRows + mediaGroupRows + displaySearchRows + cacheDataRows + supportGroupRows + linkGroupRows).filter { row ->
                row.title.lowercase().contains(trimmedQuery) ||
                    row.keywords.lowercase().contains(trimmedQuery) ||
                    row.trailingText.orEmpty().lowercase().contains(trimmedQuery)
            }
        }
    }

    val headerFogBg = if (palette.isDark) Color(0xFF141C2B) else Color(0xFFE7EFFC)
    var headerCollapsed by remember { mutableStateOf(false) }
    val headerNestedScroll = rememberDiscoverHeaderNestedScroll(
        collapsed = headerCollapsed,
        onCollapsedChange = { headerCollapsed = it },
    )
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val layoutForInset = LocalAniBoxLayout.current
    val headerTopInset = statusTop + 114.dp

    val subPageParallax by animateFloatAsState(
        targetValue = if (hasAnySubPageOpen) -GlasmioMotion.NavigationParallax else 0f,
        animationSpec = GlasmioMotion.navFloatSpec(),
        label = "profileSubPageParallax",
    )

    Box(modifier = modifier.fillMaxSize()) {
        if (layoutForInset.isTablet && !drawerMode) {
            TabletProfileSplitScreen(
                session = session,
                isDark = isDark,
                accountStatus = accountStatus,
                historyStatus = historyStatus,
                nasStatus = nasServiceConfig.summaryText(),
                musicOnlineStatus = when {
                    nasServiceConfig.isMusicOnlineReady() -> "已接入"
                    nasServiceConfig.isPairedReady() && !nasServiceConfig.useMusicOnline -> "已暂停"
                    else -> "未接入"
                },
                offlineStatus = offlineSummary,
                tvboxStatus = tvboxStatus,
                platformStatus = platformStatus,
                danmakuStatus = danmakuStatus,
                settingsStatus = settingsStatus,
                feedbackCount = feedbackCount,
                updateStatus = updateStatus,
                hasMobileUpdate = hasMobileUpdate,
                onToggleTheme = onToggleTheme,
                onOpenLogin = onOpenLogin,
                renderPane = { pane ->
                    when (pane) {
                        TabletProfilePane.FN_ACCOUNT -> session?.let { activeSession ->
                            FnAccountDetailPage(
                                session = activeSession,
                                onSwitchServer = onOpenLogin,
                                onLogout = onLogout,
                                onDismiss = {},
                            )
                        }
                        TabletProfilePane.TV_LINK -> TvLinkPage(
                            session = session,
                            onTicketSubmitted = {
                                feedbackCount = feedbackStore.loadTickets().size
                            },
                            onDismiss = {},
                        )
                        TabletProfilePane.HISTORY -> WatchHistoryDialog(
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
                            onPlayDuanju = onPlayDuanju,
                            onDismiss = {},
                        )
                        TabletProfilePane.COMMUNITY_ACCOUNT -> AniBoxAccountDialog(
                            client = accountClient,
                            store = accountStore,
                            session = aniboxAccount,
                            onSessionChanged = { aniboxAccount = it },
                            onDismiss = {},
                        )
                        TabletProfilePane.NAS_SERVICE -> NasServiceSettingsPage(
                            onConfigChanged = { nasServiceConfig = it },
                            onOpenSmartSkip = { showNasSmartSkipPage = true },
                            onOpenMusicOnline = { showMusicOnlinePage = true },
                            onDismiss = { nasServiceConfig = nasServiceStore.load() },
                        )
                        TabletProfilePane.MUSIC_ONLINE -> MusicOnlineSettingsPage(
                            onConfigChanged = { nasServiceConfig = it },
                            onDismiss = { nasServiceConfig = nasServiceStore.load() },
                        )
                        TabletProfilePane.OFFLINE_CACHE -> com.anibox.mobile.ui.offline.OfflineDownloadsPage(
                            session = session,
                            repository = repository,
                            onPlayOffline = { req -> onOpenDirectPlayer(req) },
                            onDismiss = {},
                        )
                        TabletProfilePane.TVBOX -> TvboxSourcesPage(onDismiss = {})
                        TabletProfilePane.PLATFORM_SYNC -> PlatformSyncHubDialog(
                            session = session,
                            repository = repository,
                            onDismiss = {},
                        )
                        TabletProfilePane.DANMAKU -> DanmakuHubDialog(
                            danmakuConfig = danmakuConfig,
                            onUpdateDanmakuConfig = { nextCfg ->
                                danmakuConfig = nextCfg
                                danmakuStore.save(nextCfg)
                                danmakuSources = danmakuSourceStore.load()
                            },
                            onDismiss = { danmakuSources = danmakuSourceStore.load() },
                        )
                        TabletProfilePane.DEVICE_SHELL -> DeviceShellSettingsPage(
                            onBack = {},
                        )
                        TabletProfilePane.SETTINGS -> ProfileSettingsDialog(
                            themeMode = themeMode,
                            uiPerfConfig = uiPerfConfig,
                            playerPrefs = playerPrefs,
                            danmakuEnabled = danmakuConfig.enabled,
                            subtitleApiSummary = subtitleApiConfig.summaryText(),
                            posterCacheSizeText = formatCacheSize(posterCacheBytes),
                            posterCacheHint = posterCacheClearedHint,
                            ratingSummaryText = ratingDisplayConfig.summaryText(),
                            crashUnreadCount = crashUnreadCount,
                            onSelectThemeMode = onSelectThemeMode,
                            onUpdateUiPerf = { next -> UiPerformancePrefStore.update(context) { next } },
                            onOpenPlaybackSettings = { showPlaybackSettingsPage = true },
                            onOpenDanmakuSettings = { showDanmakuDialog = true },
                            onOpenSubtitleApiSettings = { showSubtitleApiPage = true },
                            onOpenDeviceShell = { showDeviceShellPage = true },
                            onOpenRatingDisplay = { showRatingDisplayDialog = true },
                            onOpenBackupRestore = { showBackupDialog = true },
                            onOpenDiagnosticsLab = {
                                crashUnreadCount = 0
                                showDiagnosticsLab = true
                            },
                            onClearPosterCache = {
                                scope.launch {
                                    val freed = withContext(Dispatchers.IO) {
                                        PosterCacheManager.clearPosterCache(context)
                                    }
                                    posterCacheBytes = withContext(Dispatchers.IO) {
                                        PosterCacheManager.computePosterCacheBytes(context)
                                    }
                                    posterCacheClearedHint = "已释放 ${formatCacheSize(freed)}"
                                }
                            },
                            onOpenAbout = { showAboutDialog = true },
                            onDismiss = {},
                        )
                        TabletProfilePane.DIAGNOSTICS -> DiagnosticsLabDialog(
                            session = session,
                            defaultShader = defaultShader,
                            hwdecEnabled = hwdecEnabled,
                            hwdecMode = playerPrefs.hwdecMode,
                            onSelectShader = onSelectShader,
                            onToggleHwdec = onToggleHwdec,
                            onLaunchTestPlayer = onOpenPlayer,
                            onLaunchDirectRequest = onOpenDirectPlayer,
                            onStartHomePerfSample = onStartHomePerfSample,
                            onOpenFeedback = { showFeedbackDialog = true },
                            onDismiss = {},
                        )
                        TabletProfilePane.FEEDBACK -> FeedbackDialog(
                            session = session,
                            defaultShader = defaultShader,
                            hwdecEnabled = hwdecEnabled,
                            onTicketsChanged = { feedbackCount = it },
                            onDismiss = {},
                        )
                        TabletProfilePane.SPONSOR -> SponsorDialog(onDismiss = {})
                        TabletProfilePane.UPDATE -> CheckUpdateDialog(
                            onResult = { updateResult = it },
                            onDismiss = {},
                        )
                        TabletProfilePane.PRIVACY -> PrivacyNoticeDialog(
                            onDismiss = {},
                            asPage = true,
                        )
                    }
                },
            )
        } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { translationX = size.width * subPageParallax }
                .nestedScroll(headerNestedScroll),
        ) {
            ProfileLiquidBackdrop()
            val layout = LocalAniBoxLayout.current
            val startPad = if (drawerMode) 14.dp else layout.centeredHorizontalPadding(820)
            val endPad = if (drawerMode) 12.dp else layout.centeredHorizontalPadding(820)
            val contentWidthMod = if (drawerMode && drawerContentWidth != null) {
                Modifier.width(drawerContentWidth)
            } else {
                Modifier.fillMaxWidth()
            }
            Box(
                modifier = contentWidthMod
                    .fillMaxSize(),
            ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(
                    start = startPad,
                    end = endPad,
                    top = headerTopInset,
                    bottom = if (drawerMode) 28.dp else 104.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (isSearching) {
            item(key = "search_results") {
                if (filteredRows.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "未找到相关设置项",
                            fontSize = 14.sp,
                            color = palette.text2,
                        )
                    }
                } else {
                    SettingsGroupCard {
                        filteredRows.forEachIndexed { idx, row ->
                            if (idx > 0) SettingsCardDivider()
                            SettingsGroupRow(
                                icon = row.icon,
                                iconBgColor = row.iconBgColor,
                                title = row.title,
                                subtitle = row.subtitle,
                                trailingText = row.trailingText,
                                showAlertDot = row.showAlertDot,
                                onClick = row.onClick,
                            )
                        }
                    }
                }
            }
        } else {
            item(key = "top_project_official_card") {
                ProjectOfficialLinkCard(
                    onOpenGithub = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_REPO_URL)))
                        }
                    },
                    onOpenOfficialSite = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(OFFICIAL_SITE_URL)))
                        }
                    },
                    compact = drawerMode,
                )
            }

            if (hasMobileUpdate) {
                item(key = "update_banner") {
                    SettingsGroupCard {
                        SettingsGroupRow(
                            icon = Icons.Rounded.SystemUpdate,
                            iconBgColor = Color(0xFF0090FF),
                            title = "发现新版本",
                            subtitle = "点击查看更新内容并获取安装包",
                            showAlertDot = true,
                            showChevron = false,
                            onClick = { showUpdateDialog = true },
                        )
                    }
                }
            }

            item(key = "account_group") {
                Column {
                    SettingsGroupCard {
                        ProfileAccountHeroCard(
                            fnSession = session,
                            onOpenFnLogin = {
                                if (session != null) showFnAccountPage = true else onOpenLogin()
                            },
                            onFnLogout = onLogout,
                        )
                        accountGroupRows.forEach { row ->
                            SettingsCardDivider()
                            SettingsGroupRow(
                                icon = row.icon,
                                iconBgColor = row.iconBgColor,
                                title = row.title,
                                trailingText = row.trailingText,
                                showAlertDot = row.showAlertDot,
                                onClick = row.onClick,
                            )
                        }
                    }
                }
            }

            item(key = "media_group") {
                Column {
                    SettingsSectionTitle("播放")
                    SettingsGroupCard {
                        mediaGroupRows.forEachIndexed { idx, row ->
                            if (idx > 0) SettingsCardDivider()
                            SettingsGroupRow(
                                icon = row.icon,
                                iconBgColor = row.iconBgColor,
                                title = row.title,
                                trailingText = row.trailingText,
                                showAlertDot = row.showAlertDot,
                                onClick = row.onClick,
                            )
                        }
                    }
                }
            }

            item(key = "display_group") {
                Column {
                    SettingsSectionTitle("显示")
                    SettingsGroupCard {
                        SettingsGroupSegmentedRow(
                            icon = Icons.Rounded.Palette,
                            iconBgColor = Color(0xFF636366),
                            title = "外观主题",
                            options = ThemeMode.entries.map { it to it.displayName },
                            selected = themeMode,
                            onSelect = onSelectThemeMode,
                        )
                        SettingsCardDivider()
                        SettingsGroupSegmentedRow(
                            icon = Icons.Rounded.Speed,
                            iconBgColor = Color(0xFF0A84FF),
                            title = "界面性能",
                            options = UiPerformanceMode.entries.map { it to it.displayName },
                            selected = uiPerfConfig.mode,
                            onSelect = { mode ->
                                UiPerformancePrefStore.update(context) { it.copy(mode = mode) }
                            },
                        )
                        SettingsCardDivider()
                        SettingsGroupSwitchRow(
                            icon = Icons.Rounded.Animation,
                            iconBgColor = Color(0xFF8C72EE),
                            title = "界面动效",
                            checked = uiPerfConfig.motionEnabled,
                            onCheckedChange = { enabled ->
                                UiPerformancePrefStore.update(context) { it.copy(motionEnabled = enabled) }
                            },
                        )
                        SettingsCardDivider()
                        SettingsGroupRow(
                            icon = Icons.Rounded.Smartphone,
                            iconBgColor = Color(0xFF12A594),
                            title = "设备与交互",
                            trailingText = "图标 / 首页 / 触觉",
                            onClick = { showDeviceShellPage = true },
                        )
                        SettingsCardDivider()
                        SettingsGroupRow(
                            icon = Icons.Rounded.Star,
                            iconBgColor = Color(0xFFF5B724),
                            title = "多平台评分显示",
                            trailingText = ratingDisplayConfig.summaryText(),
                            onClick = { showRatingDisplayDialog = true },
                        )
                    }
                }
            }

            item(key = "cache_data_group") {
                Column {
                    SettingsSectionTitle("缓存与数据")
                    SettingsGroupCard {
                        cacheDataRows.forEachIndexed { idx, row ->
                            if (idx > 0) SettingsCardDivider()
                            SettingsGroupRow(
                                icon = row.icon,
                                iconBgColor = row.iconBgColor,
                                title = row.title,
                                subtitle = row.subtitle,
                                trailingText = row.trailingText,
                                showChevron = idx != 0,
                                onClick = row.onClick,
                            )
                        }
                    }
                }
            }

            item(key = "support_group") {
                Column {
                    SettingsSectionTitle("支持与关于")
                    SettingsGroupCard {
                        supportGroupRows.forEachIndexed { idx, row ->
                            if (idx > 0) SettingsCardDivider()
                            SettingsGroupRow(
                                icon = row.icon,
                                iconBgColor = row.iconBgColor,
                                title = row.title,
                                trailingText = row.trailingText,
                                showAlertDot = row.showAlertDot,
                                onClick = row.onClick,
                            )
                        }
                    }
                }
            }

            item(key = "version_footer") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "AniBox v${BuildConfig.VERSION_NAME}",
                        fontSize = 12.sp,
                        color = palette.text3,
                    )
                }
            }
        }
    }

            // 发现页同款悬浮折叠顶栏：展开态下方整行大搜索框，上滑收到「我的」右侧同一行仍为搜索框
            ProfileCollapsibleHeader(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                collapsed = headerCollapsed && !isSearching,
                pageBg = headerFogBg,
                drawerMode = drawerMode,
                onCloseDrawer = onCloseDrawer,
                modifier = Modifier.align(Alignment.TopCenter),
            )
            }
        }
        }

    AnimatedVisibility(
        visible = showFnAccountPage && session != null,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        session?.let { activeSession ->
            FnAccountDetailPage(
                session = activeSession,
                onSwitchServer = onOpenLogin,
                onLogout = onLogout,
                onDismiss = { showFnAccountPage = false },
            )
        }
    }

    AnimatedVisibility(
        visible = showTvLinkPage,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        TvLinkPage(
            session = session,
            onDismiss = { showTvLinkPage = false },
        )
    }

    AnimatedVisibility(
        visible = showAccountDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        AniBoxAccountDialog(
            client = accountClient,
            store = accountStore,
            session = aniboxAccount,
            onSessionChanged = { aniboxAccount = it },
            onDismiss = { showAccountDialog = false },
        )
    }

    AnimatedVisibility(
        visible = showHistoryDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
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
            onPlayDuanju = { sess ->
                showHistoryDialog = false
                onPlayDuanju(sess)
            },
            onDismiss = { showHistoryDialog = false },
        )
    }

    AnimatedVisibility(
        visible = showOfflineDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        com.anibox.mobile.ui.offline.OfflineDownloadsPage(
            session = session,
            repository = repository,
            onPlayOffline = { req ->
                showOfflineDialog = false
                onOpenDirectPlayer(req)
            },
            onDismiss = { showOfflineDialog = false },
        )
    }

    AnimatedVisibility(
        visible = showPlatformDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        PlatformSyncHubDialog(
            session = session,
            repository = repository,
            onDismiss = { showPlatformDialog = false },
        )
    }

    AnimatedVisibility(
        visible = showTvboxDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        TvboxSourcesPage(
            onDismiss = { showTvboxDialog = false },
        )
    }

    AnimatedVisibility(
        visible = showDanmakuDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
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

    AnimatedVisibility(
        visible = showSettingsDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        ProfileSettingsDialog(
            themeMode = themeMode,
            uiPerfConfig = uiPerfConfig,
            playerPrefs = playerPrefs,
            danmakuEnabled = danmakuConfig.enabled,
            subtitleApiSummary = subtitleApiConfig.summaryText(),
            posterCacheSizeText = formatCacheSize(posterCacheBytes),
            posterCacheHint = posterCacheClearedHint,
            ratingSummaryText = ratingDisplayConfig.summaryText(),
            crashUnreadCount = crashUnreadCount,
            onSelectThemeMode = onSelectThemeMode,
            onUpdateUiPerf = { next -> UiPerformancePrefStore.update(context) { next } },
            onOpenPlaybackSettings = { showPlaybackSettingsPage = true },
            onOpenDanmakuSettings = { showDanmakuDialog = true },
            onOpenSubtitleApiSettings = { showSubtitleApiPage = true },
            onOpenDeviceShell = { showDeviceShellPage = true },
            onOpenRatingDisplay = { showRatingDisplayDialog = true },
            onOpenBackupRestore = { showBackupDialog = true },
            onOpenDiagnosticsLab = {
                crashUnreadCount = 0
                showDiagnosticsLab = true
            },
            onClearPosterCache = {
                scope.launch {
                    val freed = withContext(Dispatchers.IO) {
                        PosterCacheManager.clearPosterCache(context)
                    }
                    posterCacheBytes = withContext(Dispatchers.IO) {
                        PosterCacheManager.computePosterCacheBytes(context)
                    }
                    posterCacheClearedHint = "已释放 ${formatCacheSize(freed)}"
                }
            },
            onOpenAbout = { showAboutDialog = true },
            onDismiss = { showSettingsDialog = false },
        )
    }

    AnimatedVisibility(
        visible = showDeviceShellPage,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        DeviceShellSettingsPage(
            onBack = { showDeviceShellPage = false },
        )
    }

    AnimatedVisibility(
        visible = showPlaybackSettingsPage,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        PlaybackSettingsPage(
            prefs = playerPrefs,
            onUpdatePrefs = onUpdatePlayerPrefs,
            onOpenShaderPicker = { showShaderDialog = true },
            onDismiss = { showPlaybackSettingsPage = false },
        )
    }

    AnimatedVisibility(
        visible = showSubtitleApiPage,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        SubtitleApiSettingsPage(
            onConfigChanged = { subtitleApiConfig = it },
            onDismiss = {
                subtitleApiConfig = subtitleApiStore.load()
                showSubtitleApiPage = false
            },
        )
    }

    AnimatedVisibility(
        visible = showNasServicePage,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        NasServiceSettingsPage(
            onConfigChanged = { nasServiceConfig = it },
            onOpenSmartSkip = {
                showNasServicePage = false
                showNasSmartSkipPage = true
            },
            onOpenMusicOnline = {
                showNasServicePage = false
                showMusicOnlinePage = true
            },
            onDismiss = {
                nasServiceConfig = nasServiceStore.load()
                showNasServicePage = false
            },
        )
    }

    AnimatedVisibility(
        visible = showMusicOnlinePage,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        MusicOnlineSettingsPage(
            onConfigChanged = { nasServiceConfig = it },
            onDismiss = {
                nasServiceConfig = nasServiceStore.load()
                showMusicOnlinePage = false
            },
        )
    }

    AnimatedVisibility(
        visible = showNasSmartSkipPage,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        NasSmartSkipPage(
            session = session,
            repository = repository,
            onOpenNasSettings = {
                showNasSmartSkipPage = false
                showNasServicePage = true
            },
            onDismiss = { showNasSmartSkipPage = false },
        )
    }

    AnimatedVisibility(
        visible = showBackupDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        SettingsBackupDialog(
            onRestored = { restoredTheme, restoredPlayer ->
                restoredTheme?.let { onSelectThemeMode(it) }
                restoredPlayer?.let { onUpdatePlayerPrefs(it) }
                danmakuConfig = danmakuStore.load()
                danmakuSources = danmakuSourceStore.load()
            },
            onDismiss = { showBackupDialog = false },
        )
    }

    AnimatedVisibility(
        visible = showRatingDisplayDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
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

    AnimatedVisibility(
        visible = showDiagnosticsLab,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        DiagnosticsLabDialog(
            session = session,
            defaultShader = defaultShader,
            hwdecEnabled = hwdecEnabled,
            hwdecMode = playerPrefs.hwdecMode,
            onSelectShader = onSelectShader,
            onToggleHwdec = onToggleHwdec,
            onLaunchTestPlayer = onOpenPlayer,
            onLaunchDirectRequest = onOpenDirectPlayer,
            onStartHomePerfSample = {
                showDiagnosticsLab = false
                onStartHomePerfSample()
            },
            onOpenFeedback = { showFeedbackDialog = true },
            onDismiss = {
                crashUnreadCount = CrashHistoryStore.unreadCount(context)
                showDiagnosticsLab = false
            },
        )
    }

    AnimatedVisibility(
        visible = showShaderDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        ShaderSelectDialog(
            selected = defaultShader,
            onSelect = onSelectShader,
            onDismiss = { showShaderDialog = false },
        )
    }

    AnimatedVisibility(
        visible = showFeedbackDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        FeedbackDialog(
            session = session,
            defaultShader = defaultShader,
            hwdecEnabled = hwdecEnabled,
            onTicketsChanged = { feedbackCount = it },
            onDismiss = { showFeedbackDialog = false },
        )
    }

    AnimatedVisibility(
        visible = showSponsorDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        SponsorDialog(onDismiss = { showSponsorDialog = false })
    }

    AnimatedVisibility(
        visible = showUpdateDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        CheckUpdateDialog(
            onResult = { updateResult = it },
            onDismiss = { showUpdateDialog = false },
        )
    }

    AnimatedVisibility(
        visible = showPrivacyDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        PrivacyNoticeDialog(
            onDismiss = { showPrivacyDialog = false },
            asPage = true,
        )
    }

    AnimatedVisibility(
        visible = showAboutDialog,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        AboutAniBoxDialog(onDismiss = { showAboutDialog = false })
    }
    }
}
