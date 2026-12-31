package com.anibox.mobile.ui.profile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.network.TvboxConfigParser
import com.anibox.core.network.TvboxImportPreview
import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource
import com.anibox.core.tvbox.BuiltinTvboxSources
import com.anibox.core.tvbox.TvboxRuntimeEngine
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale
import com.anibox.mobile.ui.tvlink.MobileQrScanBus
import kotlinx.coroutines.launch

private data class SourceTestStatus(
    val ok: Boolean = false,
    val count: Int = 0,
    val error: String = "",
)

/**
 * 手机端 TVBox 在线源管理全屏页（对齐桌面端 TvboxImport.tsx + WebrsSourcesSection.tsx）：
 * - 在线源总开关（控制详情页在线源搜源与播放面板）
 * - TVBox 单链接解析预览与一键导入（自动解码图片隐写、提取苹果CMS JSON/XML、T4 与直播源）
 * - 手动添加单条采集接口
 * - 已导入点播源列表（全选、连通性测速、单条启用/删除）
 */
@Composable
fun TvboxSourcesPage(
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember(context) { TvboxRuntimeEngine.get(context) }
    val storeState by TvboxSourceStore.observe(context).collectAsState()

    var configUrl by remember(storeState.lastConfigUrl) { mutableStateOf(storeState.lastConfigUrl) }
    var parsing by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<TvboxImportPreview?>(null) }
    var importMsg by remember { mutableStateOf("") }
    var importErr by remember { mutableStateOf("") }

    var showManualForm by remember { mutableStateOf(false) }
    var manualName by remember { mutableStateOf("") }
    var manualApi by remember { mutableStateOf("") }
    var manualKind by remember { mutableStateOf(TvboxSourceKind.MACCMS) }
    var manualErr by remember { mutableStateOf("") }

    var testing by remember { mutableStateOf(false) }
    var testResults by remember { mutableStateOf<Map<String, SourceTestStatus>>(emptyMap()) }
    var showDisclaimer by remember { mutableStateOf(false) }

    val enabledCount = storeState.vodSources.count { it.enabled }

    ProfileSubPageScaffold(
        title = "在线源",
        onBack = onDismiss,
        scrollable = true,
    ) {
        // 1. 在线源总开关（默认关闭，开启前强制弹窗确认风险提示）
        SettingsGroupCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "启用第三方在线源",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text0,
                    )
                    Text(
                        text = if (storeState.panelEnabled) {
                            "仅对库内无资源的影片生效，已启用 $enabledCount / ${storeState.vodSources.size} 个源"
                        } else {
                            "默认关闭，开启需确认第三方风险提示"
                        },
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
                Switch(
                    checked = storeState.panelEnabled,
                    onCheckedChange = { target ->
                        if (target) {
                            showDisclaimer = true
                        } else {
                            TvboxSourceStore.disableAndClearCache(context)
                        }
                    },
                )
            }
        }

        if (!storeState.panelEnabled) {
            val warnTint = Color(0xFFE59500)
            val primaryBg = if (palette.isDark) Color.White else Color(0xFF161A23)
            val primaryFg = if (palette.isDark) Color(0xFF141821) else Color.White
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(warnTint.copy(alpha = if (palette.isDark) 0.16f else 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GppMaybe,
                                contentDescription = null,
                                tint = warnTint,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "第三方在线源当前已关闭",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                            )
                            Text(
                                text = "关闭时不发起任何外部搜索与脚本下载",
                                fontSize = 12.sp,
                                color = palette.text2,
                            )
                        }
                    }

                    Text(
                        text = "AniBox 默认仅连接您的个人飞牛媒体库。开启后将仅在媒体库内不存在对应资源时展示在线源（内置 ${BuiltinTvboxSources.ALL_BUILTIN_SOURCES.size} 个预置源并支持导入自定义配置），相关风险由用户自行承担。",
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = palette.text1,
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .glasmioPressScale(0.97f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(primaryBg)
                            .clickable { showDisclaimer = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "阅读风险提示并开启",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryFg,
                        )
                    }
                }
            }
        } else {
        // 2. TVBox 配置链接一键导入
        SettingsGroupCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Link,
                            contentDescription = null,
                            tint = palette.text0,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "TVBox 配置链接导入",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF0A84FF).copy(alpha = 0.14f))
                            .clickable {
                                MobileQrScanBus.open(
                                    title = "扫码导入订阅源",
                                    hint = "支持扫描 TVBox 配置链接二维码，或直接扫描 AniBox 电视二维码",
                                    onCustomRawResult = { raw ->
                                        val clean = raw.trim()
                                        if (clean.startsWith("http://", ignoreCase = true) ||
                                            clean.startsWith("https://", ignoreCase = true)
                                        ) {
                                            configUrl = clean
                                            importMsg = "已扫码填入订阅链接，点击解析即可预览导入"
                                            importErr = ""
                                            true
                                        } else {
                                            false
                                        }
                                    },
                                )
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = null,
                            tint = Color(0xFF0A84FF),
                            modifier = Modifier.size(14.dp),
                        )
                        Text("扫一扫", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF0A84FF))
                    }
                }

                OutlinedTextField(
                    value = configUrl,
                    onValueChange = {
                        configUrl = it
                        importErr = ""
                    },
                    placeholder = { Text("输入 TVBox 单链接（支持明文 JSON 与图片隐写）", fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .glasmioPressScale(0.97f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (configUrl.isNotBlank() && !parsing) palette.primary else palette.text2.copy(alpha = 0.25f))
                            .clickable(enabled = configUrl.isNotBlank() && !parsing) {
                                parsing = true
                                importErr = ""
                                importMsg = ""
                                preview = null
                                scope.launch {
                                    engine.fetchAndParseConfig(configUrl).fold(
                                        onSuccess = { preview = it },
                                        onFailure = { importErr = it.message ?: "解析配置失败" },
                                    )
                                    parsing = false
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (parsing) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = palette.primaryOn,
                                modifier = Modifier.size(18.dp),
                            )
                        } else {
                            Text(
                                text = "解析配置",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.primaryOn,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .height(42.dp)
                            .glasmioPressScale(0.97f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f))
                            .clickable { showManualForm = !showManualForm }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = palette.text0,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "手动添加",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text0,
                            )
                        }
                    }
                }

                if (importErr.isNotBlank()) {
                    Text(
                        text = importErr,
                        fontSize = 12.sp,
                        color = Color(0xFFE5484D),
                    )
                }

                if (importMsg.isNotBlank()) {
                    Text(
                        text = importMsg,
                        fontSize = 12.sp,
                        color = Color(0xFF30A46C),
                    )
                }

                // 解析结果预览
                preview?.let { p ->
                    val macCount = p.vodSources.count { it.kind == TvboxSourceKind.MACCMS }
                    val xmlCount = p.vodSources.count { it.kind == TvboxSourceKind.XML }
                    val t4Count = p.vodSources.count { it.kind == TvboxSourceKind.T4 }
                    val cspCount = p.vodSources.count { it.kind == TvboxSourceKind.CSP }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (palette.isDark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.04f))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val stegoTag = if (p.stego) "（图片隐写解出）" else ""
                        Text(
                            text = "配置 ${p.rawBytes / 1024} KB$stegoTag",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                        )
                        Text(
                            text = "可导入 ${p.vodSources.size} 个点播源（CSP $cspCount / JSON $macCount / XML $xmlCount / T4 $t4Count），${p.liveSources.size} 条直播源",
                            fontSize = 12.sp,
                            color = palette.text1,
                        )
                        p.skippedSummary.forEach { line ->
                            Text(
                                text = "已跳过：$line",
                                fontSize = 11.sp,
                                color = palette.text2,
                            )
                        }
                        if (p.vodSources.isNotEmpty() || p.liveSources.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(38.dp)
                                    .glasmioPressScale(0.97f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.primary)
                                    .clickable {
                                        val (addedVod, addedLive) = TvboxSourceStore.importPreview(
                                            context = context,
                                            configUrl = p.url,
                                            newVodSources = p.vodSources,
                                            newLiveSources = p.liveSources,
                                        )
                                        importMsg = "导入完成：新增 $addedVod 个点播源、$addedLive 条直播源"
                                        preview = null
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "导入这些源",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.primaryOn,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. 手动添加单个采集源
        AnimatedVisibility(visible = showManualForm) {
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "手动添加采集源",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            TvboxSourceKind.MACCMS,
                            TvboxSourceKind.XML,
                            TvboxSourceKind.T4,
                        ).forEach { k ->
                            val selected = manualKind == k
                            val bg by animateColorAsState(
                                targetValue = if (selected) palette.primary else if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f),
                                animationSpec = tween(180),
                                label = "manualKindBg_${k.name}",
                            )
                            val fg by animateColorAsState(
                                targetValue = if (selected) palette.primaryOn else palette.text1,
                                animationSpec = tween(180),
                                label = "manualKindFg_${k.name}",
                            )
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(bg)
                                    .clickable { manualKind = k }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(text = k.badge, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = fg)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = manualName,
                        onValueChange = { manualName = it; manualErr = "" },
                        placeholder = { Text("源名称，例如 量子资源", fontSize = 13.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                    OutlinedTextField(
                        value = manualApi,
                        onValueChange = { manualApi = it; manualErr = "" },
                        placeholder = { Text("采集接口地址 https://.../api.php/provide/vod/", fontSize = 13.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                    if (manualErr.isNotBlank()) {
                        Text(text = manualErr, fontSize = 12.sp, color = Color(0xFFE5484D))
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .glasmioPressScale(0.97f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.primary)
                            .clickable {
                                val n = manualName.trim()
                                val a = manualApi.trim()
                                if (n.isEmpty() || a.isEmpty()) {
                                    manualErr = "请填写名称和接口地址"
                                    return@clickable
                                }
                                val normalized = runCatching { TvboxConfigParser.normalizeUrl(a) }.getOrElse {
                                    manualErr = it.message ?: "接口地址无效"
                                    return@clickable
                                }
                                val id = "manual_${(manualKind.name + normalized).hashCode().toUInt().toString(16)}"
                                val added = TvboxSourceStore.addManualSource(
                                    context,
                                    TvboxVodSource(
                                        id = id,
                                        name = n,
                                        kind = manualKind,
                                        api = normalized,
                                        enabled = true,
                                    ),
                                )
                                if (added) {
                                    manualName = ""
                                    manualApi = ""
                                    showManualForm = false
                                    importMsg = "已添加在线源「$n」"
                                } else {
                                    manualErr = "该接口已存在"
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "确认添加",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.primaryOn,
                        )
                    }
                }
            }
        }

        // 4. 已导入点播源列表（整行固定单排不换行）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "点播源（${storeState.vodSources.size}）",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text1,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "恢复默认",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text1,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable {
                            val restored = TvboxSourceStore.restoreBuiltins(context)
                            importMsg = if (restored > 0) "已补回 $restored 个内置源" else "内置源均已存在"
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
                if (storeState.vodSources.isNotEmpty()) {
                    Text(
                        text = if (enabledCount == storeState.vodSources.size) "全不选" else "全选",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text1,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                TvboxSourceStore.setAllEnabled(
                                    context,
                                    enabledCount < storeState.vodSources.size,
                                )
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f))
                            .clickable(enabled = !testing) {
                                testing = true
                                testResults = emptyMap()
                                scope.launch {
                                    try {
                                        engine.searchStream(storeState.vodSources, "三体").collect { g ->
                                            testResults = testResults + (
                                                g.source.id to SourceTestStatus(
                                                    ok = g.error.isEmpty(),
                                                    count = g.items.size,
                                                    error = g.error,
                                                )
                                                )
                                        }
                                    } finally {
                                        testing = false
                                    }
                                }
                            }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        if (testing) {
                            CircularProgressIndicator(
                                strokeWidth = 1.5.dp,
                                color = palette.text0,
                                modifier = Modifier.size(12.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.FlashOn,
                                contentDescription = null,
                                tint = palette.text0,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        Text(
                            text = if (testing) "${testResults.size}/${storeState.vodSources.size}" else "连通测试",
                            fontSize = 12.sp,
                            color = palette.text0,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        // 测速完成后若存在失效源，提供一键只保留可用源快捷条，彻底减少无效搜源耗时
        val deadTestedIds = remember(testResults, storeState.vodSources) {
            storeState.vodSources
                .filter { src ->
                    val st = testResults[src.id]
                    src.enabled && st != null && (!st.ok || st.count == 0)
                }
                .map { it.id }
                .toSet()
        }
        if (!testing && deadTestedIds.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "检测到 ${deadTestedIds.size} 个失效或超时源",
                    fontSize = 12.sp,
                    color = palette.text1,
                )
                Text(
                    text = "一键停用",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color.White)
                        .clickable {
                            val keepIds = storeState.vodSources
                                .filter { it.enabled && it.id !in deadTestedIds }
                                .map { it.id }
                                .toSet()
                            TvboxSourceStore.setEnabledIds(context, keepIds)
                            importMsg = "已停用 ${deadTestedIds.size} 个失效源，搜源将明显提速"
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        if (storeState.vodSources.isNotEmpty()) {

            SettingsGroupCard {
                Column(modifier = Modifier.fillMaxWidth()) {
                    storeState.vodSources.forEachIndexed { idx, src ->
                        val test = testResults[src.id]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { TvboxSourceStore.toggleSource(context, src.id) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (src.enabled) palette.primary
                                        else if (palette.isDark) Color.White.copy(alpha = 0.10f)
                                        else Color.Black.copy(alpha = 0.08f),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (src.enabled) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = palette.primaryOn,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = src.name,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (src.enabled) palette.text0 else palette.text2,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (palette.isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f))
                                            .padding(horizontal = 5.dp, vertical = 1.dp),
                                    ) {
                                        Text(
                                            text = src.kind.badge,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.text1,
                                        )
                                    }
                                    if (test != null) {
                                        Text(
                                            text = if (test.ok) "${test.count} 条" else test.error.ifBlank { "失败" },
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (test.ok && test.count > 0) Color(0xFF30A46C) else Color(0xFFE5484D),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Text(
                                    text = src.api,
                                    fontSize = 11.sp,
                                    color = palette.text2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .clickable(enabled = idx > 0) {
                                        TvboxSourceStore.moveSource(context, src.id, -1)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowUp,
                                    contentDescription = "上移",
                                    tint = if (idx > 0) palette.text1 else palette.text2.copy(alpha = 0.28f),
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .clickable(enabled = idx < storeState.vodSources.lastIndex) {
                                        TvboxSourceStore.moveSource(context, src.id, 1)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = "下移",
                                    tint = if (idx < storeState.vodSources.lastIndex) palette.text1 else palette.text2.copy(alpha = 0.28f),
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .clickable { TvboxSourceStore.removeSource(context, src.id) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "删除",
                                    tint = palette.text2,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }
                        if (idx < storeState.vodSources.lastIndex) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 44.dp)
                                    .height(0.5.dp)
                                    .background(palette.border),
                            )
                        }
                    }
                }
            }
        }
        }
    }

    if (showDisclaimer) {
        TvboxDisclaimerDialog(
            onConfirm = {
                showDisclaimer = false
                TvboxSourceStore.enableWithDisclaimer(context)
            },
            onDismiss = { showDisclaimer = false },
        )
    }
}
