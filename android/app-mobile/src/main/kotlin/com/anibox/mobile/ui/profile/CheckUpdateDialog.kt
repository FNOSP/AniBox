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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private const val RELEASE_API_URL = "https://api.github.com/repos/FNOSP/AniBox/releases/latest"
private const val RELEASES_PAGE_URL = "https://github.com/FNOSP/AniBox/releases"

private data class ReleaseInfo(
    val tag: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
)

/**
 * 独立检查更新页面弹窗：
 * 真实请求 GitHub Releases 获取最新版本信息，展示当前版本/编译时间、更新说明与前往下载入口。
 */
@Composable
fun CheckUpdateDialog(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    var checking by remember { mutableStateOf(true) }
    var release by remember { mutableStateOf<ReleaseInfo?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun runCheck() {
        checking = true
        errorMsg = null
        scope.launch {
            val res = withContext(Dispatchers.IO) { fetchLatestRelease() }
            res.onSuccess { release = it }
                .onFailure { errorMsg = it.message ?: "检查更新失败，请稍后重试" }
            checking = false
        }
    }

    LaunchedEffect(Unit) { runCheck() }

    val currentVer = BuildConfig.VERSION_NAME
    val remoteVer = release?.tag?.removePrefix("v")?.removePrefix("V").orEmpty()
    val hasUpdate = remoteVer.isNotBlank() && compareVersion(remoteVer, currentVer) > 0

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
                    text = "检查更新",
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

            // 当前版本信息卡
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.bg2.copy(alpha = 0.55f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "当前版本  v$currentVer (Build ${BuildConfig.VERSION_CODE})",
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

            // 检测状态区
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
                            text = "正在检查最新版本...",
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
                            text = "未能获取远程版本信息",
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
                                if (hasUpdate) palette.primarySoft else palette.success.copy(alpha = 0.12f)
                            )
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (hasUpdate) Icons.Rounded.NewReleases else Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = if (hasUpdate) palette.primary else palette.success,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (hasUpdate) "发现新版本 ${info.tag}" else "当前已是最新版本 (${info.tag})",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                            )
                        }
                        if (info.notes.isNotBlank()) {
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

            // 底部按钮行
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
                        .clickable(enabled = !checking) { runCheck() },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = palette.text0,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("重新检查", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(palette.primary)
                        .clickable {
                            val targetUrl = release?.htmlUrl?.ifBlank { RELEASES_PAGE_URL } ?: RELEASES_PAGE_URL
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = if (hasUpdate) "前往下载" else "发布主页",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryOn,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = palette.primaryOn,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

private fun fetchLatestRelease(): Result<ReleaseInfo> = runCatching {
    val conn = (URL(RELEASE_API_URL).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 8000
        readTimeout = 10000
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("User-Agent", "AniBox-Mobile/${BuildConfig.VERSION_NAME}")
    }
    try {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            error("HTTP $code")
        }
        val obj = JSONObject(text)
        ReleaseInfo(
            tag = obj.optString("tag_name", "").ifBlank { "v${BuildConfig.VERSION_NAME}" },
            title = obj.optString("name", ""),
            notes = obj.optString("body", "").trim().take(1200),
            htmlUrl = obj.optString("html_url", RELEASES_PAGE_URL),
        )
    } finally {
        conn.disconnect()
    }
}

private fun compareVersion(a: String, b: String): Int {
    val pa = a.split('.', '-', '_').mapNotNull { it.toIntOrNull() }
    val pb = b.split('.', '-', '_').mapNotNull { it.toIntOrNull() }
    val len = maxOf(pa.size, pb.size)
    for (i in 0 until len) {
        val va = pa.getOrElse(i) { 0 }
        val vb = pb.getOrElse(i) { 0 }
        if (va != vb) return va.compareTo(vb)
    }
    return 0
}
