package com.anibox.mobile.ui.profile

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.InstallMobile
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/**
 * 手机端启动/全局更新弹窗（Apple Liquid Glass 液态玻璃版）：
 * - Android 12+ 复用主内容 GraphicsLayer + GPU BlurEffect 实时采样模糊弹窗背后真实画面；
 * - 通透琉璃染色 + 45° 对角镜面折射高光边 + 同心圆圆角（外 28dp / 内槽 18dp / 按钮全胶囊）；
 * - 集成应用内腾讯 CNB / 官网备用自动测速下载、进度与速度展示、未知来源权限引导及系统安装器拉起。
 */
@Composable
fun MobileUpdatePromptDialog(
    release: MobileReleaseResult,
    backdropLayer: GraphicsLayer? = null,
    backdropOriginInRoot: Offset = Offset.Zero,
    onIgnoreVersion: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val isDark = palette.isDark
    val cardMaxWidth = if (layout.isTablet) 460.dp else 408.dp
    val notesMaxHeight = if (layout.isTablet && layout.heightDp <= 700) 180.dp else 256.dp
    val scope = rememberCoroutineScope()
    val hasRealtimeBlur = backdropLayer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf<ApkDownloadProgress?>(null) }
    var downloadedApk by remember(release.latestVersion) {
        mutableStateOf(MobileApkUpdater.findCachedApk(context, release.latestVersion))
    }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var needInstallPermission by remember { mutableStateOf(false) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var cardOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    BackHandler(enabled = true) {
        if (!downloading) onDismiss()
    }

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

    val outerRadius = 28.dp
    val outerShape = RoundedCornerShape(outerRadius)

    // 浅蓝冰川液态玻璃色板（深浅模式均保持清透天蓝质感，彻底摒弃黑色主按钮）
    val skyBlue = if (isDark) Color(0xFF6EC3FF) else Color(0xFF47A6FF)
    val skyBlueTop = if (isDark) Color(0xFF7CD0FF) else Color(0xFF6BC0FF)
    val skyBlueBottom = if (isDark) Color(0xFF4BA6F5) else Color(0xFF3B95F5)
    val skyText = if (isDark) Color(0xFF8CD4FF) else Color(0xFF1E7FE6)

    val glassTint = if (isDark) {
        if (hasRealtimeBlur) Color(0xD4182B46) else Color(0xF2182A44)
    } else {
        if (hasRealtimeBlur) Color(0xE8EBF5FF) else Color(0xF8EAF4FF)
    }
    val innerWellFill = if (isDark) {
        Color(0xFF9BD5FF).copy(alpha = 0.08f)
    } else {
        Color.White.copy(alpha = 0.54f)
    }
    val innerWellBorder = if (isDark) {
        Color(0xFFB5E0FF).copy(alpha = 0.16f)
    } else {
        Color.White.copy(alpha = 0.80f)
    }
    val secondaryBtnFill = if (isDark) {
        Color(0xFF9BD5FF).copy(alpha = 0.14f)
    } else {
        Color.White.copy(alpha = 0.64f)
    }
    val secondaryBtnBorder = if (isDark) {
        Color(0xFFBDE3FF).copy(alpha = 0.24f)
    } else {
        Color(0xFF9CD0FF).copy(alpha = 0.55f)
    }

    // 全屏柔和暗幕遮罩（与底层内容共享同一 Compose Root，以实现真实背景液态玻璃模糊）
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (isDark) Color(0x5E081529) else Color(0x36102848))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                if (!downloading) onDismiss()
            }
            .padding(horizontal = 22.dp)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = cardMaxWidth)
                .fillMaxWidth()
                .onGloballyPositioned { cardOriginInRoot = it.positionInRoot() }
                .clip(outerShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            // 1. 真·实时 GPU 背景高斯模糊层（采样弹窗正后方的海报/氛围光晕）
            if (hasRealtimeBlur && backdropLayer != null) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            clip = true
                            shape = outerShape
                            renderEffect = BlurEffect(
                                radiusX = 56f,
                                radiusY = 56f,
                                edgeTreatment = TileMode.Clamp,
                            )
                        }
                        .drawBehind {
                            val dx = backdropOriginInRoot.x - cardOriginInRoot.x
                            val dy = backdropOriginInRoot.y - cardOriginInRoot.y
                            translate(left = dx, top = dy) {
                                drawLayer(backdropLayer)
                            }
                        },
                )
            }

            // 2. 通透液态玻璃着色 + 顶部弥散光泽 + 45° 双层折射镜面描边
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(glassTint)
                    .background(
                        Brush.linearGradient(
                            colors = if (isDark) {
                                listOf(
                                    Color(0xFFA5DCFF).copy(alpha = 0.22f),
                                    Color(0xFF60B8FF).copy(alpha = 0.08f),
                                    Color(0xFF7AD8FF).copy(alpha = 0.12f),
                                )
                            } else {
                                listOf(
                                    Color.White.copy(alpha = 0.72f),
                                    Color(0xFFD6EEFF).copy(alpha = 0.34f),
                                    Color(0xFFA8D8FF).copy(alpha = 0.22f),
                                )
                            },
                            start = Offset.Zero,
                            end = Offset(900f, 1200f),
                        ),
                    )
                    .drawWithContent {
                        drawContent()
                        val r = outerRadius.toPx()
                        // 镜面折射外光边（左上强反光 → 中段通透 → 右下微折射）
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                0.00f to Color.White.copy(alpha = if (isDark) 0.56f else 0.96f),
                                0.34f to Color.White.copy(alpha = if (isDark) 0.14f else 0.36f),
                                0.68f to Color.Transparent,
                                1.00f to Color.White.copy(alpha = if (isDark) 0.24f else 0.64f),
                            ),
                            topLeft = Offset(0.75f, 0.75f),
                            size = Size(size.width - 1.5f, size.height - 1.5f),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = 1.25.dp.toPx()),
                        )
                        // 极细内描边交代玻璃厚度
                        drawRoundRect(
                            color = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.06f),
                            topLeft = Offset(1.5f, 1.5f),
                            size = Size(size.width - 3f, size.height - 3f),
                            cornerRadius = CornerRadius((r - 1.dp.toPx()).coerceAtLeast(0f)),
                            style = Stroke(width = 0.6.dp.toPx()),
                        )
                    },
            )

            // 3. 内容层（同心圆圆角：外 28dp / 内边距 20dp / 内槽 18dp / 按钮全胶囊）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // 顶部：玻璃徽章 + 标题 + 版本胶囊 + 圆形玻璃关闭按钮
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(
                                        skyBlueTop.copy(alpha = if (isDark) 0.36f else 0.28f),
                                        Color(0xFF7DD3FC).copy(alpha = if (isDark) 0.24f else 0.20f),
                                    ),
                                ),
                            )
                            .border(
                                width = 1.dp,
                                brush = Brush.verticalGradient(
                                    listOf(
                                        Color.White.copy(alpha = if (isDark) 0.50f else 0.94f),
                                        skyBlue.copy(alpha = if (isDark) 0.26f else 0.36f),
                                    ),
                                ),
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = skyText,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "发现新版本",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(skyBlue.copy(alpha = if (isDark) 0.22f else 0.16f))
                                    .border(
                                        0.7.dp,
                                        skyBlue.copy(alpha = if (isDark) 0.42f else 0.34f),
                                        RoundedCornerShape(999.dp),
                                    )
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "v${BuildConfig.VERSION_NAME} → v${release.latestVersion}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = skyText,
                                )
                            }
                            if (release.sourceLabel.isNotBlank()) {
                                Text(
                                    text = release.sourceLabel,
                                    fontSize = 12.sp,
                                    color = palette.text2,
                                )
                            }
                        }
                        if (release.publishedAt.isNotBlank()) {
                            Text(
                                text = "发布时间  ${release.publishedAt}",
                                fontSize = 12.sp,
                                color = palette.text2,
                            )
                        }
                    }
                    if (!downloading) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(secondaryBtnFill)
                                .border(0.8.dp, secondaryBtnBorder, CircleShape)
                                .clickable { onDismiss() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭",
                                tint = palette.text1,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                // 内凹液态玻璃更新日志槽（同心圆圆角 18dp）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(innerWellFill)
                        .border(0.8.dp, innerWellBorder, RoundedCornerShape(18.dp))
                        .padding(horizontal = 15.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 64.dp, max = notesMaxHeight)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        ReleaseNotesView(notes = release.notes)
                    }
                }

                // 下载进度 / 权限引导 / 错误提示 / 已缓存提示
                if (downloading) {
                    val prog = downloadProgress
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(innerWellFill)
                            .border(0.8.dp, innerWellBorder, RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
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
                                        "正在下载 ${(prog.fraction * 100).toInt()}%"
                                    prog != null && prog.sourceLabel.isNotBlank() -> prog.sourceLabel
                                    else -> "正在连接下载源..."
                                },
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text0,
                            )
                            if (prog != null && prog.speedBytesPerSec > 0L) {
                                Text(
                                    text = "${MobileApkUpdater.formatBytes(prog.speedBytesPerSec)}/s",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = skyText,
                                )
                            }
                        }
                        if (prog != null && prog.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { prog.fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                                color = skyBlue,
                                trackColor = if (isDark) Color.White.copy(0.14f) else skyBlue.copy(0.16f),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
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
                                    .clip(RoundedCornerShape(999.dp)),
                                color = skyBlue,
                                trackColor = if (isDark) Color.White.copy(0.14f) else skyBlue.copy(0.16f),
                            )
                        }
                    }
                } else if (needInstallPermission) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(skyBlue.copy(alpha = if (isDark) 0.20f else 0.14f))
                            .border(0.8.dp, skyBlue.copy(alpha = 0.34f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = skyText,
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
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.danger.copy(alpha = if (isDark) 0.16f else 0.10f))
                            .border(0.8.dp, palette.danger.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 13.dp, vertical = 9.dp),
                    )
                } else if (downloadedApk != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.success.copy(alpha = if (isDark) 0.16f else 0.12f))
                            .border(0.8.dp, palette.success.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 13.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = palette.success,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "安装包已就绪 (${MobileApkUpdater.formatBytes(downloadedApk!!.length())})",
                            fontSize = 12.sp,
                            color = palette.text0,
                        )
                    }
                }

                // 底部全胶囊液态玻璃操作按钮区
                val hasApkUrl = release.apkDownloadUrl.isNotBlank()
                val fallbackUrl = release.apkDownloadUrl.ifBlank {
                    release.htmlUrl.ifBlank { MobileReleaseResult.OFFICIAL_SITE_URL }
                }

                if (downloading) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(secondaryBtnFill)
                            .border(0.9.dp, secondaryBtnBorder, RoundedCornerShape(999.dp))
                            .clickable { cancelDownload() },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = palette.text0,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "取消下载",
                            fontSize = 14.sp,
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
                                .height(46.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(secondaryBtnFill)
                                .border(0.9.dp, secondaryBtnBorder, RoundedCornerShape(999.dp))
                                .clickable {
                                    onIgnoreVersion(release.latestVersion)
                                    onDismiss()
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = "暂缓 7 天",
                                fontSize = 14.sp,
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
                                .weight(1.38f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            skyBlueTop,
                                            skyBlueBottom,
                                        ),
                                    ),
                                )
                                .border(
                                    width = 1.dp,
                                    brush = Brush.verticalGradient(
                                        listOf(
                                            Color.White.copy(alpha = 0.68f),
                                            Color.White.copy(alpha = 0.12f),
                                        ),
                                    ),
                                    shape = RoundedCornerShape(999.dp),
                                )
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
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = primaryLabel,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                    }

                    if (hasApkUrl) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(999.dp))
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
