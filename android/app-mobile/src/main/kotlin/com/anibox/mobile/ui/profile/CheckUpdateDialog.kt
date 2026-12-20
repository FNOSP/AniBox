package com.anibox.mobile.ui.profile

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/**
 * 手机端专属检查更新页：
 * 1. 按项目「三端 Release 发布与更新检测规则」匹配带手机端标题与 `.apk` 资产的 Release；
 * 2. 检测到新版本后支持应用内流式下载 APK、展示实时进度/速度与取消下载；
 * 3. 下载完成后校验未知来源安装权限并通过 FileProvider 拉起系统安装器。
 */
@Composable
fun CheckUpdateDialog(
    onResult: (MobileReleaseResult) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    var checking by remember { mutableStateOf(true) }
    var release by remember { mutableStateOf<MobileReleaseResult?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf<ApkDownloadProgress?>(null) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var needInstallPermission by remember { mutableStateOf(false) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    // 从系统授权页返回后自动刷新权限状态
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && needInstallPermission) {
                if (MobileApkUpdater.canInstallPackages(context)) {
                    needInstallPermission = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    fun tryInstall(file: File) {
        if (!MobileApkUpdater.canInstallPackages(context)) {
            needInstallPermission = true
            downloadError = null
            return
        }
        needInstallPermission = false
        MobileApkUpdater.installApk(context, file).onFailure { err ->
            downloadError = err.message ?: "无法调起系统安装器"
        }
    }

    fun startDownload(info: MobileReleaseResult) {
        val url = info.apkDownloadUrl.takeIf { it.isNotBlank() } ?: return
        downloadJob?.cancel()
        downloadError = null
        needInstallPermission = false
        downloading = true
        downloadProgress = ApkDownloadProgress(0L, -1L, 0L)

        downloadJob = scope.launch {
            val result = MobileApkUpdater.downloadApk(
                context = context,
                url = url,
                version = info.latestVersion,
                fallbackUrls = info.fallbackUrls,
                onProgress = { prog -> downloadProgress = prog },
            )
            downloading = false
            result.onSuccess { file ->
                downloadedApk = file
                tryInstall(file)
            }.onFailure { err ->
                if (err !is CancellationException) {
                    downloadError = err.message ?: "安装包下载失败，请稍后重试"
                }
                downloadProgress = null
            }
        }
    }

    fun cancelDownload() {
        MobileApkUpdater.cancelDownload()
        downloadJob?.cancel()
        downloadJob = null
        downloading = false
        downloadProgress = null
    }

    fun runCheck(force: Boolean) {
        if (downloading) cancelDownload()
        checking = true
        errorMsg = null
        downloadError = null
        needInstallPermission = false
        scope.launch {
            MobileUpdateChecker.check(context, force = force)
                .onSuccess { res ->
                    release = res
                    downloadedApk = if (res.hasUpdate) {
                        MobileApkUpdater.findCachedApk(context, res.latestVersion)
                    } else {
                        null
                    }
                    onResult(res)
                }
                .onFailure { errorMsg = it.message ?: "检查更新失败，请稍后重试" }
            checking = false
        }
    }

    LaunchedEffect(Unit) { runCheck(force = true) }

    ProfileSubPageScaffold(
        title = "检查手机端更新",
        scrollable = false,
        onBack = {
            if (downloading) cancelDownload()
            onDismiss()
        },
    ) {
        // 顶部与中间内容自适应伸展，底部按钮固定贴合屏幕底部安全区
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        // 当前版本信息
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(palette.bg2.copy(alpha = 0.55f))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "当前手机端  v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
            )
            Text(
                text = "编译时间  ${BuildConfig.BUILD_TIME}",
                fontSize = 12.sp,
                color = palette.text2,
            )
        }

        when {
            checking -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.bg2.copy(alpha = 0.45f))
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(
                        color = palette.primary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "正在从腾讯 CNB 检查更新...",
                        fontSize = 13.sp,
                        color = palette.text1,
                    )
                }
            }

            !errorMsg.isNullOrBlank() -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.danger.copy(alpha = 0.10f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "暂时无法连接更新源",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.danger,
                    )
                    Text(
                        text = errorMsg!!,
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
            }

            release != null -> {
                val info = release!!
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            if (info.hasUpdate) palette.primarySoft else palette.success.copy(alpha = 0.12f)
                        )
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (info.hasUpdate) Icons.Rounded.NewReleases else Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = if (info.hasUpdate) palette.primary else palette.success,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = when {
                                info.hasUpdate -> "发现手机端新版本 v${info.latestVersion}"
                                info.hasMobileRelease -> "已是最新手机端版本 (v${info.latestVersion})"
                                else -> "当前已是最新手机版"
                            },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                            modifier = Modifier.weight(1f),
                        )
                        if (info.sourceLabel.isNotBlank()) {
                            Text(
                                text = info.sourceLabel,
                                fontSize = 12.sp,
                                color = palette.text2,
                            )
                        }
                    }
                    if (!info.hasMobileRelease) {
                        Text(
                            text = "暂未发现更高版本的手机端安装包，已自动忽略其他端发版。",
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = palette.text2,
                        )
                    } else if (info.notes.isNotBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            ReleaseNotesView(notes = info.notes)
                        }
                    }
                }
            }
        }

        // 应用内下载进度 / 权限引导 / 下载异常卡片
        if (downloading) {
            val prog = downloadProgress
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.bg2.copy(alpha = 0.6f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = when {
                            prog != null && prog.totalBytes > 0L ->
                                "正在下载安装包 (${(prog.fraction * 100).toInt()}%)"
                            prog != null && prog.sourceLabel.isNotBlank() -> prog.sourceLabel
                            else -> "正在连接下载源..."
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text0,
                    )
                    if (prog != null && prog.speedBytesPerSec > 0L) {
                        Text(
                            text = "${MobileApkUpdater.formatBytes(prog.speedBytesPerSec)}/s",
                            fontSize = 12.sp,
                            color = palette.primary,
                        )
                    }
                }
                if (prog != null && prog.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { prog.fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = palette.primary,
                        trackColor = palette.bg2.copy(alpha = 0.45f),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${MobileApkUpdater.formatBytes(prog.downloadedBytes)} / ${MobileApkUpdater.formatBytes(prog.totalBytes)}",
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                        if (prog.sourceLabel.isNotBlank()) {
                            Text(
                                text = prog.sourceLabel,
                                fontSize = 12.sp,
                                color = palette.text2,
                            )
                        }
                    }
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = palette.primary,
                        trackColor = palette.bg2.copy(alpha = 0.45f),
                    )
                }
            }
        } else if (needInstallPermission) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.primarySoft)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = palette.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "需要开启「安装未知应用」权限",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                }
                Text(
                    text = "安装包已下载就绪，请授权系统允许 AniBox 安装应用后返回点击「立即安装」。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = palette.text1,
                )
            }
        } else if (!downloadError.isNullOrBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.danger.copy(alpha = 0.10f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "应用内更新失败",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.danger,
                )
                Text(
                    text = downloadError!!,
                    fontSize = 12.sp,
                    color = palette.text2,
                )
            }
        } else if (downloadedApk != null && release?.hasUpdate == true) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.success.copy(alpha = 0.12f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = palette.success,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "新版本安装包已就绪 (${MobileApkUpdater.formatBytes(downloadedApk!!.length())})",
                    fontSize = 12.sp,
                    color = palette.text0,
                )
            }
        }

        }

        // 底部操作区（固定贴底）
        val info = release
        val hasApkUrl = info?.hasUpdate == true && info.apkDownloadUrl.isNotBlank()
        val fallbackUrl = info?.apkDownloadUrl?.takeIf { info.hasUpdate && it.isNotBlank() }
            ?: info?.htmlUrl?.ifBlank { MobileReleaseResult.OFFICIAL_SITE_URL }
            ?: MobileReleaseResult.OFFICIAL_SITE_URL

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 左按钮：下载中显示「取消下载」，其余情况显示「重新检查」
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(palette.bg2.copy(alpha = 0.7f))
                    .clickable(enabled = !checking || downloading) {
                        if (downloading) cancelDownload() else runCheck(force = true)
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = if (downloading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = palette.text0,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (downloading) "取消下载" else "重新检查",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text0,
                )
            }

            // 右按钮：去开启权限 / 立即安装 / 应用内下载更新 / GitHub 发版页
            val primaryLabel = when {
                downloading -> "下载中..."
                needInstallPermission -> "去开启权限"
                downloadedApk != null && hasApkUrl -> "立即安装"
                hasApkUrl -> "下载并更新"
                else -> "前往官网"
            }
            val primaryIcon = when {
                needInstallPermission -> Icons.Rounded.Security
                downloadedApk != null && hasApkUrl -> Icons.Rounded.InstallMobile
                hasApkUrl -> Icons.Rounded.Download
                else -> Icons.AutoMirrored.Rounded.OpenInNew
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(
                        if (downloading) palette.primary.copy(alpha = 0.55f) else palette.primary
                    )
                    .clickable(enabled = !downloading) {
                        when {
                            needInstallPermission -> MobileApkUpdater.openInstallPermissionSettings(context)
                            downloadedApk != null && hasApkUrl -> tryInstall(downloadedApk!!)
                            hasApkUrl && info != null -> startDownload(info)
                            else -> runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)))
                            }
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = primaryIcon,
                    contentDescription = null,
                    tint = palette.primaryOn,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = primaryLabel,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.primaryOn,
                )
            }
        }

        // 若存在 APK 下载失败或已有更新，额外提供一行浏览器兜底链接
        if (hasApkUrl && !downloading) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)))
                        }
                    }
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    tint = palette.text2,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "若应用内下载较慢，可在浏览器中下载",
                    fontSize = 12.sp,
                    color = palette.text2,
                )
            }
        }
    }
}
