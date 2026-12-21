package com.anibox.mobile.ui.profile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.BgmCollectStats
import com.anibox.core.model.FnSession
import com.anibox.core.model.TraktSyncProgress
import com.anibox.core.model.TraktUserStats
import com.anibox.core.network.BgmAccountClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.TraktClient
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.LiquidConfirmDialog
import com.anibox.mobile.ui.library.BgmSessionPrefs
import com.anibox.mobile.ui.library.BgmSettingsDialog
import com.anibox.mobile.ui.library.TraktConnectDialog
import com.anibox.mobile.ui.library.TraktHistoryDialog
import com.anibox.mobile.ui.library.TraktSessionPrefs
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.launch

private data class BgmRingSegment(
    val type: Int,
    val label: String,
    val color: Color,
    val count: Int,
)

/** 与桌面端 BgmAccountCard.tsx BGAC_TYPES 1:1 严格一致的五状态配色与顺序 */
private fun buildBgmRingSegments(stats: BgmCollectStats): List<BgmRingSegment> = listOf(
    BgmRingSegment(type = 1, label = "想看", color = Color(0xFFE9A23C), count = stats.wish),
    BgmRingSegment(type = 3, label = "在看", color = Color(0xFF37A75F), count = stats.doing),
    BgmRingSegment(type = 2, label = "看过", color = Color(0xFF4A87F0), count = stats.collect),
    BgmRingSegment(type = 4, label = "搁置", color = Color(0xFF9AA1A8), count = stats.onHold),
    BgmRingSegment(type = 5, label = "放弃", color = Color(0xFFED5B52), count = stats.dropped),
)

/**
 * 观影记录内嵌「Bangumi 追番同步」视图：
 * 1:1 还原桌面端 BgmAccountCard.tsx 环形图配色、图例与交互，支持点击状态项联动筛选下方追番清单。
 */
@Composable
internal fun BangumiSyncTabContent(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val scope = rememberCoroutineScope()

    val bgmClient = remember(context) {
        BgmAccountClient(
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            sessionStore = BgmSessionPrefs(context),
            cacheDir = context.cacheDir,
        )
    }

    var bgmAcct by remember { mutableStateOf(bgmClient.getAccountState()) }
    var bgmStats by remember { mutableStateOf(bgmClient.getCachedStats()) }
    var syncBusy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    var settingsOpen by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    // 环形图与下方列表联动筛选（null=全部，默认进入高亮「在看」或总计）
    var selectedType by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(bgmAcct.bound) {
        if (bgmAcct.bound) {
            bgmAcct = bgmClient.verifyStatus()
            if (bgmStats.total == 0) {
                bgmClient.syncCollections().onSuccess { (_, stats) -> bgmStats = stats }
            }
        }
    }

    val segments = remember(bgmStats) { buildBgmRingSegments(bgmStats) }
    val filteredEntries = remember(bgmStats.entries, selectedType) {
        val target = selectedType ?: 3 // 默认列表优先展示「在看」
        val matched = bgmStats.entries.filter { it.type == target }
        if (matched.isNotEmpty() || selectedType != null) matched else bgmStats.entries
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. 桌面端同款 Bangumi 追番同步 + 环形图主卡片
        item(key = "bgm_hero_card") {
            SettingsGroupCard {
                if (layout.isTablet) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BgmAccountSummaryColumn(
                            bound = bgmAcct.bound,
                            username = bgmAcct.nickname.ifBlank { bgmAcct.username },
                            doingCount = bgmStats.doing,
                            syncBusy = syncBusy,
                            note = note,
                            err = err,
                            onSync = {
                                if (!syncBusy) {
                                    syncBusy = true
                                    note = ""
                                    err = ""
                                    scope.launch {
                                        bgmClient.syncCollections()
                                            .onSuccess { (res, stats) ->
                                                bgmStats = stats
                                                note = res.message
                                            }
                                            .onFailure { err = it.message ?: "同步失败" }
                                        syncBusy = false
                                    }
                                }
                            },
                            onOpenSettings = { settingsOpen = true },
                            onRequestUnbind = { confirmLogout = true },
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(168.dp)
                                .background(palette.divider),
                        )
                        BgmSyncDonutSection(
                            total = bgmStats.total,
                            segments = segments,
                            selectedType = selectedType,
                            onSelectType = { t -> selectedType = if (selectedType == t) null else t },
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        BgmAccountSummaryColumn(
                            bound = bgmAcct.bound,
                            username = bgmAcct.nickname.ifBlank { bgmAcct.username },
                            doingCount = bgmStats.doing,
                            syncBusy = syncBusy,
                            note = note,
                            err = err,
                            onSync = {
                                if (!syncBusy) {
                                    syncBusy = true
                                    note = ""
                                    err = ""
                                    scope.launch {
                                        bgmClient.syncCollections()
                                            .onSuccess { (res, stats) ->
                                                bgmStats = stats
                                                note = res.message
                                            }
                                            .onFailure { err = it.message ?: "同步失败" }
                                        syncBusy = false
                                    }
                                }
                            },
                            onOpenSettings = { settingsOpen = true },
                            onRequestUnbind = { confirmLogout = true },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(0.7.dp)
                                .background(palette.divider),
                        )
                        BgmSyncDonutSection(
                            total = bgmStats.total,
                            segments = segments,
                            selectedType = selectedType,
                            onSelectType = { t -> selectedType = if (selectedType == t) null else t },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // 2. 联动番剧收藏清单
        if (bgmAcct.bound && bgmStats.entries.isNotEmpty()) {
            val activeLabel = segments.firstOrNull { it.type == (selectedType ?: 3) }?.label ?: "全部"
            item(key = "bgm_list_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "$activeLabel 番剧 (${filteredEntries.size})",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    if (selectedType != null) {
                        Text(
                            text = "重置筛选",
                            fontSize = 12.sp,
                            color = palette.primary,
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { selectedType = null },
                            ),
                        )
                    }
                }
            }

            item(key = "bgm_entries_card") {
                SettingsGroupCard {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        filteredEntries.take(60).forEachIndexed { index, entry ->
                            val seg = segments.firstOrNull { it.type == entry.type }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(seg?.color ?: palette.text3),
                                    )
                                    Text(
                                        text = entry.displayTitle,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.text0,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (entry.epStatus > 0) "看到第 ${entry.epStatus} 集" else (seg?.label ?: ""),
                                    fontSize = 12.sp,
                                    color = palette.text2,
                                )
                            }
                            if (index != filteredEntries.take(60).lastIndex) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .height(0.6.dp)
                                        .background(palette.divider),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (settingsOpen) {
        BgmSettingsDialog(
            bgmClient = bgmClient,
            acct = bgmAcct,
            stats = bgmStats,
            onAccountChanged = { nextAcct, nextStats ->
                bgmAcct = nextAcct
                bgmStats = nextStats
            },
            onDismiss = { settingsOpen = false },
        )
    }

    if (confirmLogout) {
        LiquidConfirmDialog(
            title = "解绑 Bangumi 账号？",
            message = "解绑后本地已同步记录会保留，不再自动向 Bangumi 回传追番进度。",
            confirmText = "解绑",
            cancelText = "取消",
            destructive = true,
            onConfirm = {
                confirmLogout = false
                bgmAcct = bgmClient.unbind()
                bgmStats = BgmCollectStats()
                note = "已解绑 Bangumi"
            },
            onDismiss = { confirmLogout = false },
        )
    }
}

@Composable
private fun BgmAccountSummaryColumn(
    bound: Boolean,
    username: String,
    doingCount: Int,
    syncBusy: Boolean,
    note: String,
    err: String,
    onSync: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestUnbind: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val pillSurface = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Bangumi",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF2F9E5B),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "追番同步",
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
            )
            if (bound) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(pillSurface)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color(0xFF2F9E5B),
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = username.ifBlank { "已绑定" },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Text(
            text = if (bound) "正在追 $doingCount 部，与 Bangumi 保持同步" else "绑定 Bangumi 账号同步想看、在看、看过与集数进度",
            fontSize = 12.sp,
            color = palette.text2,
        )

        Row(
            modifier = Modifier.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (bound) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFF0A7AFF))
                        .clickable(enabled = !syncBusy, onClick = onSync)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = if (syncBusy) "同步中…" else "立即同步",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
                Text(
                    text = "设置",
                    fontSize = 13.sp,
                    color = palette.text1,
                    modifier = Modifier
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                )
                Text(
                    text = "解绑",
                    fontSize = 13.sp,
                    color = palette.text2,
                    modifier = Modifier
                        .clickable(onClick = onRequestUnbind)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                )
            } else {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFF0A7AFF))
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "连接 Bangumi",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }
        }

        if (note.isNotBlank()) {
            Text(text = note, fontSize = 11.5.sp, color = Color(0xFF2F9E5B))
        }
        if (err.isNotBlank()) {
            Text(text = err, fontSize = 11.5.sp, color = Color(0xFFE5484D))
        }
    }
}

/**
 * 1:1 复刻桌面端原版「同步状态」五色环形图 + 右侧五状态图例。
 */
@Composable
private fun BgmSyncDonutSection(
    total: Int,
    segments: List<BgmRingSegment>,
    selectedType: Int?,
    onSelectType: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val emptyTrackColor = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.07f)
    val activeSeg = segments.firstOrNull { it.type == selectedType }
    val centerNumber = activeSeg?.count ?: total
    val centerLabel = activeSeg?.label ?: "部番剧"

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "同步状态",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.text1,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            // 左侧五色圆环
            Box(
                modifier = Modifier.size(132.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeWidth = size.minDimension * 0.165f
                    val inset = strokeWidth / 2f + 4.dp.toPx()
                    val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                    val topLeft = Offset(inset, inset)

                    if (total <= 0) {
                        drawArc(
                            color = emptyTrackColor,
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
                        )
                    } else {
                        // -180°（9 点钟方向顺时针）：橙色想看在左上、绿色在看在正上偏右、蓝色看过在正下、灰色搁置在左下、红色放弃在正左，与原版完全一致
                        var startAngle = -180f
                        segments.forEach { seg ->
                            if (seg.count <= 0) return@forEach
                            val sweep = (seg.count.toFloat() / total.toFloat()) * 360f
                            val dimmed = selectedType != null && selectedType != seg.type
                            val segStroke = if (selectedType == seg.type) strokeWidth * 1.12f else strokeWidth
                            drawArc(
                                color = if (dimmed) seg.color.copy(alpha = 0.28f) else seg.color,
                                startAngle = startAngle,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = segStroke, cap = StrokeCap.Butt),
                            )
                            startAngle += sweep
                        }
                    }
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = centerNumber.toString(),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text0,
                    )
                    Text(
                        text = centerLabel,
                        fontSize = 11.5.sp,
                        color = palette.text2,
                    )
                }
            }

            // 右侧五状态图例（点击可高亮对应扇区并筛选下方清单）
            Column(
                modifier = Modifier.width(126.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                segments.forEach { seg ->
                    val isSelected = selectedType == seg.type
                    val rowBg = when {
                        isSelected && palette.isDark -> Color.White.copy(alpha = 0.10f)
                        isSelected -> Color.Black.copy(alpha = 0.06f)
                        else -> Color.Transparent
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(rowBg)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSelectType(seg.type) },
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(seg.color),
                            )
                            Text(
                                text = seg.label,
                                fontSize = 13.5.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = palette.text1,
                            )
                        }
                        Text(
                            text = seg.count.toString(),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 观影记录内嵌「Trakt 同步」视图：
 * 整合 Trakt 授权连接、观影四维统计、一键同步飞牛媒体库（实时进度）与观看历史弹窗。
 */
@Composable
internal fun TraktSyncTabContent(
    session: FnSession?,
    repository: FnMediaRepository?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    val traktClient = remember(context) {
        TraktClient(
            tmdbSecret = BuildConfig.FNTV_TMDB_SECRET,
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            sessionStore = TraktSessionPrefs(context),
            cacheDir = context.cacheDir,
        )
    }

    var traktStatus by remember { mutableStateOf(traktClient.getStatus()) }
    var traktStats by remember { mutableStateOf<TraktUserStats?>(null) }
    var syncBusy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<TraktSyncProgress?>(null) }
    var connectOpen by remember { mutableStateOf(false) }
    var historyOpen by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }

    LaunchedEffect(traktStatus.connected) {
        traktStats = if (traktStatus.connected) traktClient.fetchUserStats() else null
    }

    val pillSurface = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "trakt_card") {
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Trakt",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFED1C24),
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "观影同步",
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.text0,
                                )
                                if (traktStatus.connected) {
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(pillSurface)
                                            .padding(horizontal = 9.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFF30A46C)),
                                        )
                                        Text(
                                            text = traktStatus.username.ifBlank { "已授权" },
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.text1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Text(
                        text = if (traktStatus.connected) {
                            "可将飞牛媒体库已看记录自动同步至 Trakt 云端"
                        } else {
                            "通过设备码连接 Trakt，跨设备同步电影与剧集观看进度"
                        },
                        fontSize = 12.sp,
                        color = palette.text2,
                    )

                    if (traktStatus.connected && traktStats != null) {
                        val s = traktStats!!
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TraktStatPill("累计播放", s.totalPlays.toString(), Modifier.weight(1f))
                            TraktStatPill("剧集", s.watchedShows.toString(), Modifier.weight(1f))
                            TraktStatPill("电影", s.watchedMovies.toString(), Modifier.weight(1f))
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (traktStatus.connected) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFF0A7AFF))
                                    .clickable(enabled = !syncBusy && session != null && repository != null) {
                                        val s = session ?: return@clickable
                                        val repo = repository ?: return@clickable
                                        syncBusy = true
                                        progress = TraktSyncProgress("scanning", "正在扫描飞牛媒体库...", 5)
                                        scope.launch {
                                            val allItems = runCatching {
                                                repo.fetchAllLibraryItems(s)
                                            }.getOrDefault(emptyList())
                                            traktClient.syncLibraryHistory(allItems) { p ->
                                                progress = p
                                            }
                                            traktStats = traktClient.fetchUserStats()
                                            syncBusy = false
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = if (syncBusy) "同步中…" else "同步媒体库",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(pillSurface)
                                    .clickable { historyOpen = true }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.History,
                                    contentDescription = null,
                                    tint = palette.text0,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "Trakt 历史",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.text0,
                                )
                            }

                            Text(
                                text = "退出",
                                fontSize = 13.sp,
                                color = palette.text2,
                                modifier = Modifier
                                    .clickable { confirmLogout = true }
                                    .padding(horizontal = 4.dp, vertical = 6.dp),
                            )
                        } else {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFF0A7AFF))
                                    .clickable { connectOpen = true }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Link,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "连接 Trakt",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                )
                            }
                        }
                    }

                    progress?.let { p ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = p.message,
                                fontSize = 12.sp,
                                color = if (p.stage == "error") Color(0xFFE5484D) else palette.text1,
                            )
                            if (p.stage == "scanning" || p.stage == "uploading") {
                                val animatedPct by animateFloatAsState(
                                    targetValue = (p.percent / 100f).coerceIn(0f, 1f),
                                    animationSpec = tween(220),
                                    label = "traktSyncPct",
                                )
                                LinearProgressIndicator(
                                    progress = { animatedPct },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(999.dp)),
                                    color = Color(0xFF0A7AFF),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (connectOpen) {
        TraktConnectDialog(
            traktClient = traktClient,
            status = traktStatus,
            onConnected = { status ->
                traktStatus = status
                connectOpen = false
            },
            onStatusChanged = { next -> traktStatus = next },
            onDismiss = { connectOpen = false },
        )
    }

    if (historyOpen) {
        TraktHistoryDialog(
            traktClient = traktClient,
            onDismiss = { historyOpen = false },
        )
    }

    if (confirmLogout) {
        LiquidConfirmDialog(
            title = "退出 Trakt 账号？",
            message = "退出后将停止同步电影和剧集观看记录至 Trakt。",
            confirmText = "退出",
            cancelText = "取消",
            destructive = true,
            onConfirm = {
                confirmLogout = false
                scope.launch {
                    traktStatus = traktClient.disconnect()
                    traktStats = null
                    progress = null
                }
            },
            onDismiss = { confirmLogout = false },
        )
    }
}

@Composable
private fun TraktStatPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val bg = if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f)
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = value,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = palette.text0,
        )
        Text(
            text = label,
            fontSize = 11.sp,
            color = palette.text2,
        )
    }
}
