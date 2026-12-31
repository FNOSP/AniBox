package com.anibox.mobile.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.network.DandanplayAnimeCandidate
import com.anibox.core.network.DandanplayClient
import com.anibox.core.network.DandanplayEpisodeCandidate
import com.anibox.core.network.DandanplayMatchResult
import com.anibox.mobile.ui.profile.DanmakuSourceStore
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val AREA_OPTIONS = listOf(
    0.25f to "1/4",
    0.50f to "半屏",
    0.75f to "3/4",
    1.00f to "全屏",
)

private val STROKE_OPTIONS = listOf(
    0.0f to "无",
    0.055f to "细",
    0.085f to "标准",
    0.12f to "粗",
)

/**
 * 右侧「弹幕设置与手动匹配」抽屉内容：
 * 1. 总开关 + 当前匹配状态 + 手动匹配搜索（自动预填当前作品名）
 * 2. 显示参数：不透明度 / 字号 / 速度 / 显示区域 / 描边粗细
 * 3. 类型过滤：滚动 / 顶部 / 底部
 * 4. 时间偏移：-0.5s / 复位 / +0.5s
 * 5. 高级行为：去重合并 / 跟随倍速 / 允许重叠 / 恢复默认
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerDanmakuSheetContent(
    dandanplayClient: DandanplayClient,
    defaultQuery: String,
    activeEpisodeNum: Int,
    config: DanmakuConfig,
    danmakuStatus: String,
    danmakuMatchTitle: String,
    onUpdateConfig: (DanmakuConfig) -> Unit,
    onApplyMatch: (DandanplayMatchResult) -> Unit,
    onReloadAuto: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabledCustomSources = remember(context) {
        buildList {
            NasServiceStore(context).effectiveDanmakuSource()?.let { add(it) }
            DanmakuSourceStore(context).load().customSources
                .filter { it.enabled && it.baseUrl.isNotBlank() }
                .forEach { src ->
                    if (none { it.baseUrl.trimEnd('/').equals(src.baseUrl.trimEnd('/'), ignoreCase = true) }) {
                        add(src)
                    }
                }
        }
    }
    var queryText by remember(defaultQuery) { mutableStateOf(defaultQuery) }
    var searching by remember { mutableStateOf(false) }
    var loadingEpId by remember { mutableStateOf<Long?>(null) }
    var expandingAnimeId by remember { mutableStateOf<Long?>(null) }
    var searchHint by remember { mutableStateOf<String?>(null) }
    var candidates by remember { mutableStateOf<List<DandanplayAnimeCandidate>>(emptyList()) }
    var selectedAnime by remember { mutableStateOf<DandanplayAnimeCandidate?>(null) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    val triggerSearch = {
        val q = queryText.trim()
        if (q.isNotEmpty()) {
            searchJob?.cancel()
            searching = true
            searchHint = null
            selectedAnime = null
            candidates = emptyList()
            val seenKeys = LinkedHashSet<String>()
            val acc = mutableListOf<DandanplayAnimeCandidate>()
            val appendBatch: (List<DandanplayAnimeCandidate>) -> Unit = { batch ->
                val fresh = synchronized(seenKeys) {
                    batch.filter { item ->
                        val key = "${item.sourceBaseUrl.trimEnd('/').lowercase()}|${item.animeId}|${item.animeTitle}"
                        seenKeys.add(key)
                    }.also { acc.addAll(it) }
                }
                if (fresh.isNotEmpty()) {
                    val snapshot = synchronized(seenKeys) { acc.toList() }
                    scope.launch(Dispatchers.Main.immediate) {
                        candidates = snapshot
                    }
                }
            }
            searchJob = scope.launch {
                try {
                    coroutineScope {
                        val customJobs = enabledCustomSources.map { src ->
                            async {
                                withTimeoutOrNull(7_500L) {
                                    runCatching {
                                        DandanplayClient(
                                            appId = "",
                                            appSecret = "",
                                            baseUrl = src.baseUrl,
                                            token = src.token,
                                            sourceName = src.name,
                                        ).streamSearchAnimes(q, onBatch = appendBatch)
                                    }.getOrDefault(emptyList())
                                }.orEmpty()
                            }
                        }
                        val mainJob = async {
                            withTimeoutOrNull(8_000L) {
                                runCatching {
                                    dandanplayClient.streamSearchAnimes(q, onBatch = appendBatch)
                                }.getOrDefault(emptyList())
                            }.orEmpty()
                        }
                        mainJob.await()
                        customJobs.awaitAll()
                    }
                    val finalList = synchronized(seenKeys) { acc.toList() }
                    candidates = finalList
                    if (finalList.isEmpty()) {
                        searchHint = "未搜到相关作品，可删减副标题重试"
                    }
                } finally {
                    searching = false
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. 弹幕总开关
        DmSwitchRow(
            label = "开启弹幕渲染",
            checked = config.enabled,
            onCheckedChange = { onUpdateConfig(config.copy(enabled = it)) },
        )

        // 当前匹配状态
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = danmakuStatus.ifBlank { "等待匹配" },
                    color = PlayerGlassTokens.SeekFg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "自动重匹配",
                    color = Color.White.copy(alpha = 0.82f),
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clickable(onClick = onReloadAuto)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
            if (danmakuMatchTitle.isNotBlank()) {
                Text(
                    text = danmakuMatchTitle,
                    color = PlayerGlassTokens.MutedText,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.6.dp)

        // 2. 手动匹配弹幕（紧贴弹幕总开关下方，免滚动直达）
        val loadEpisodeDanmaku: (DandanplayAnimeCandidate, DandanplayEpisodeCandidate) -> Unit = { animeItem, ep ->
            if (loadingEpId == null) {
                loadingEpId = ep.episodeId
                searchHint = null
                scope.launch {
                    val isCustomSrc = animeItem.sourceBaseUrl.isNotBlank() &&
                        enabledCustomSources.any {
                            it.baseUrl.trimEnd('/').equals(animeItem.sourceBaseUrl.trimEnd('/'), ignoreCase = true)
                        }
                    val targetClient = if (isCustomSrc) {
                        DandanplayClient(
                            appId = "",
                            appSecret = "",
                            baseUrl = animeItem.sourceBaseUrl,
                            token = animeItem.sourceToken,
                            sourceName = animeItem.sourceName,
                        )
                    } else {
                        dandanplayClient
                    }
                    val res = runCatching {
                        targetClient.fetchCommentsByEpisodeId(
                            episodeId = ep.episodeId,
                            animeTitle = animeItem.animeTitle,
                            episodeTitle = ep.episodeTitle,
                        ).copy(
                            sourceBaseUrl = if (isCustomSrc) animeItem.sourceBaseUrl else "",
                            sourceToken = if (isCustomSrc) animeItem.sourceToken else "",
                            sourceName = if (isCustomSrc) animeItem.sourceName else "",
                        )
                    }.getOrElse {
                        DandanplayMatchResult(
                            animeTitle = animeItem.animeTitle,
                            episodeTitle = ep.episodeTitle,
                            episodeId = ep.episodeId,
                            statusNote = "弹幕拉取失败：${it.message ?: "网络异常"}",
                            sourceBaseUrl = if (isCustomSrc) animeItem.sourceBaseUrl else "",
                            sourceToken = if (isCustomSrc) animeItem.sourceToken else "",
                            sourceName = if (isCustomSrc) animeItem.sourceName else "",
                        )
                    }
                    loadingEpId = null
                    if (res.items.isNotEmpty()) {
                        onApplyMatch(res)
                    } else {
                        searchHint = res.statusNote
                        onApplyMatch(res)
                    }
                }
            }
        }

        DmSectionLabel("手动匹配弹幕")
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color.White.copy(alpha = 0.10f))
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (queryText.isEmpty()) {
                    Text("输入番剧或电影名称搜索", color = PlayerGlassTokens.MutedText, fontSize = 12.sp)
                }
                BasicTextField(
                    value = queryText,
                    onValueChange = { queryText = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                    cursorBrush = SolidColor(PlayerGlassTokens.SeekFg),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { triggerSearch() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Box(
                modifier = Modifier
                    .height(36.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color.White.copy(alpha = 0.18f))
                    .clickable(onClick = triggerSearch)
                    .padding(horizontal = 11.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (searching) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        color = Color.White,
                        strokeWidth = 1.8.dp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索弹幕",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        searchHint?.let { hint ->
            Text(text = hint, color = PlayerGlassTokens.MutedText, fontSize = 11.sp)
        }

        val anime = selectedAnime
        if (anime != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { selectedAnime = null }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回作品列表",
                    tint = PlayerGlassTokens.SeekFg,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = anime.animeTitle,
                    color = PlayerGlassTokens.SeekFg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                anime.episodes.forEachIndexed { idx, ep ->
                    val isLikelyCurrent = (idx + 1) == activeEpisodeNum
                    val isLoading = loadingEpId == ep.episodeId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (isLikelyCurrent) Color.White.copy(alpha = 0.12f) else Color.Transparent
                            )
                            .clickable { loadEpisodeDanmaku(anime, ep) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = ep.episodeTitle.ifBlank { "第 ${idx + 1} 集" },
                            color = if (isLikelyCurrent) PlayerGlassTokens.SeekFg else Color.White,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isLoading) {
                            Spacer(modifier = Modifier.width(6.dp))
                            CircularProgressIndicator(
                                modifier = Modifier.size(13.dp),
                                color = PlayerGlassTokens.SeekFg,
                                strokeWidth = 1.6.dp,
                            )
                        }
                    }
                }
            }
        } else if (candidates.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                candidates.forEach { cand ->
                    val singleEp = cand.episodes.singleOrNull()
                    val isLoadingSingle = singleEp != null && loadingEpId == singleEp.episodeId
                    val isExpanding = expandingAnimeId == cand.animeId && cand.episodes.isEmpty()
                    val displayEpCount = cand.episodeCount.coerceAtLeast(cand.episodes.size)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                if (singleEp != null) {
                                    loadEpisodeDanmaku(cand, singleEp)
                                } else if (cand.episodes.isNotEmpty()) {
                                    selectedAnime = cand
                                } else if (expandingAnimeId == null && cand.animeId > 0L) {
                                    // 流式搜索返回的候选按需 20ms 拉取 /api/v2/bangumi/{animeId} 展开分集
                                    expandingAnimeId = cand.animeId
                                    searchHint = null
                                    scope.launch {
                                        val isCustomSrc = cand.sourceBaseUrl.isNotBlank() &&
                                            enabledCustomSources.any {
                                                it.baseUrl.trimEnd('/').equals(cand.sourceBaseUrl.trimEnd('/'), ignoreCase = true)
                                            }
                                        val client = if (isCustomSrc) {
                                            DandanplayClient(
                                                appId = "",
                                                appSecret = "",
                                                baseUrl = cand.sourceBaseUrl,
                                                token = cand.sourceToken,
                                                sourceName = cand.sourceName,
                                            )
                                        } else {
                                            dandanplayClient
                                        }
                                        val fetchedEps = withContext(Dispatchers.IO) {
                                            withTimeoutOrNull(6_000L) {
                                                runCatching { client.fetchBangumiEpisodes(cand.animeId) }.getOrDefault(emptyList())
                                            }.orEmpty()
                                        }
                                        expandingAnimeId = null
                                        if (fetchedEps.isEmpty()) {
                                            searchHint = "该条目暂无可选分集"
                                        } else if (fetchedEps.size == 1) {
                                            val updated = cand.copy(episodes = fetchedEps, episodeCount = 1)
                                            loadEpisodeDanmaku(updated, fetchedEps.first())
                                        } else {
                                            val updated = cand.copy(episodes = fetchedEps, episodeCount = fetchedEps.size)
                                            candidates = candidates.map { if (it.animeId == cand.animeId && it.sourceBaseUrl == cand.sourceBaseUrl) updated else it }
                                            selectedAnime = updated
                                        }
                                    }
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = cand.animeTitle,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = listOf(
                                    cand.sourceName,
                                    cand.typeDescription,
                                    if (displayEpCount > 0) "共 $displayEpCount 集" else "",
                                )
                                    .filter { it.isNotBlank() }
                                    .joinToString(" / "),
                                color = PlayerGlassTokens.MutedText,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (isLoadingSingle || isExpanding) {
                            Spacer(modifier = Modifier.width(6.dp))
                            CircularProgressIndicator(
                                modifier = Modifier.size(13.dp),
                                color = PlayerGlassTokens.SeekFg,
                                strokeWidth = 1.6.dp,
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.6.dp)

        // 2. 显示设置
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DmSectionLabel("显示设置")
            Text(
                text = "恢复默认",
                color = PlayerGlassTokens.SeekFg,
                fontSize = 11.sp,
                modifier = Modifier
                    .clickable { onUpdateConfig(DanmakuConfig(enabled = config.enabled)) }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }

        DmSliderRow(
            label = "不透明度",
            valueText = "${(config.opacity * 100).roundToInt()}%",
            value = config.opacity,
            range = 0.2f..1.0f,
            onValueChange = { onUpdateConfig(config.copy(opacity = it)) },
        )
        DmSliderRow(
            label = "弹幕字号",
            valueText = "${config.fontSizeSp.roundToInt()} sp",
            value = config.fontSizeSp,
            range = 12f..26f,
            onValueChange = { onUpdateConfig(config.copy(fontSizeSp = it)) },
        )
        // 速度滑块：向左更慢（18s），向右更快（6s）
        val speedValue = (24.0 - config.scrollDurationSec).toFloat().coerceIn(6f, 18f)
        DmSliderRow(
            label = "滚动速度",
            valueText = "${String.format(Locale.US, "%.0f", config.scrollDurationSec)}s 跨屏",
            value = speedValue,
            range = 6f..18f,
            onValueChange = { v ->
                val newDur = (24.0 - v.toDouble()).coerceIn(6.0, 18.0)
                onUpdateConfig(config.copy(scrollDurationSec = newDur))
            },
        )

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DmSectionLabel("显示区域")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AREA_OPTIONS.forEach { (ratio, label) ->
                    DmSegmentChip(
                        label = label,
                        selected = abs(config.areaRatio - ratio) < 0.05f,
                        onClick = { onUpdateConfig(config.copy(areaRatio = ratio)) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DmSectionLabel("文字描边")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                STROKE_OPTIONS.forEach { (factor, label) ->
                    DmSegmentChip(
                        label = label,
                        selected = abs(config.strokeWidthFactor - factor) < 0.015f,
                        onClick = { onUpdateConfig(config.copy(strokeWidthFactor = factor)) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.6.dp)

        // 3. 弹幕类型过滤（含彩色弹幕一键屏蔽）
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DmSectionLabel("显示类型（点击可屏蔽）")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DmSegmentChip(
                    label = "滚动",
                    selected = config.showScroll,
                    onClick = { onUpdateConfig(config.copy(showScroll = !config.showScroll)) },
                    modifier = Modifier.weight(1f),
                )
                DmSegmentChip(
                    label = "顶部",
                    selected = config.showTop,
                    onClick = { onUpdateConfig(config.copy(showTop = !config.showTop)) },
                    modifier = Modifier.weight(1f),
                )
                DmSegmentChip(
                    label = "底部",
                    selected = config.showBottom,
                    onClick = { onUpdateConfig(config.copy(showBottom = !config.showBottom)) },
                    modifier = Modifier.weight(1f),
                )
                DmSegmentChip(
                    label = "彩色",
                    selected = !config.blockColor,
                    onClick = { onUpdateConfig(config.copy(blockColor = !config.blockColor)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 3b. 关键词屏蔽（防剧透 / 刷屏词）
        var keywordInput by remember { mutableStateOf("") }
        val commitKeyword = {
            val kw = keywordInput.trim()
            if (kw.isNotEmpty()) {
                val merged = (config.blockedKeywords + kw).distinctBy { it.lowercase() }
                onUpdateConfig(config.copy(blockedKeywords = merged))
                keywordInput = ""
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DmSectionLabel("关键词屏蔽 (${config.blockedKeywords.size})")
                if (config.blockedKeywords.isNotEmpty()) {
                    Text(
                        text = "清空",
                        color = Color(0xFFFF8A8A),
                        fontSize = 11.sp,
                        modifier = Modifier
                            .clickable { onUpdateConfig(config.copy(blockedKeywords = emptyList())) }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    if (keywordInput.isEmpty()) {
                        Text(
                            text = "输入要屏蔽的剧透/关键词",
                            color = PlayerGlassTokens.MutedText,
                            fontSize = 12.sp,
                        )
                    }
                    BasicTextField(
                        value = keywordInput,
                        onValueChange = { keywordInput = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                        cursorBrush = SolidColor(PlayerGlassTokens.SeekFg),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { commitKeyword() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(PlayerGlassTokens.SeekFg.copy(alpha = 0.22f))
                        .clickable(onClick = commitKeyword)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "添加",
                        color = PlayerGlassTokens.SeekFg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (config.blockedKeywords.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    config.blockedKeywords.forEach { kw ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.White.copy(alpha = 0.10f))
                                .clickable {
                                    onUpdateConfig(
                                        config.copy(blockedKeywords = config.blockedKeywords.filterNot { it == kw }),
                                    )
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = kw,
                                color = Color.White.copy(alpha = 0.90f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "移除屏蔽词",
                                tint = PlayerGlassTokens.MutedText,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
            }
        }

        // 4. 时间轴偏移
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DmSectionLabel("时间轴偏移")
                val offsetText = when {
                    config.timeOffsetSec > 0.05 -> "+${String.format(Locale.US, "%.1f", config.timeOffsetSec)}s"
                    config.timeOffsetSec < -0.05 -> "${String.format(Locale.US, "%.1f", config.timeOffsetSec)}s"
                    else -> "0.0s"
                }
                Text(
                    text = offsetText,
                    color = if (abs(config.timeOffsetSec) > 0.05) PlayerGlassTokens.SeekFg else PlayerGlassTokens.MutedText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DmSegmentChip(
                    label = "-0.5s",
                    selected = false,
                    onClick = {
                        onUpdateConfig(
                            config.copy(timeOffsetSec = (config.timeOffsetSec - 0.5).coerceIn(-10.0, 10.0))
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
                DmSegmentChip(
                    label = "归零",
                    selected = abs(config.timeOffsetSec) <= 0.05,
                    onClick = { onUpdateConfig(config.copy(timeOffsetSec = 0.0)) },
                    modifier = Modifier.weight(1f),
                )
                DmSegmentChip(
                    label = "+0.5s",
                    selected = false,
                    onClick = {
                        onUpdateConfig(
                            config.copy(timeOffsetSec = (config.timeOffsetSec + 0.5).coerceIn(-10.0, 10.0))
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 5. 高级开关
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            DmSwitchRow(
                label = "合并重复弹幕",
                checked = config.dedupEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(dedupEnabled = it)) },
            )
            DmSwitchRow(
                label = "弹幕跟随视频倍速",
                checked = config.followSpeed,
                onCheckedChange = { onUpdateConfig(config.copy(followSpeed = it)) },
            )
            DmSwitchRow(
                label = "允许弹幕重叠 (海量)",
                checked = config.massiveMode,
                onCheckedChange = { onUpdateConfig(config.copy(massiveMode = it)) },
            )
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.6.dp)

        // 6. 画中画弹幕开关与小窗自定义微调
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DmSwitchRow(
                label = "画中画显示弹幕",
                checked = config.pipEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(pipEnabled = it)) },
            )
            AnimatedVisibility(
                visible = config.pipEnabled,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DmSliderRow(
                        label = "小窗字号",
                        valueText = "${String.format(Locale.US, "%.1f", config.pipFontSizeSp)} sp",
                        value = config.pipFontSizeSp,
                        range = 7f..16f,
                        onValueChange = {
                            val snapped = (it * 2f).roundToInt() / 2f
                            onUpdateConfig(config.copy(pipFontSizeSp = snapped))
                        },
                    )
                    DmSliderRow(
                        label = "小窗不透明度",
                        valueText = "${(config.pipOpacity * 100).roundToInt()}%",
                        value = config.pipOpacity,
                        range = 0.2f..1.0f,
                        onValueChange = { onUpdateConfig(config.copy(pipOpacity = it)) },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        DmSectionLabel("小窗显示区域")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AREA_OPTIONS.forEach { (ratio, label) ->
                                DmSegmentChip(
                                    label = label,
                                    selected = abs(config.pipAreaRatio - ratio) < 0.05f,
                                    onClick = { onUpdateConfig(config.copy(pipAreaRatio = ratio)) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DmSectionLabel(text: String) {
    Text(
        text = text,
        color = PlayerGlassTokens.MutedText,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
private fun DmSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Color.White, fontSize = 13.sp)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF17181C),
                checkedTrackColor = PlayerGlassTokens.SeekFg,
            ),
        )
    }
}

@Composable
private fun DmSegmentChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) PlayerGlassTokens.SeekFg else Color.White,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun DmSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = Color.White.copy(alpha = 0.88f), fontSize = 12.sp)
            Text(valueText, color = PlayerGlassTokens.SeekFg, fontSize = 12.sp)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier.height(26.dp),
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = PlayerGlassTokens.SeekFg,
                inactiveTrackColor = PlayerGlassTokens.SeekBg,
            ),
        )
    }
}
