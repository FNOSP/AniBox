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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

/**
 * 手机端专属检查更新弹窗：
 * 仅联动 GitHub FNOSP/AniBox 中包含手机端 APK 或 mobile/android 标签的 Release，
 * 过滤桌面端版本，只有真正发布更高版本手机端时才提示更新并提供 APK 直链下载。
 */
@Composable
fun CheckUpdateDialog(
    onResult: (MobileReleaseResult) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    var checking by remember { mutableStateOf(true) }
    var release by remember { mutableStateOf<MobileReleaseResult?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun runCheck(force: Boolean) {
        checking = true
        errorMsg = null
        scope.launch {
            MobileUpdateChecker.check(context, force = force)
                .onSuccess { res ->
                    release = res
                    onResult(res)
                }
                .onFailure { errorMsg = it.message ?: "检查更新失败，请稍后重试" }
            checking = false
        }
    }

    LaunchedEffect(Unit) { runCheck(force = true) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(24.dp))
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.96f else 0.98f))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "检查手机端更新",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(palette.bg2.copy(alpha = 0.7f))
                        .clickable(onClick = onDismiss),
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
                    text = "编译时间  ${BuildConfig.BUILD_TIME}  ${BuildConfig.BUILD_TYPE}",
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
                            text = "正在检查 GitHub 手机端发版...",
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
                            text = "暂时无法连接 GitHub",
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
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (info.hasUpdate) palette.primarySoft else palette.success.copy(alpha = 0.12f)
                            )
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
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
                            )
                        }
                        if (!info.hasMobileRelease) {
                            Text(
                                text = "GitHub 仓库当前暂未发布更新的手机端 APK，已自动忽略桌面端发版。",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = palette.text2,
                            )
                        } else if (info.notes.isNotBlank()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 180.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                Text(
                                    text = info.notes,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    color = palette.text1,
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(palette.bg2.copy(alpha = 0.7f))
                        .clickable(enabled = !checking) { runCheck(force = true) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = palette.text0, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("重新检查", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                }

                val info = release
                val downloadUrl = info?.apkDownloadUrl?.takeIf { info.hasUpdate && it.isNotBlank() }
                val targetUrl = downloadUrl ?: info?.htmlUrl?.ifBlank { MobileReleaseResult.RELEASES_PAGE_URL }
                    ?: MobileReleaseResult.RELEASES_PAGE_URL

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(palette.primary)
                        .clickable {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = if (downloadUrl != null) Icons.Rounded.Download else Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = palette.primaryOn,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (downloadUrl != null) "下载 APK" else "GitHub 发版页",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryOn,
                    )
                }
            }
        }
    }
}
