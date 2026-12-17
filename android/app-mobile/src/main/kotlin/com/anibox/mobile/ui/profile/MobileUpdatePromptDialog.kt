package com.anibox.mobile.ui.profile

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/**
 * 手机端启动/全局更新弹窗：
 * - 严格适配 AniBox 深浅模式与液态玻璃视觉体系；
 * - 使用 ReleaseNotesView 分节渲染 Markdown 更新日志；
 * - 集成应用内 CF/镜像自动测速下载、进度与速度展示、取消下载、未知来源权限引导及系统安装器拉起。
 */
@Composable
fun MobileUpdatePromptDialog(
    release: MobileReleaseResult,
    onIgnoreVersion: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf<ApkDownloadProgress?>(null) }
    var downloadedApk by remember(release.latestVersion) {
        mutableStateOf(MobileApkUpdater.findCachedApk(context, release.latestVersion))
    }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var needInstallPermission by remember { mutableStateOf(false) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && needInstallPermission) {
                if (MobileApkUpdater.canInstallPackages(context)) {
                    needInstallPermission = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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

    fun startDownload() {
        val url = release.apkDownloadUrl.takeIf { it.isNotBlank() } ?: return
        downloadJob?.cancel()
        downloadError = null
        needInstallPermission = false
        downloading = true
        downloadProgress = ApkDownloadProgress(0L, -1L, 0L, "正在测速选择最快线路...")

        downloadJob = scope.launch {
            val result = MobileApkUpdater.downloadApk(
                context = context,
                url = url,
                version = release.latestVersion,
                fallbackUrls = release.fallbackUrls,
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

    Dialog(
        onDismissRequest = {
            if (!downloading) onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !downloading,
            dismissOnClickOutside = !downloading,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .widthIn(max = 420.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.94f else 0.96f))
                .liquidGlassSurface(
                    cornerRadius = 24.dp,
                    isDark = palette.isDark,
                    strong = true,
                )
                .padding(20.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 头部：更新徽章 + 标题 + 版本跨度 + 关闭
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(palette.primarySoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NewReleases,
                            contentDescription = null,
                            tint = palette.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "发现手机端新版本",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                            )
                            if (release.sourceLabel.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.primarySoft)
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = release.sourceLabel,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.primary,
                                    )
                                }
                            }
                        }
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}  →  v${release.latestVersion}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.primary,
                        )
                    }
                    if (!downloading) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(palette.bg2.copy(alpha = 0.7f))
                                .clickable { onDismiss() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭",
                                tint = palette.text2,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                // 更新日志容器（深浅模式自适应内嵌卡片）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.bg2.copy(alpha = if (palette.isDark) 0.52f else 0.65f))
                        .border(0.8.dp, palette.border, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "更新日志",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text2,
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp, max = 250.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        ReleaseNotesView(notes = release.notes)
                    }
                }

                // 下载进度 / 权限引导 / 失败提示 / 已就绪提示
                if (downloading) {
                    val prog = downloadProgress
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.bg2.copy(alpha = if (palette.isDark) 0.62f else 0.78f))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = when {
                                    prog != null && prog.totalBytes > 0L ->
                                        "正在下载 (${(prog.fraction * 100).toInt()}%)"
                                    prog != null && prog.sourceLabel.isNotBlank() -> prog.sourceLabel
                                    else -> "正在连接下载源..."
                                },
                                fontSize = 12.sp,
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
                                trackColor = palette.border,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${MobileApkUpdater.formatBytes(prog.downloadedBytes)} / ${MobileApkUpdater.formatBytes(prog.totalBytes)}",
                                    fontSize = 11.sp,
                                    color = palette.text2,
                                )
                                if (prog.sourceLabel.isNotBlank()) {
                                    Text(
                                        text = prog.sourceLabel,
                                        fontSize = 11.sp,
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
                                trackColor = palette.border,
                            )
                        }
                    }
                } else if (needInstallPermission) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.primarySoft)
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = palette.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "安装包已就绪，请允许「安装未知应用」权限后点击立即安装",
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = palette.text0,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else if (!downloadError.isNullOrBlank()) {
                    Text(
                        text = downloadError!!,
                        fontSize = 12.sp,
                        color = palette.danger,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.danger.copy(alpha = 0.10f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                } else if (downloadedApk != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.success.copy(alpha = 0.12f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = palette.success,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "新版本安装包已缓存 (${MobileApkUpdater.formatBytes(downloadedApk!!.length())})",
                            fontSize = 12.sp,
                            color = palette.text0,
                        )
                    }
                }

                // 操作按钮区
                val hasApkUrl = release.apkDownloadUrl.isNotBlank()
                val fallbackUrl = release.apkDownloadUrl.ifBlank {
                    release.htmlUrl.ifBlank { MobileReleaseResult.OFFICIAL_SITE_URL }
                }

                if (downloading) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(palette.bg2.copy(alpha = 0.85f))
                            .clickable { cancelDownload() },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = palette.text0,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "取消下载",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(palette.bg2.copy(alpha = 0.78f))
                                .clickable {
                                    onIgnoreVersion(release.latestVersion)
                                    onDismiss()
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = "忽略此版",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text1,
                            )
                        }

                        val primaryLabel = when {
                            needInstallPermission -> "去开启权限"
                            downloadedApk != null && hasApkUrl -> "立即安装"
                            hasApkUrl -> "立即更新"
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
                                .weight(1.35f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(palette.primary)
                                .clickable {
                                    when {
                                        needInstallPermission -> MobileApkUpdater.openInstallPermissionSettings(context)
                                        downloadedApk != null && hasApkUrl -> tryInstall(downloadedApk!!)
                                        hasApkUrl -> startDownload()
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
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = primaryLabel,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.primaryOn,
                            )
                        }
                    }

                    if (hasApkUrl) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)))
                                    }
                                }
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                tint = palette.text2,
                                modifier = Modifier.size(12.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "在浏览器中下载",
                                fontSize = 12.sp,
                                color = palette.text2,
                            )
                        }
                    }
                }
            }
        }
    }
}
