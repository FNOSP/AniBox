package com.anibox.tv.ui.profile

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.tv.BuildConfig
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.app.TvImageCache
import com.anibox.tv.data.TvReleaseInfo
import com.anibox.tv.data.TvUpdateChecker
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalFocusChain
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun TvProfileAboutPane() {
    val context = LocalContext.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val statsReporter = LocalTvContainer.current.usageStatsReporter
    val statsSnap by statsReporter.snapshot.collectAsState()

    var checking by remember { mutableStateOf(false) }
    var releaseInfo by remember { mutableStateOf<TvReleaseInfo?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }

    val ramText = remember(context) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        val total = runCatching { am?.getMemoryInfo(info); info.totalMem }.getOrDefault(0L)
        if (total > 0L) String.format(Locale.US, "%.1f GB", total / (1024.0 * 1024.0 * 1024.0)) else "未知"
    }

    val downloadable = releaseInfo?.takeIf { it.hasUpdate && it.downloadUrl.isNotBlank() }
    val focusChain = rememberTvVerticalFocusChain(
        listOf(
            "update_ops" to if (downloadable != null) 2 else 1,
            "clear_cache" to 2,
        ),
    )

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        ProfileSectionCard(title = "应用版本与更新") {
            InfoLine("当前版本", "AniBox TV v${BuildConfig.VERSION_NAME}")
            InfoLine("构建时间", BuildConfig.BUILD_TIME)
            InfoLine("更新通道", "腾讯 CNB 优先（update-tv.json）")

            releaseInfo?.let { rel ->
                val summary = if (rel.hasUpdate) {
                    "发现新版本 v${rel.latestVersion}（${rel.sourceLabel}）"
                } else {
                    "当前已是最新版本（${rel.sourceLabel}）"
                }
                Text(summary, color = if (rel.hasUpdate) palette.accent else palette.success, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                if (rel.notes.isNotBlank()) {
                    Text(rel.notes.take(260), color = palette.textSecondary, fontSize = 15.sp)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvActionPill(
                    onClick = {
                        if (checking) return@TvActionPill
                        checking = true
                        scope.launch {
                            TvUpdateChecker.check(context, force = true)
                                .onSuccess { info ->
                                    releaseInfo = info
                                    TvToastBus.show(if (info.hasUpdate) "发现新版 v${info.latestVersion}" else "当前已是最新版本")
                                }
                                .onFailure { err ->
                                    TvToastBus.show(err.message ?: "检查更新失败")
                                }
                            checking = false
                        }
                    },
                    primary = true,
                    enabled = !checking,
                    horizontalPadding = 22.dp,
                    verticalPadding = 12.dp,
                    modifier = focusChain.itemModifier("update_ops", 0),
                ) { _, fg ->
                    if (checking) {
                        CircularProgressIndicator(color = fg, strokeWidth = 2.dp, modifier = Modifier.size(19.dp))
                    } else {
                        TvAnimatedIcon(Icons.Rounded.SystemUpdate, null, tint = fg, modifier = Modifier.size(20.dp))
                    }
                    Text(if (checking) "检测中" else "检查更新", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }

                if (downloadable != null) {
                    TvActionPill(
                        onClick = {
                            if (downloading) return@TvActionPill
                            downloading = true
                            downloadProgress = 0f
                            scope.launch {
                                TvUpdateChecker.downloadAndInstall(context, downloadable.downloadUrl) { p ->
                                    downloadProgress = p
                                }.onFailure { err ->
                                    TvToastBus.show(err.message ?: "下载安装失败")
                                }
                                downloading = false
                            }
                        },
                        enabled = !downloading,
                        horizontalPadding = 22.dp,
                        verticalPadding = 12.dp,
                        modifier = focusChain.itemModifier("update_ops", 1),
                    ) { _, fg ->
                        val label = if (downloading) "下载中 ${(downloadProgress * 100).toInt()}%" else "立即下载安装"
                        Text(label, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        ProfileSectionCard(title = "设备诊断与缓存") {
            InfoLine("设备型号", "${Build.MANUFACTURER} ${Build.MODEL}")
            InfoLine("系统版本", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            InfoLine("运行内存", ramText)
            InfoLine("CPU 架构", Build.SUPPORTED_ABIS.firstOrNull().orEmpty())
            val statsStatusText = when {
                !statsSnap.configured -> "非官方构建未启用"
                !statsSnap.enabled -> "已关闭"
                statsSnap.lastPingOk && statsSnap.lastPingDay.isNotBlank() -> "已开启（最近 ${statsSnap.lastPingDay}）"
                else -> "已开启"
            }
            InfoLine("匿名使用统计", statsStatusText)

            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvActionPill(
                    onClick = {
                        TvImageCache.clearAll()
                        TvToastBus.show("已清理海报内存缓存")
                    },
                    horizontalPadding = 20.dp,
                    verticalPadding = 11.dp,
                    modifier = focusChain.itemModifier("clear_cache", 0),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.CleaningServices, null, tint = fg, modifier = Modifier.size(19.dp))
                    Text("清理海报内存缓存", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }

                TvActionPill(
                    onClick = {
                        val next = !statsSnap.enabled
                        statsReporter.setEnabled(next)
                        TvToastBus.show(if (next) "已开启匿名使用统计" else "已关闭匿名使用统计")
                    },
                    enabled = statsSnap.configured,
                    horizontalPadding = 20.dp,
                    verticalPadding = 11.dp,
                    modifier = focusChain.itemModifier("clear_cache", 1),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.BarChart, null, tint = fg, modifier = Modifier.size(19.dp))
                    Text(
                        if (statsSnap.enabled) "关闭匿名统计" else "开启匿名统计",
                        color = fg,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}
